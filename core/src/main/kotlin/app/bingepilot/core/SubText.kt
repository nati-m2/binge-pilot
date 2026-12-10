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

    private fun stamp(ms: Long) = "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)

    fun toSrt(cues: List<Cue>) = cues.withIndex().joinToString("\n") { (i, c) ->
        "${i + 1}\n${stamp(c.startMs)} --> ${stamp(c.endMs)}\n${c.text}\n"
    }

    /** One cue's lines as a single sentence for the translator ("go back to\nthat castle"). */
    fun flat(text: String) = text.lines().joinToString(" ") { it.trim() }.replace(Regex("""\s+"""), " ").trim()

    /** Machine translation output tidied: ML Kit puts "ללא שם:" (Untitled:) before some lines. */
    fun tidy(text: String) = text.replace(Regex("""^\s*(ללא שם|Untitled)\s*:\s*"""), "").trim()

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
