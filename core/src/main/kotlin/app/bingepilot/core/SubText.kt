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
    fun unstutter(text: String): String = STUTTER.replace(text, "").let { t -> FRAGMENT.replace(t) { m -> if (isWord(t, m)) m.value else "" } }
        .replace(Regex("""\s{2,}"""), " ").trim()
    private val STUTTER = Regex("\\b(\\p{L}{1,2})-(?=(?:\\1-)*\\1)", RegexOption.IGNORE_CASE)
    // What a stutter leaves when it breaks off ("Wh—", "Th-"): no vowel, so no word; the model made up lines for it
    private val FRAGMENT = Regex("""(?<![\p{L}\d'.])([b-df-hj-np-tv-xz]{1,2})[-—–]+(?=\s|$)""", RegexOption.IGNORE_CASE)
    /** Not a stutter's rest but a word: "his TV—", "Plan B--", "a T- shirt", "Dr—", "C- 24". */
    private fun isWord(t: String, m: MatchResult): Boolean {
        val w = m.groupValues[1]; val before = t.substring(0, m.range.first).trimEnd()
        val after = t.substring(m.range.last + 1).trimStart()
        if (after.startsWith(w, ignoreCase = true)) return false // "W-- What?"
        val first = before.isEmpty() || !before.last().let { it.isLetterOrDigit() || it == ',' }
        return w.lowercase() in ABBREVIATIONS || (w.all { it.isUpperCase() } && (w.length > 1 || !first)) || after.firstOrNull()?.isDigit() == true
    }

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
        var start = 0
        return sentenceEnds(text).map { e -> text.substring(start, e).trim().also { start = e } }.filter { it.isNotEmpty() }
    }

    /**
     * Where each sentence of [text] ends (the last is text.length). "Hmph." or "Tch." stays with the next
     * sentence, or the one before when last: alone, the model copies them in English ("Hmm." it translates).
     */
    fun sentenceEnds(text: String): List<Int> {
        val ends = mutableListOf<Int>()
        var start = 0
        for (m in SENTENCE_END.findAll(text)) {
            if (m.value.startsWith(".") && !m.value.startsWith("..")) {
                val word = LAST_WORD.find(text.substring(start, m.range.first))?.value
                // "No. 5", but "No. I don't"; "J. Edgar", but "So am I. Let's go."
                val short = if (word?.lowercase() == "no") text[m.range.last + 1].isDigit() else word?.lowercase() in ABBREVIATIONS
                if (word != null && (short || (word.length == 1 && word[0].isUpperCase() && word != "I"))) continue
            }
            ends += m.range.last + 1
            start = m.range.last + 1
        }
        ends += text.length
        var i = 0
        while (ends.size > 1 && i < ends.size) {
            val from = if (i == 0) 0 else ends[i - 1]
            if (isInterjection(text.substring(from, ends[i]))) ends.removeAt(if (i < ends.size - 1) i else i - 1) else i++
        }
        return ends
    }

    private val INTERJECTION = Regex("""(?i)^[\s"'“‘(]*(hmph|humph|tch|tsk|pfft|psst)[.?!…\s"'”’)]*$""")
    private fun isInterjection(s: String) = INTERJECTION.matches(s)

    /** Joins the translated sentences of one piece; [assemble] cuts a piece over its cues at these first. */
    const val SENTENCE_SEP = '\u2029'

    /** Each text translated sentence by sentence ([sentences]) in one call of [run], its sentences joined again. */
    inline fun bySentence(texts: List<String>, run: (List<String>) -> List<String>): List<String> {
        val parts = texts.map { t -> sentences(t).ifEmpty { listOf(t) } }
        val out = run(parts.flatten())
        var i = 0
        return parts.map { p ->
            out.subList(i, i + p.size).also { i += p.size }.map { it.trim().replace(SENTENCE_SEP, ' ') }
                .filter { it.isNotEmpty() }.joinToString(SENTENCE_SEP.toString())
        }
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
                text = join(text, next, dots)
                chain += j
            }
            out += Piece(unstutter(sentenceCase(text)), chain)
            i = chain.last() + 1
        }
        return out
    }

    private fun join(text: String, next: String, dots: Boolean) =
        if (dots) text.trimEnd('.', '…') + " " + next.trimStart('.', '…') else "$text $next"

    // An English part that ends at a pause: the Hebrew is cut at its comma when there is one, even further off
    private fun pause(s: String) = s.trimEnd().let { it.endsWith(",") || it.endsWith(";") || it.endsWith(":") || it.endsWith("--") || it.endsWith("—") }

    /** [n] parts of [text] at spaces, sized like [weights] (the English of each cue), at punctuation when close. */
    fun split(text: String, weights: List<Int>, pauses: List<Boolean> = emptyList()): List<String> {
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
            // Nearest to the English share; after a comma or full stop when one is close (else text moves to the wrong
            // cue). Where the English part ends at a comma, the Hebrew comma wins from further off
            val dist = { i: Int -> kotlin.math.abs(ends[i - 1] - target) }
            val commas = if (pauses.getOrElse(k) { false })
                (lo..hi).filter { words[it - 1].last() in ",;:—" && dist(it) <= text.length * 0.35 } else emptyList()
            cuts += commas.minByOrNull(dist) ?: (lo..hi).minBy {
                val d = dist(it)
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
            if (p.cues.size == 1) { val one = t.replace(SENTENCE_SEP, ' '); res[p.cues[0]] += if (p.dash) "-$one" else one }
            else spread(cues, p.cues, t).forEachIndexed { n, s -> res[p.cues[n]] += s }
        }
        return res.map { if (it.size > 1) it.joinToString("\n") else wrap(it.firstOrNull() ?: "") }
    }

    /**
     * A piece of several cues ([idx]) translated as [t], back onto them. Translated sentence by sentence
     * ([SENTENCE_SEP]): a sentence inside one cue goes there whole, and only a sentence that runs over cues is cut,
     * by the share of its English in each. Else (sentences do not match up) the whole text is cut by share.
     */
    private fun spread(cues: List<Cue>, idx: List<Int>, t: String): List<String> {
        val texts = idx.map { flat(cues[it].text) }
        val he = t.split(SENTENCE_SEP).map { it.trim() }
        if (he.size > 1) {
            // The piece's English as pieces() made it, with where each cue ends in it
            val cueEnds = mutableListOf<Int>()
            var en = texts[0]; cueEnds += en.length
            for (j in 1 until texts.size) {
                val dots = (en.endsWith("...") || en.endsWith("…")) && (texts[j].startsWith("...") || texts[j].startsWith("…"))
                en = join(en, texts[j], dots); cueEnds += en.length
            }
            val sEnds = sentenceEnds(sentenceCase(en))
            if (sEnds.size == he.size) {
                val parts = List(idx.size) { mutableListOf<String>() }
                var sStart = 0
                he.forEachIndexed { i, h ->
                    val sEnd = sEnds[i]
                    // English letters of sentence i in each cue
                    var cStart = 0
                    val share = cueEnds.mapIndexed { j, cEnd ->
                        val a = maxOf(sStart, cStart); val b = minOf(sEnd, cEnd); cStart = cEnd
                        if (b > a) en.substring(a, b).count { it.isLetterOrDigit() } else 0
                    }
                    val on = share.indices.filter { share[it] > 0 }.ifEmpty { listOf(share.indices.last) }
                    if (on.size == 1) parts[on[0]] += h
                    else {
                        val pauses = on.dropLast(1).map { j -> pause(en.substring(maxOf(sStart, if (j == 0) 0 else cueEnds[j - 1]), cueEnds[j])) }
                        split(h, on.map { share[it] }, pauses).forEachIndexed { n, s -> parts[on[n]] += s }
                    }
                    sStart = sEnd
                }
                return parts.map { it.filter { s -> s.isNotEmpty() && s != "…" }.joinToString(" ").ifEmpty { "…" } }
            }
        }
        return split(he.joinToString(" "), texts.map { it.length }, texts.dropLast(1).map { pause(it) })
    }

    // A web address or mail anywhere; credit words only where a credit line starts ("Subtitles by X",
    // "Synced and corrected by Y"), so dialogue like "it was translated by my aunt" is still translated
    private val CREDIT = Regex(
        """(?i)(www\.|https?://|\S@\S|\w\.(com|net|org|tv)\b|^[\s\-"'♪]*(subtitles?|subs|captions?|captioned|captioning|synced|sync|resync|ripped|encoded|corrected|translated|transcript)( and \w+)?( (sponsored|provided|paid for|made possible|performed))? by\b|\b(opensubtitles|addic7ed|subscene|podnapisi)\b)""")

    /** Name in the credit of every machine translation, both engines. */
    const val CREDIT_NAME = "OpusSubPilot"
    /** A model's name: one to three capitalized Latin words. */
    const val MODEL_NAME = "[A-Z][A-Za-z]{1,14}( [A-Z][A-Za-z]{1,14}){0,2}"
    private val CREDITED = Regex("$CREDIT_NAME( [0-9]+| $MODEL_NAME)?")

    /** The name in the credit line of the translation [srt], with the model's name (or version, in older ones). */
    fun creditedTo(srt: String) = CREDITED.find(srt)?.value ?: CREDIT_NAME

    // Up to 0.6.0 the title was the maker's name alone
    private val SIGNED = Regex("(?:.+ - )?($CREDIT_NAME(?: [0-9]+| $MODEL_NAME)?)")

    /** Who made a subtitle on a server, by its [title] ([signed]): our own name (a translation the app put there), or null. */
    fun uploadedBy(title: String?): String? = title?.removeSuffix(".srt")?.let { SIGNED.matchEntire(it)?.groupValues?.get(1) }

    /**
     * The name of a translation of [m] made by [by], on the server and on the device: "Show S01E22 - OpusSubPilot Nemo",
     * "Film (2010) - OpusSubPilot Nemo". It says what the file is with no database to ask. Fit for a file name.
     */
    fun signed(m: Item, by: String): String {
        fun two(n: Int) = n.toString().padStart(2, '0')
        val number = if (m.type == ItemType.Episode && m.parentIndex != null && m.index != null) "S${two(m.parentIndex)}E${two(m.index)}" else null
        val title = if (m.type != ItemType.Episode) m.title + (m.year?.let { " ($it)" } ?: "")
            else if (number != null) m.showTitle.orEmpty() else listOfNotNull(m.showTitle, m.title).joinToString(" ")
        var name = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim()
        // A file name holds 255 bytes, and a letter is up to 4; the episode's number stays
        while (name.toByteArray().size > 140) name = name.dropLast(if (name.last().isLowSurrogate()) 2 else 1).trimEnd()
        return listOfNotNull(listOfNotNull(name.ifEmpty { null }, number).joinToString(" ").ifEmpty { null }, by).joinToString(" - ")
    }

    /**
     * A translation being made again, over the one it will replace: the lines that are [ready], and those of [old]
     * where there is none yet. A line of [old] is covered by one over more than half of the shorter of the two.
     */
    fun over(old: List<Cue>, ready: List<Cue>): List<Cue> {
        val new = ready.sortedBy { it.startMs }
        var from = 0
        val left = old.sortedBy { it.startMs }.filter { o ->
            while (from < new.size && new[from].endMs <= o.startMs) from++
            var i = from
            var covered = CREDIT_NAME in o.text // the credit is of the old one
            while (!covered && i < new.size && new[i].startMs < o.endMs) {
                val n = new[i++]
                covered = 2 * (minOf(o.endMs, n.endMs) - maxOf(o.startMs, n.startMs)) > minOf(o.endMs - o.startMs, n.endMs - n.startMs)
            }
            !covered
        }
        return (new + left).sortedBy { it.startMs }
    }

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

    // A Japanese word in Latin letters: syllables (consonant, y, vowel), n, and doubled consonants
    // Hepburn: "ti", "si", "tu", "fire" are no syllables of it
    private val ROMAJI_WORD = Regex("""^(?:(?:[sc]h|t?ch|ssh|kk|ss|tt|pp|[kgszjtdnhbmpr])?[aueo]|(?:ssh|sh|t?ch|kk|pp|[jkgnhbmpr])?i|(?:kk|pp|[kgnhbmpr])?y[auo]|w[ao]|fu|t?tsu|n)+$""")
    private val PARTICLES = setOf("wo", "ga", "ni", "wa", "ne", "ka", "kimi", "boku", "bokura", "sekai", "kokoro", "yume", "datte", "dake", "naka")
    /** English words of such syllables: with one of these a long word proves nothing ("I see someone."). */
    private val ENGLISH = setOf("i", "you", "he", "she", "we", "be", "are", "see", "a", "an", "in", "on", "someone", "imagine", "suppose", "message",
        "opinion", "kitchen", "machine", "separate", "chinese", "japanese", "nonsense", "mountain", "guarantee", "operate", "episode")

    /**
     * A sung line in Japanese written in Latin letters ("Kowasunda bokura no tame ni"): the model turns it into
     * nonsense, so it stays as it is. Most words syllables only, and a particle or a long word ("kono sekai wo");
     * no capitals after the first word (names).
     */
    fun isRomaji(text: String): Boolean {
        val raw = flat(text).split(Regex("""[^\p{L}']+""")).filter { it.isNotEmpty() }
        // A capital after the first word is a name ("No... Hanako Yamada?!"), lyrics are written in small letters
        if (raw.drop(1).any { it[0].isUpperCase() }) return false
        val words = raw.map { it.lowercase() }
        if (words.isEmpty() || words.any { it.any { c -> c !in 'a'..'z' } }) return false
        // On a computer the pattern runs out of stack on a "word" of 1,500 letters
        val jp = words.filter { it.length <= 100 && ROMAJI_WORD.matches(it) }
        if (words.size == 1) return jp.size == 1 && words[0].length >= 11
        return words.size >= 3 && jp.size >= words.size * 0.8 &&
            (jp.any { it in PARTICLES } || (jp.any { it.length >= 7 } && words.none { it in ENGLISH }))
    }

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
