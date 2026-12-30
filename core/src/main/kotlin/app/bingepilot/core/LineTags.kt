package app.bingepilot.core

import java.text.Normalizer

/** GPT-2's byte-level BPE, as ModernBERT and UltraBERT use it. [lines]: "<pieces> <merges>", the pieces by id, the merges by rank. */
class Bpe(lines: Iterator<String>) {
    private val ids: Map<String, Int>
    private val rank: Map<String, Int>
    private val pieces: List<String>

    init {
        val (n, m) = lines.next().split(' ').map { it.toInt() }
        pieces = List(n) { lines.next() }
        ids = HashMap<String, Int>(n * 2).also { h -> pieces.forEachIndexed { i, p -> if (p.isNotEmpty()) h.putIfAbsent(p, i) } }
        rank = HashMap<String, Int>(m * 2).also { h -> repeat(m) { h[lines.next()] = it } }
    }

    private val cache = HashMap<String, List<Int>>()

    /** Token ids of [text], no special tokens. */
    fun encode(text: String): List<Int> =
        WORD.findAll(Normalizer.normalize(text, Normalizer.Form.NFC)).flatMap { w -> cache.getOrPut(w.value) { word(w.value) } }.toList()

    private fun word(w: String): List<Int> {
        var p = w.toByteArray(Charsets.UTF_8).map { BYTES[it.toInt() and 255].toString() }
        while (p.size > 1) {
            val best = (0 until p.size - 1).minByOrNull { rank["${p[it]} ${p[it + 1]}"] ?: Int.MAX_VALUE }!!
            if ("${p[best]} ${p[best + 1]}" !in rank) break
            val a = p[best]; val b = p[best + 1]
            val out = ArrayList<String>(p.size)
            var i = 0
            while (i < p.size) if (i < p.size - 1 && p[i] == a && p[i + 1] == b) { out += a + b; i += 2 } else out += p[i++]
            p = out
        }
        return p.mapNotNull { ids[it] }
    }

    /** The plain word of a token (" dragon" -> "dragon"); null for part of a word that is no text by itself. */
    fun text(id: Int): String? = pieces.getOrNull(id)?.replace(BYTES[32].toString(), " ")?.trim()

    private companion object {
        val WORD = Regex("""'s|'t|'re|'ve|'m|'ll|'d| ?\p{L}+| ?\p{N}+| ?[^\s\p{L}\p{N}]+|\s+(?!\S)|\s+""")
        /** GPT-2's printable stand-in for each byte. */
        val BYTES: CharArray = CharArray(256).also { t ->
            val same = ('!'.code..'~'.code) + ('¡'.code..'¬'.code) + ('®'.code..'ÿ'.code)
            var next = 256
            for (b in 0..255) t[b] = if (b in same) b.toChar() else (next++).toChar()
        }
    }
}

/**
 * What a tag model is built on, and so how it is read: the token ids of its marks (a line, a line after a dash, a man's and
 * a woman's name, a text's start and end, the hidden word), and how much at once.
 * [window]: the most lines it takes together. [rows]: hidden words asked in one run.
 */
enum class TagBase(val key: String, val line: Int, val dashed: Int, val male: Int, val female: Int, val start: Int, val end: Int?, val mask: Int,
                   val window: Int, val rows: Int) {
    ModernBert("modernbert", 50285, 50286, 50287, 50288, 50281, 50282, 50284, 32, 8) {
        /** Window after window: overlapping ones (every 8 lines) were no better on 18,800 held-out lines, at 4 times the work. Only the last overlaps. */
        override fun windows(sizes: List<Int>) = sizes.size.let { n -> (0 until n step window).map { minOf(it, maxOf(0, n - window)) }.distinct().map { it until minOf(n, it + window) } }
    },
    /** Engine 4. It reads one text at a time and was taught on 64 to 512 lines; past 256 the memory doubles for little. */
    UltraBert("ultrabert", 11, 12, 8, 9, 0, null, 16, 256, 1) {
        /** As few as the lines need, all of one length: none is short of context, and no line is read twice. */
        override fun windows(sizes: List<Int>): List<IntRange> {
            val n = sizes.size
            fun parts(k: Int) = List(k) { n * it / k until n * (it + 1) / k }
            // At n parts every line is alone, and one line is never that long
            return generateSequence((n + window - 1) / window) { it + 1 }.map(::parts).first { l -> l.size >= n || l.all { p -> p.sumOf { sizes[it] } <= TOKENS } }
        }
    };
    /** The lines of each run; [sizes]: the tokens of each line. */
    abstract fun windows(sizes: List<Int>): List<IntRange>
    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key }
        /** The memory grows with the square of the tokens: 75 MB at 2,650, 117 at 3,750, 227 at 6,100. 256 lines are about 2,600; of the 1,039 runs of 348 films and episodes 30 were over 3,000. */
        private const val TOKENS = 3000
    }
}

/**
 * What a translator can't know from one line: a woman speaks, a woman or several people are spoken to, a word is the
 * show's own term. Pure logic; the models run in the app ([Scorer]). English only, one episode at a time, nothing kept.
 * Unsure means no tag, and the line is translated as without tags.
 */
class LineTags(private val bpe: Bpe, private val names: Map<String, Char>, private val kinds: Map<String, Char>, private val terms: Map<String, String>,
               private val from: List<Float> = FROM, private val base: TagBase = TagBase.ModernBert) {
    /** A line to tag; [dash]: another speaker than the line before. */
    data class Line(val text: String, val dash: Boolean)
    enum class To { Woman, Several }
    data class Tag(val she: Boolean = false, val to: To? = null) { val none get() = !she && to == null }

    /** The two models: [tag] gives per token 5 scores at least (she or he speaks, to a man, a woman, several); [fits] per row (all of one length) the likeliest words for the hidden one, with their share. */
    interface Scorer {
        fun tag(ids: LongArray): Array<FloatArray>
        fun fits(rows: List<LongArray>): List<List<Pair<Int, Float>>>
    }

    /** First name -> gender for the cast: the character's own first name, else the actor's; a voice says nothing of the role. */
    fun cast(cast: List<Tag2>): Map<String, Char> {
        val seen = HashMap<String, MutableSet<Char?>>()
        for (c in cast) {
            val role = c.role.replace(PAREN, "").replace(QUOTED, "")
            val words = CAPITAL.findAll(role).map { it.value }.filter { it !in TITLES }.toList()
            if (words.isEmpty()) continue
            val g = names[words[0].lowercase()] ?: c.actor.takeIf { "(voice" !in c.role }?.substringBefore(' ')?.let { names[it.lowercase()] }
            words.forEach { seen.getOrPut(it.lowercase()) { HashSet() } += g }
        }
        return seen.filter { it.value.size == 1 && null !in it.value }.mapValues { it.value.first()!! }
    }
    data class Tag2(val role: String, val actor: String)

    private fun ids(l: Line, cast: Map<String, Char>): List<Int> {
        val clean = l.text.replace(LEAD, "").replace(SPACES, " ").trim().take(160)
        val marked = TOKEN.replace(clean) { m ->
            val w = m.value
            val g = if (!w[0].isUpperCase()) null else w.replace(OWN, "").lowercase().let { cast[it] ?: names[it] }
            if (g == null) w else w + (if (g == 'm') MALE else FEMALE)
        }.lowercase()
        val out = ArrayList<Int>()
        var from = 0
        val s = " $marked"
        for (i in s.indices) if (s[i] == MALE || s[i] == FEMALE) {
            out += bpe.encode(s.substring(from, i)); out += if (s[i] == MALE) base.male else base.female; from = i + 1
        }
        out += bpe.encode(s.substring(from))
        return listOf(if (l.dash) base.dashed else base.line) + out.take(LINE_MAX)
    }

    /**
     * Scores per line: she speaks, to a woman, to several (0..1), window after window ([TagBase.windows]).
     * Where two overlap, the middle of each counts more.
     */
    fun scores(lines: List<Line>, cast: Map<String, Char>, run: Scorer, step: (Float) -> Unit = {}): List<FloatArray> {
        val n = lines.size
        val x = lines.map { ids(it, cast) }
        val sum = Array(n) { FloatArray(5) }
        val weight = FloatArray(n)
        val windows = base.windows(x.map { it.size })
        windows.forEachIndexed { k, lineNos ->
            val a = lineNos.first
            val t = x.subList(a, lineNos.last + 1).flatten().let { l -> LongArray(l.size) { l[it].toLong() } }
            val out = run.tag(t)
            var i = 0
            for (p in t.indices) if (t[p] == base.line.toLong() || t[p] == base.dashed.toLong()) {
                val c = 1f + minOf(i, base.window - 1 - i)
                for (q in 0 until 5) sum[a + i][q] += out[p][q] * c
                weight[a + i] += c; i++
            }
            step((k + 1f) / windows.size)
        }
        return sum.mapIndexed { i, s ->
            val v = FloatArray(5) { s[it] / maxOf(weight[i], 1f) }
            floatArrayOf(softmax(v, 0, 2)[1], softmax(v, 2, 5)[1], softmax(v, 2, 5)[2])
        }
    }

    private fun softmax(v: FloatArray, a: Int, b: Int): FloatArray {
        val m = (a until b).maxOf { v[it] }
        val e = FloatArray(b - a) { kotlin.math.exp(v[a + it] - m) }
        val s = e.sum()
        return FloatArray(e.size) { e[it] / s }
    }

    /** [s]: a line's [scores]. Each counts from its own threshold up, which belongs to the model ([ModelCard.Tagger.from]). */
    fun tag(s: FloatArray) = Tag(s[0] >= from[0], if (s[1] >= from[1]) To.Woman else if (s[2] >= from[2]) To.Several else null)

    /**
     * The show's own words: used here as a living being, though the dictionary knows no such sense ("slime" is only a
     * substance; "alien" is a being, so it is translated). The word is hidden and the model says what fits there.
     * Two mentions of every word first; the rest only of words not clearly ordinary by then. Rows of one length go
     * together: on a TV the time is in the number of runs. Word -> how it is written in Hebrew letters.
     */
    fun terms(lines: List<String>, cast: Map<String, Char>, run: Scorer, log: (String) -> Unit = {}, step: (Float) -> Unit = {}): Map<String, String> {
        val hits = LinkedHashMap<String, MutableList<Pair<Int, IntRange>>>()
        lines.forEachIndexed { i, l ->
            TOKEN.findAll(l).distinctBy { it.value.lowercase() }.forEach { m ->
                lemma(m.value.lowercase())?.takeIf { it !in cast }?.let { hits.getOrPut(it) { ArrayList() } += i to m.range }
            }
        }
        // Two mentions can both be a figure of speech; and a word mostly capitalized is a name, which the translator writes by sound anyway
        val words = hits.filterValues { h -> h.size >= MENTIONS && h.count { (i, r) -> lines[i][r.first].isUpperCase() } * 2 <= h.size }
        val whole = HashMap<Int, List<Int>>()
        fun line(i: Int) = whole.getOrPut(i) { bpe.encode(" " + lines[i]) }
        fun row(i: Int, r: IntRange): LongArray {
            var before = bpe.encode(lines[i].substring(0, r.first).trimEnd()); var after = bpe.encode(lines[i].substring(r.last + 1))
            var k = i; while (before.size < AROUND && k > 0) before = line(--k) + before
            k = i; while (after.size < AROUND && k < lines.lastIndex) after = after + line(++k)
            val ids = listOf(base.start) + before.takeLast(AROUND) + base.mask + after.take(AROUND) + listOfNotNull(base.end)
            return LongArray(ids.size) { ids[it].toLong() }
        }
        val live = HashMap<String, Float>(); val all = HashMap<String, Float>()
        fun share(w: String) = (all[w] ?: 0f).let { if (it > 0) (live[w] ?: 0f) / it else 0f }
        fun ask(todo: List<Pair<String, Pair<Int, IntRange>>>, from: Float, to: Float) {
            val batches = todo.map { (w, h) -> w to row(h.first, h.second) }.groupBy { it.second.size }.values.flatMap { it.chunked(base.rows) }
            batches.forEachIndexed { n, b ->
                run.fits(b.map { it.second }).forEachIndexed { j, guesses ->
                    val w = b[j].first
                    for ((id, p) in guesses) {
                        val g = bpe.text(id)?.lowercase()?.takeIf { t -> t.length > 2 && t.all { it.isLetter() } } ?: continue
                        val kind = kinds[g] ?: kinds[g.removeSuffix("s")] ?: continue
                        all.merge(w, p, Float::plus); if (kind == 'L') live.merge(w, p, Float::plus)
                    }
                }
                step(from + (to - from) * (n + 1) / batches.size)
            }
        }
        ask(words.flatMap { (w, h) -> h.take(FIRST).map { w to it } }, 0f, 0.6f)
        ask(words.filterKeys { share(it) >= ORDINARY }.flatMap { (w, h) -> h.take(MOST).drop(FIRST).map { w to it } }, 0.6f, 1f)
        val out = LinkedHashMap<String, String>()
        for ((w, h) in words) {
            log("term? $w x${h.size}: a being %.2f".format(java.util.Locale.ROOT, share(w)))
            if (share(w) >= BEING) out[w] = terms.getValue(w)
        }
        return out
    }

    /** "slimes" -> slime, "torches" -> torch; "refugees" is not of "refuge". */
    private fun lemma(w: String): String? = w.takeIf { it in terms } ?: w.removeSuffix("s").takeIf { it != w && it in terms }
        ?: w.takeIf { ES.containsMatchIn(it) }?.removeSuffix("es")?.takeIf { it in terms }

    companion object {
        private const val LINE_MAX = 24
        /** She speaks, to a woman, to several: for a tagger whose card tells none. Those of the first one, which was made before cards told them. */
        val FROM = listOf(0.901f, 0.825f, 0.737f)
        // Terms, on 348 films and episodes: 2 ordinary words taken for terms at 0.6
        private const val BEING = 0.6f; private const val MENTIONS = 3
        private const val FIRST = 2; private const val MOST = 8; private const val ORDINARY = 0.1f
        private const val AROUND = 40
        private val ES = Regex("(s|x|z|ch|sh|o)es$")
        private const val MALE = '\u0001'; private const val FEMALE = '\u0002'
        private val TOKEN = Regex("[A-Za-z][A-Za-z']*")
        private val OWN = Regex("'s?$")
        private val LEAD = Regex("""^\s*[-–]+\s*""")
        private val SPACES = Regex("""\s+""")
        private val PAREN = Regex("""\([^)]*\)""")
        private val QUOTED = Regex("'[^']*'")
        private val CAPITAL = Regex("[A-Z][a-z]+")
        private val TITLES = ("Deputy Agent Detective Captain Doctor Dr Mr Mrs Ms Miss Officer Guard Judge Sister Father Student Customer Dweller Raider " +
            "Prayer Group The Man Woman Boy Girl Guy Cop Head Sheriff Mayor Special Old Young Overseer Drama Dead Friendly Worker News Announcer Voice Double House").split(' ').toSet()

        /** names.txt "<name>\t<m|f>", words.txt "<word>\t<L|N>" (being or not) and "<word>\tT\t<Hebrew letters>". */
        fun load(bpe: Iterator<String>, names: Sequence<String>, words: Sequence<String>, from: List<Float> = FROM, base: TagBase = TagBase.ModernBert): LineTags {
            val k = HashMap<String, Char>(); val t = HashMap<String, String>()
            words.forEach { l -> val f = l.split('\t'); if (f.size == 3) t[f[0]] = f[2] else if (f.size == 2) k[f[0]] = f[1][0] }
            return LineTags(Bpe(bpe), names.mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1][0] } }.toMap(), k, t, from, base)
        }
    }
}

/** Tags put to use with opus-mt as it is, for Hebrew: an English hint before the line, a made-up name for a term. */
object TagHints {
    /** She said to them: "Are you ready?" The part up to the colon is cut off the translation ([cut]). */
    fun hint(t: LineTags.Tag, line: String): String {
        val she = t.she && ME.containsMatchIn(line)
        val to = when (t.to) { LineTags.To.Woman -> "her"; LineTags.To.Several -> "them"; null -> null }
        return when { to != null -> "${if (she) "She" else "They"} said to $to: \"$line\""; she -> "She said: \"$line\""; else -> line }
    }
    private val ME = Regex("""\b(I|I'm|my|me)\b""")
    private val CUT = Regex("""^[^:]{2,40}:\s*(.+)$""")
    fun cut(out: String): String? = CUT.find(out.trim())?.groupValues?.get(1)?.let { unquoted(it.trim()) }?.takeIf { l -> l.any { it.isLetterOrDigit() } }

    /** [s] without the hint's own quotes, one or both of them there ("בואו נלך.\"."); the line's quotes stay. */
    private fun unquoted(s: String): String {
        val t = s.removePrefix("\"").trim()
        val all = QUOTE.findAll(t).toList()
        if (all.size % 2 == 0) return t
        val end = all.last().range.first
        val tail = t.substring(end + 1)
        if (tail.any { it !in " .,!?…" }) return s // the first one was the line's
        val line = t.substring(0, end).trim()
        return if (line.isEmpty() || line.last() in ".,!?…") line else line + tail.trim()
    }
    /** A quote mark, not the one inside an abbreviation (ד"ר, דו"חים). */
    private val QUOTE = Regex("(?<![א-ת])\"|\"(?![א-ת](?:ים|ית)?(?![א-ת']))")

    /**
     * One of [terms] in [line] becomes a name the model writes by sound; not where a capitalized word stands beside ("Vault Dweller").
     * One only: there is a single made-up name, and with two of them the way back ([back]) could not tell which is which.
     */
    fun swap(line: String, terms: Map<String, String>): String = swapped(line, terms)?.first ?: line

    /** [swap]'s line and the term it changed. */
    private fun swapped(line: String, terms: Map<String, String>): Pair<String, String>? = terms.keys.firstNotNullOfOrNull { w ->
        named(line, w).takeIf { it != line }?.let { it to w }
    }
    /** How many of [terms] stand in [line] and would be changed. */
    fun count(line: String, terms: Map<String, String>) = terms.keys.count { named(line, it) != line }

    private fun named(line: String, term: String) = Regex("\\b${Regex.escape(term)}(?:e?s)?\\b", RegexOption.IGNORE_CASE).replace(line) { m ->
        val left = line.substring(0, m.range.first).trimEnd().substringAfterLast(' ')
        val right = line.substring(m.range.last + 1).trimStart().substringBefore(' ')
        fun cap(x: String) = x.firstOrNull()?.isUpperCase() == true && x != "I" && !x.startsWith("I'") && x !in CALLED
        if (m.value[0].isUpperCase() && m.range.first > 0 && (cap(left) || cap(right))) m.value else NAME
    }
    const val NAME = "Dravik"
    /** "Mr. Slime": the term itself, not a longer name. */
    private val CALLED = setOf("Mr.", "Mrs.", "Ms.", "Miss", "Mister")

    /**
     * The Hebrew the translator writes for a term by its meaning ("slime" alone -> רפש), when it can be changed for the
     * term inside a sentence: one word, and not one that looks feminine (the sentence would agree with it).
     */
    fun literal(alone: String, term: String): String? = alone.replace(POINTS, "").trim(' ', '.', ',', '!', '?', '"')
        .takeIf { it.length >= 3 && HEB.matches(it) && it.last() !in "הת" && it != term }

    /** [out] with the term in place of its meaning, prefixes kept (הרפש הזה -> הסליים הזה): the sentence stays as it was; null: not there. */
    fun inPlace(out: String, literals: Map<String, String>): String? {
        var s = out
        for ((l, term) in literals) s = Regex("(?<![א-ת])([ושהכלבמ]{0,3})${Regex.escape(l)}(?![א-ת])").replace(s) { it.groupValues[1] + term }
        return s.takeIf { it != out }
    }

    private val NAME_HE = Regex("דרוויק|דראוויק|דרביק|דראביק")
    /** The made-up name back to the term's own Hebrew; null when the model lost it or left English. */
    fun back(out: String, line: String, terms: Map<String, String>): String? {
        val w = swapped(line, terms)?.second ?: return null
        val r = NAME_HE.replace(out, terms.getValue(w))
        return r.takeIf { it != out && !LATIN.containsMatchIn(it) }
    }
    private val LATIN = Regex("[A-Za-z]{3,}")

    /** Whether [t] can still change [now], the translation of [line]: what it says isn't there yet, and the line is one it matters to. */
    fun open(now: String, line: String, t: LineTags.Tag): Boolean {
        val (to, me) = marks(now)
        return (t.to != null && to != want(t) && spokenTo(line)) || (t.she && me != 'f' && ME.containsMatchIn(line))
    }
    /** "You ..." or an order ("Get out."); not one about others ("He is here."). */
    private fun spokenTo(line: String) = YOU.containsMatchIn(line) || !ABOUT.containsMatchIn(line)
    private val YOU = Regex("""\b(you|your|yours|yourself|yourselves|ya)\b""", RegexOption.IGNORE_CASE)
    private val ABOUT = Regex("""^\W*(he|she|it|we|they|i|the|an?|this|that|there|these|those|my|his|her|our|their|who|what|why|how|when|where|nobody|everyone|everybody|someone)\b""", RegexOption.IGNORE_CASE)
    private fun want(t: LineTags.Tag) = when (t.to) { LineTags.To.Woman -> 'f'; LineTags.To.Several -> 'p'; null -> null }

    /** The tagged translation counts only if it changed what the tag is about, and no part of the line went missing. */
    fun better(plain: String, tagged: String, t: LineTags.Tag): Boolean {
        if (tagged.length < plain.length * 0.6) return false
        val (a0, s0) = marks(plain); val (a1, s1) = marks(tagged)
        val want = want(t)
        return (want != null && a1 == want && a0 != want) || (t.she && s1 == 'f' && s0 != 'f') || turned(plain, tagged, t)
    }

    /**
     * A word came back as a woman's, whatever the word (סלח, סלחי; לומד, לומדת): the lists below know only the common ones. Whose
     * word it is decides: hers when she speaks, or said to her when a woman is spoken to. Not for the plural of several people:
     * there the same idea was wrong as often as right (measured on 60 titles).
     */
    private fun turned(plain: String, tagged: String, t: LineTags.Tag): Boolean {
        val old = Clauses(plain); val now = Clauses(tagged)
        val gone = old.words.toMutableList()
        val new = now.words.indices.filter { !gone.remove(now.words[it]) }
        // He became she, or she became he: not what the tag is about
        if (new.any { now.words[it] in SWAPPED }) return false
        val whose = new.mapNotNull { i ->
            val w = now.words[i]
            val m = gone.firstOrNull { hers(it, w) } ?: return@mapNotNull null
            gone.remove(m)
            // The object's את is not she: only where אתה stood
            val itsObject = w == "את" && old.words.getOrNull(old.words.indexOf(m) - 1) != now.words.getOrNull(i - 1)
            if (w in NOT_HERS || itsObject) null else now.whose(i).takeUnless { it == Whose.Unsaid && otherOne(m) }
        }
        val me = Whose.Speaker in whose; val you = Whose.Hearer in whose
        // No subject before it ("זוכרת אותי?"): the hearer's when the tag names her, else it says nothing against the speaker
        return if (t.to == LineTags.To.Woman) (you || Whose.Unsaid in whose || me) && (t.she || !me) else t.she && me && !you
    }

    /** Whether [f] is [m] as said of a woman or to one: עייף עייפה, שואל שואלת, תגיד תגידי, תעזור תעזרי, תראה תראי. */
    private fun hers(m: String, f: String): Boolean {
        if (m == f || f.endsWith("אתה")) return false
        val a = plainEnd(m); val b = plainEnd(f)
        // With a prefix too: שאתה, וקח
        if (ODD.any { (x, y) -> a.endsWith(x) && a.length - x.length <= 2 && b == a.dropLast(x.length) + y }) return true
        if (a.length < 2 || a == "של" || b == "שלה") return false
        val stem = a.dropLast(1)
        return b == a + "ת" || b == a + "ה" || b == a + "י" ||
            (b.endsWith("י") && a[0] == b[0] && a[a.length - 2] in "וי" && b.dropLast(1) == a.removeRange(a.length - 2, a.length - 1)) ||
            (a.endsWith("ה") && (b == stem + "י" || b == stem + "ית" || b == stem + "ת"))
    }
    private fun plainEnd(w: String) = w.map { c -> "ךםןףץ".indexOf(c).let { if (it < 0) c else "כמנפצ"[it] } }.joinToString("")
    private val ODD = listOf("אתה" to "את", "לך" to "לכי", "קח" to "קחי", "נשוי" to "נשואה").map { (m, f) -> plainEnd(m) to plainEnd(f) }
    private val SWAPPED = setOf("היא", "שהיא", "והיא", "אתה", "שאתה")
    /** Look like one and are not (my, to me, "like this", food), or say nothing of who (daughter, the little one). */
    private val NOT_HERS = "בת הקטנה ככה אוכלת תורי אדוני חברי ידידי עלי עליי אלי אליי אותי איתי שלי הייתי לימודיי".split(' ').toSet()

    /** Someone, whose woman's form is another one (a son, a daughter; her husband): with no subject before it, not the hearer turned. */
    private val OTHER_ONE = "ילד בן בעל חבר נער בחור נכד תינוק תלמיד כלב חתול מלך נסיך דוד שכן".split(' ').map { plainEnd(it) }.toSet()

    /** With up to two letters before it: הילד, לבעל, שהחבר. */
    private fun otherOne(m: String) = plainEnd(m).let { e -> (0..2).any { k -> e.length > k && e.take(k).all { it in "הושכלבמ" } && e.drop(k) in OTHER_ONE } }

    private enum class Whose { Speaker, Hearer, Other, Unsaid }

    /** The Hebrew words of a line, and which of them open a clause. */
    private class Clauses(text: String) {
        private val bare = text.replace(POINTS, "")
        private val found = WORD.findAll(bare).toList()
        val words = found.map { it.value }
        private fun opens(i: Int) = i == 0 || bare.substring(found[i - 1].range.last + 1, found[i].range.first).any { it in ".,!?:;…\"-–" }

        /** Of whom the word at [i] is said: by its form (תעזרי, an order), else by the nearest subject before it. */
        fun whose(i: Int): Whose {
            val w = words[i]
            if (YOU_F.matches(w) || WILL_F.matches(w)) return Whose.Hearer
            // An order opens its clause (רק חכי); else it is "my friend", "my room"
            if (w.endsWith("י")) return if (opens(i) || w[0] == 'ו' || words[i - 1] in BEFORE_ORDER) Whose.Hearer else Whose.Other
            for (k in i - 1 downTo maxOf(0, i - 5)) {
                val x = words[k]
                val s = if (x in I_AM || x in YOU_ARE || x in THEY_ARE) x else x.replace(JOINED, "")
                if (s in I_AM) return Whose.Speaker
                if (s in THEY_ARE) return Whose.Other
                if (s in YOU_ARE && (x != "את" || k == i - 1)) return Whose.Hearer
            }
            return Whose.Unsaid
        }
    }
    /** ד"ר and מרג'י are one word. */
    private val WORD = Regex("""[א-ת]+(?:["'׳״][א-ת]+)*""")
    private val YOU_F = Regex("(כש|ש|ו)?את")
    private val WILL_F = Regex("(כש|ש|ו)?ת[א-ת]{2,}י")
    private val JOINED = Regex("^(כש|ש|ו)")
    private val I_AM = setOf("אני", "הייתי", "אהיה", "הרגשתי", "מרגישה", "מרגיש")
    private val YOU_ARE = setOf("אתה", "את", "אתם", "היית")
    private val THEY_ARE = setOf("הוא", "היא", "הם", "הן")
    private val BEFORE_ORDER = setOf("רק", "אז", "פשוט", "עכשיו", "בבקשה", "קדימה", "או", "טוב", "ובכן", "אוקיי", "בסדר")

    /** Who is spoken to (m, f, p) and who speaks (m, f), where the Hebrew shows it for sure. */
    fun marks(text: String): Pair<Char?, Char?> {
        val ws = HEB.findAll(text.replace(POINTS, "")).map { it.value }.toList()
        val to = HashSet<Char>(); val me = HashSet<Char>()
        ws.forEachIndexed { i, w ->
            val f = listOf(w) + if (w.length > 3 && w[0] in "ושכלבה") listOf(w.drop(1)) else emptyList()
            val bare = if (w.length > 3 && w[0] == 'ו') w.drop(1) else w
            val next = ws.drop(i + 1).firstOrNull { it !in BETWEEN }
            if ("אתה" in f) to += 'm'
            // "אני אתן לך": I will give, not "you"
            if ("אתם" in f || ("אתן" in f && ws.getOrNull(i - 1) != "אני" && ws.getOrNull(i + 1) !in GIVEN)) to += 'p'
            if (w == "את" && next in SHE) to += 'f'
            if (w == "אני") { if (next in HE) me += 'm' else if (next in SHE) me += 'f' }
            if (bare in DO_M) to += 'm'
            if (bare in DO_F) to += 'f'
            if (DO_P.matches(w) || w in DO_P_SHORT) to += 'p'
        }
        return to.singleOrNull() to me.singleOrNull()
    }
    private val HEB = Regex("[א-ת]+")
    private val POINTS = Regex("[֑-ׇ]")
    private val DO_P = Regex("ת[א-ת]{2,}ו")
    private val DO_P_SHORT = setOf("בואו", "חכו", "שבו", "קחו", "תנו", "צאו", "זוזו")
    private val GIVEN = setOf("לך", "לכם", "לכן", "לו", "לה", "להם", "להן")
    private val BETWEEN = "לא כבר עדיין באמת ממש כל פשוט גם כן רק די כזה מאוד".split(' ').toSet()
    private fun pairs(s: String) = s.trim().split(Regex("\\s+")).map { it.split(',') }
    private val PART = pairs("""צריך,צריכה יודע,יודעת מצטער,מצטערת בטוח,בטוחה חושב,חושבת אוהב,אוהבת הולך,הולכת מבין,מבינה יכול,יכולה בא,באה שומע,שומעת מכיר,מכירה
        זוכר,זוכרת מדבר,מדברת עובד,עובדת צודק,צודקת מוכן,מוכנה שמח,שמחה עייף,עייפה מפחד,מפחדת מתכוון,מתכוונת נשאר,נשארת חוזר,חוזרת מאמין,מאמינה מרגיש,מרגישה אומר,אומרת
        יושב,יושבת גר,גרה מחפש,מחפשת לוקח,לוקחת נותן,נותנת מבקש,מבקשת מתחיל,מתחילה צוחק,צוחקת משקר,משקרת מקשיב,מקשיבה מסכים,מסכימה מודאג,מודאגת חייב,חייבת נראה,נראית
        רציני,רצינית משוגע,משוגעת מאושר,מאושרת אמור,אמורה מתגעגע,מתגעגעת יוצא,יוצאת נכנס,נכנסת מבטיח,מבטיחה חי,חיה נשוי,נשואה רעב,רעבה עסוק,עסוקה ער,ערה רגוע,רגועה
        שונא,שונאת מתבייש,מתביישת מקנא,מקנאה טוב,טובה כועס,כועסת פוחד,פוחדת סומך,סומכת מתעסק,מתעסקת אחראי,אחראית חכם,חכמה נחמד,נחמדה מניח,מניחה שמעתי,שמעתי""")
        .filter { it[0] != it[1] }
    private val HE = PART.map { it[0] }.toSet(); private val SHE = PART.map { it[1] }.toSet()
    private val DO = pairs("""בוא,בואי תקשיב,תקשיבי שב,שבי תן,תני קח,קחי תסתכל,תסתכלי תגיד,תגידי תעשה,תעשי תפסיק,תפסיקי תירגע,תירגעי תחזור,תחזרי תשמע,תשמעי תחכה,תחכי חכה,חכי
        תעזור,תעזרי תיזהר,תיזהרי תסלח,תסלחי תאמין,תאמיני תבוא,תבואי תלך,תלכי תשב,תשבי תנסה,תנסי תגיע,תגיעי קום,קומי רוץ,רוצי תזוז,תזוזי זוז,זוזי תדבר,תדברי תישאר,תישארי
        תיכנס,תיכנסי תצא,תצאי צא,צאי עצור,עצרי תעצור,תעצרי תחשוב,תחשבי תביא,תביאי תראה,תראי תדאג,תדאגי תתקשר,תתקשרי תפתח,תפתחי תסגור,תסגרי תשתוק,תשתקי שתוק,שתקי
        תקום,תקומי תרים,תרימי הקשב,הקשיבי היכנס,היכנסי""")
    private val DO_M = DO.map { it[0] }.toSet(); private val DO_F = DO.map { it[1] }.toSet()
}
