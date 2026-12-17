package app.bingepilot.core

/** Subtitle lines with their text (SRT, WebVTT, ASS/SSA), and SRT out. For machine translation. */
object SubText {
    data class Cue(val startMs: Long, val endMs: Long, val text: String)

    private val ARROW = Regex("""(?:(\d+):)?(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(?:(\d+):)?(\d{2}):(\d{2})[,.](\d{1,3})""")
    private val ASS = Regex("""^Dialogue:\s*[^,]*,(\d+):(\d{2}):(\d{2})\.(\d{1,3}),(\d+):(\d{2}):(\d{2})\.(\d{1,3}),(?:[^,]*,){6}(.*)$""",
        RegexOption.MULTILINE)
    private val TAGS = Regex("""<[^>]+>|\{[^}]*\}""")

    private fun ms(h: String, m: String, s: String, f: String) =
        ((h.ifEmpty { "0" }.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + f.padEnd(3, '0').take(3).toLong()

    fun parse(text: String): List<Cue> {
        val t = text.replace("\r", "").removePrefix("\uFEFF")
        val out = mutableListOf<Cue>()
        val lines = t.lines()
        var i = 0
        while (i < lines.size) {
            val m = ARROW.find(lines[i])
            if (m == null) { i++; continue }
            val g = m.groupValues
            val body = mutableListOf<String>()
            i++
            while (i < lines.size && lines[i].isNotBlank() && !ARROW.containsMatchIn(lines[i])) body += lines[i++]
            out += Cue(ms(g[1], g[2], g[3], g[4]), ms(g[5], g[6], g[7], g[8]), body.joinToString("\n") { it.replace(TAGS, "").trim() }.trim())
        }
        if (out.isEmpty()) ASS.findAll(t).forEach { m ->
            val g = m.groupValues
            val body = g[9].replace(TAGS, "").replace("""\N""", "\n").replace("""\n""", "\n").replace("""\h""", " ").trim()
            out += Cue(ms(g[1], g[2], g[3], g[4]) , ms(g[5], g[6], g[7], g[8]), body)
        }
        return out.filter { it.endMs > it.startMs && it.text.isNotBlank() }.sortedBy { it.startMs }
    }

    // Hearing-impaired extras: [wind blowing], (sighs) alone on a line, "WOMAN:" or "[WOMAN]" before the words
    private val SOUND = Regex("""\[[^\]]*]""")
    private val PAREN_LINE = Regex("""^\s*-?\s*\([^)]*\)\s*$""")
    private val LABEL = Regex("""^(\s*-?\s*)[A-Z][A-Z0-9 .'#&-]{2,24}:\s+""")

    /**
     * Without the hearing-impaired extras, for translation: sounds in brackets, a line that is only a
     * parenthesis, speaker names in capitals. A cue left with no words is dropped; times stay as they are.
     */
    fun withoutSdh(cues: List<Cue>): List<Cue> = cues.mapNotNull { c ->
        val lines = c.text.lines().map { l ->
            if (PAREN_LINE.matches(l)) return@map ""
            val t = l.replace(SOUND, "").replace(LABEL) { it.groupValues[1] }.replace(Regex("""\s{2,}"""), " ").trim()
            // "-" left from a dialogue line that was only a sound
            if (t == "-" || t.isBlank()) "" else t.replace(Regex("""^-\s*"""), "-")
        }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) null else c.copy(text = lines.joinToString("\n"))
    }

    private fun stamp(ms: Long) = "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)

    fun toSrt(cues: List<Cue>) = cues.withIndex().joinToString("\n") { (i, c) ->
        "${i + 1}\n${stamp(c.startMs)} --> ${stamp(c.endMs)}\n${c.text}\n"
    }

    /** One cue's lines as a single sentence for the translator ("go back to\nthat castle"). */
    fun flat(text: String) = text.lines().joinToString(" ") { it.trim() }.replace(Regex("""\s+"""), " ").trim()

    /** What goes to the translator: a sentence or one speaker's words, the cues it fills, a speaker dash or not. */
    data class Piece(val text: String, val cues: List<Int>, val dash: Boolean = false)

    private val SPEAKER = Regex("""(?<=[.?!…"])\s+-(?!-)\s*""")
    private const val CLOSED = ".?!…\"')]♪"

    /**
     * A cue with speaker dashes ("-Where's my wife? -Your wife -- She's gone.", or one line per speaker):
     * each speaker's words without the dash. Null when it has no dash ("--" is a pause, not a speaker).
     */
    fun speakers(text: String): List<String>? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        fun dashed(l: String) = l.startsWith("-") && !l.startsWith("--")
        if (lines.isEmpty()) return null
        val segs = if (lines.size > 1 && lines.drop(1).any(::dashed)) {
            // One line per speaker; a line without a dash goes on with the one before
            lines.fold(mutableListOf<String>()) { acc, l -> if (acc.isEmpty() || dashed(l)) acc += l else acc[acc.size - 1] += " $l"; acc }
        } else {
            val f = flat(text)
            if (!dashed(f)) return null
            f.split(SPEAKER)
        }
        if (!dashed(segs.first()) && segs.size < 2) return null
        return segs.map { flat(it.removePrefix("-")) }.filter { it.isNotEmpty() }.ifEmpty { null }
    }

    /** "Y-Yes", "W-W-Wait": the word alone. The model reads the stutter as a word ("...לך-Y."). */
    fun unstutter(text: String): String = FRAGMENT.replace(STUTTER.replace(text, ""), "").replace(Regex("""\s{2,}"""), " ").trim()
    private val STUTTER = Regex("\\b(\\p{L}{1,2})-(?=(?:\\1-)*\\1)", RegexOption.IGNORE_CASE)
    // What a stutter leaves when it breaks off ("Wh—", "Th-"): no vowel, so no word; the model made up lines for it
    private val FRAGMENT = Regex("""(?<![\p{L}'])[b-df-hj-np-tv-xz]{1,2}[-—–]+(?=\s|$)""", RegexOption.IGNORE_CASE)

    // A sentence ends at . ? ! or … (closing quotes after), before a capital, a quote, ¿ ¡ or a digit
    private val SENTENCE_END = Regex("""[.?!…]+["'”’)\]]*\s+(?=[\p{Lu}"'“‘¿¡\d])""")
    private val LAST_WORD = Regex("""(\p{L}+)$""")
    private val ABBREVIATIONS = setOf("mr", "mrs", "ms", "dr", "st", "jr", "sr", "prof", "mt", "vs", "etc", "lt", "sgt",
        "capt", "col", "gen", "gov", "rev", "no", "sen", "rep", "pres", "det", "insp", "supt", "ave", "blvd", "inc", "co", "corp")

    /**
     * [text] cut into sentences ("Then who is? It's just the two of us." -> two). The model is trained on
     * single sentences and often drops all but one of two or more. "Mr. Haller" and "J. Edgar" stay whole.
     */
    fun sentences(text: String): List<String> {
        val out = mutableListOf<String>()
        var start = 0
        for (m in SENTENCE_END.findAll(text)) {
            if (m.value.startsWith(".") && !m.value.startsWith("..")) {
                val word = LAST_WORD.find(text.substring(start, m.range.first))?.value
                if (word != null && (word.lowercase() in ABBREVIATIONS || (word.length == 1 && word[0].isUpperCase()))) continue
            }
            out += text.substring(start, m.range.last + 1).trim()
            start = m.range.last + 1
        }
        out += text.substring(start).trim()
        return out.filter { it.isNotEmpty() }
    }

    /** Each text translated sentence by sentence ([sentences]) in one call of [run], its sentences joined again. */
    inline fun bySentence(texts: List<String>, run: (List<String>) -> List<String>): List<String> {
        val parts = texts.map { t -> sentences(t).ifEmpty { listOf(t) } }
        val out = run(parts.flatten())
        var i = 0
        return parts.map { p -> out.subList(i, i + p.size).also { i += p.size }.joinToString(" ") { it.trim() }.trim() }
    }

    /** "UNDERSTOOD. BE CAREFUL." -> "Understood. Be careful." (translators misread capitals); other text as is. */
    fun sentenceCase(text: String): String {
        val letters = text.filter { it.isLetter() }
        if (letters.length < 4 || letters.any { it.isLowerCase() }) return text
        val sb = StringBuilder(text.lowercase())
        var start = true
        for (i in sb.indices) {
            if (sb[i].isLetter()) { if (start) sb.setCharAt(i, sb[i].uppercaseChar()); start = false }
            else if (sb[i] in ".?!") start = true
        }
        return sb.toString().replace(Regex("""\bi\b"""), "I")
    }

    /**
     * The text to translate: speakers apart, and a sentence that runs on into the next cues ("…and I" /
     * "just want to be awesome in space.") whole, up to 3 cues close together, so it is not cut in two.
     */
    fun pieces(cues: List<Cue>): List<Piece> {
        val out = mutableListOf<Piece>()
        var i = 0
        while (i < cues.size) {
            speakers(cues[i].text)?.let { sp -> sp.forEach { out += Piece(unstutter(sentenceCase(it)), listOf(i), true) }; i++; continue }
            val chain = mutableListOf(i)
            var text = flat(cues[i].text)
            while (chain.size < 3) {
                val j = chain.last() + 1
                if (j >= cues.size || cues[j].startMs - cues[chain.last()].endMs > 2000 || speakers(cues[j].text) != null) break
                val next = flat(cues[j].text)
                val dots = (text.endsWith("...") || text.endsWith("…")) && (next.startsWith("...") || next.startsWith("…"))
                val open = text.isNotEmpty() && text.last() !in CLOSED
                if (!(dots || (open && next.firstOrNull()?.isLowerCase() == true)) || text.length + next.length > 220) break
                text = if (dots) text.trimEnd('.', '…') + " " + next.trimStart('.', '…') else "$text $next"
                chain += j
            }
            out += Piece(unstutter(sentenceCase(text)), chain)
            i = chain.last() + 1
        }
        return out
    }

    /** [n] parts of [text] at spaces, sized like [weights] (the English of each cue), at punctuation when close. */
    fun split(text: String, weights: List<Int>): List<String> {
        val n = weights.size
        val words = text.split(' ').filter { it.isNotEmpty() }
        if (n == 1) return listOf(text)
        if (words.size < n) return listOf(text) + List(n - 1) { "…" }
        val total = weights.sum().coerceAtLeast(1).toDouble()
        val ends = words.runningFold(0) { a, w -> a + w.length + 1 }.drop(1) // chars after each word
        val cuts = mutableListOf(0)
        var acc = 0
        for (k in 0 until n - 1) {
            acc += weights[k]
            val target = acc / total * text.length
            val lo = cuts.last() + 1; val hi = words.size - (n - 1 - k)
            // Nearest to the English share; after a comma or full stop when one is close (else text moves to the wrong cue)
            cuts += (lo..hi).minBy {
                val d = kotlin.math.abs(ends[it - 1] - target)
                if (words[it - 1].last() in ",.?!…:;" && d <= text.length * 0.15) d * 0.3 else d
            }
        }
        cuts += words.size
        return (0 until n).map { words.subList(cuts[it], cuts[it + 1]).joinToString(" ") }
    }

    /** Each cue's text from the translated [pieces] ([out], same order): speakers on their own dashed lines. */
    fun assemble(cues: List<Cue>, pieces: List<Piece>, out: List<String>): List<String> {
        val res = List(cues.size) { mutableListOf<String>() }
        pieces.forEachIndexed { k, p ->
            val t = out[k].trim()
            if (p.cues.size == 1) res[p.cues[0]] += if (p.dash) "-$t" else t
            else split(t, p.cues.map { flat(cues[it].text).length }).forEachIndexed { n, s -> res[p.cues[n]] += s }
        }
        return res.map { if (it.size > 1) it.joinToString("\n") else wrap(it.firstOrNull() ?: "") }
    }

    // A web address or mail anywhere; credit words only where a credit line starts ("Subtitles by X",
    // "Synced and corrected by Y"), so dialogue like "it was translated by my aunt" is still translated
    private val CREDIT = Regex(
        """(?i)(www\.|https?://|\S@\S|\w\.(com|net|org|tv)\b|^[\s\-"'♪]*(subtitles?|subs|captions?|captioned|captioning|synced|sync|resync|ripped|encoded|corrected|translated|transcript)( and \w+)?( (sponsored|provided|paid for|made possible|performed))? by\b|\b(opensubtitles|addic7ed|subscene|podnapisi)\b)""")

    /** Name in the credit of every machine translation, both engines. */
    const val CREDIT_NAME = "OpusSubPilot"
    private val CREDIT_BY = mapOf(
        "he" to "תורגם על ידי", "iw" to "תורגם על ידי", "es" to "Traducido por", "fr" to "Traduit par",
        "de" to "Übersetzt von", "pt" to "Traduzido por", "ru" to "Перевод:", "ar" to "ترجمة",
    )

    /** Right-to-left subtitle languages that have credit words. */
    private val RTL = setOf("he", "iw", "ar")

    /** "Translated by OpusSubPilot" in the subtitle's language [lang] (reading order). */
    fun creditLine(lang: String, name: String = CREDIT_NAME) = (CREDIT_BY[lang] ?: "Translated by") + " " + name

    /**
     * [cues] plus the credit for 3 seconds, never over a line, the other cues untouched. Where: the first
     * quiet of 4 s in the first 10 minutes (before the first line counts), else after the last line.
     */
    fun withCredit(cues: List<Cue>, lang: String, name: String = CREDIT_NAME): List<Cue> {
        if (cues.isEmpty()) return cues
        // Subtitle lines are laid out left to right (see ltrOrder): in a right-to-left language the name goes
        // first, so the line shows in reading order
        val line = if (lang in RTL) name + " " + CREDIT_BY.getValue(lang) else creditLine(lang, name)
        val sorted = cues.sortedBy { it.startMs }
        var quietFrom = 0L // end of the lines so far (they may overlap)
        var at: Long? = null
        for (c in sorted) {
            if (quietFrom > 600_000) break
            if (c.startMs - quietFrom >= 4000) { at = if (quietFrom == 0L) c.startMs - 3500 else quietFrom + 500; break }
            quietFrom = maxOf(quietFrom, c.endMs)
        }
        val start = at ?: (sorted.maxOf { it.endMs } + 500)
        return (sorted + Cue(start, start + 3000, line)).sortedBy { it.startMs }
    }

    /** A subtitle credit or a web address: translators make up credits for these, so they stay as they are. */
    fun isCredit(text: String) = CREDIT.containsMatchIn(text)

    private const val PUNCT = ".,?!:;…\"'-–—"

    /**
     * Hebrew line in the order Hebrew subtitle files use for left-to-right renderers: the closing punctuation
     * first, an opening dash or quote last ("?מי אתה", "!ליין-"). Players draw them so it lands right.
     */
    fun ltrOrder(line: String): String {
        val t = line.trim()
        val tail = t.takeLastWhile { it in PUNCT || it == ' ' }
        val head = t.dropLast(tail.length).takeWhile { it in PUNCT || it == ' ' }
        val core = t.substring(head.length, t.length - tail.length)
        if (core.isEmpty()) return t
        return tail.trim().reversed() + core + head.trim().reversed()
    }

    /** Long text back on two lines at the space nearest the middle (subtitle style). */
    fun wrap(text: String, max: Int = 42): String {
        if (text.length <= max || '\n' in text) return text
        val mid = text.length / 2
        val cut = text.indices.filter { text[it] == ' ' }.minByOrNull { kotlin.math.abs(it - mid) } ?: return text
        return text.substring(0, cut) + "\n" + text.substring(cut + 1)
    }
}
