package app.bingepilot.core

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Fansub karaoke for a renderer without animation (Media3). A karaoke template ("fx" lines) draws every
 * syllable of a song as its own line, several times over (glow layers, before/after it is sung, the
 * highlight), plus drawn particles: one OP was 2864 lines for 19 lyrics. Media3 shows them all at once,
 * as text over the whole screen. [flatten] puts each lyric back together as one still line in its place,
 * and drops drawings (\p1), which Media3 would print as "m 0 0 l 10 ...".
 */
object AssKaraoke {

    /** The file with fx lines rebuilt as one line a lyric; the same text (the same instance) when there is nothing to do. */
    fun flatten(ass: String): String {
        val lines = ass.split('\n')
        val styleAlign = HashMap<String, Int>()
        var styleFormat: List<String>? = null
        var eventFormat: List<String>? = null
        var section = ""
        val out = ArrayList<String>(lines.size)
        val frags = ArrayList<Frag>()
        val loose = LinkedHashMap<String, Line>()
        var lastEvent = -1
        var firstFx = -1
        var changed = false
        for (raw in lines) {
            val line = raw.trimEnd('\r')
            val t = line.trimStart()
            if (t.startsWith("[")) section = t.lowercase()
            when {
                t.startsWith("Format:", true) && "styles" in section -> styleFormat = fields(t)
                t.startsWith("Format:", true) && "events" in section -> eventFormat = fields(t)
                t.startsWith("Style:", true) && styleFormat != null -> {
                    val f = styleFormat!!
                    val v = t.substringAfter(':').split(',', limit = f.size).map { it.trim() }
                    val name = v.getOrNull(f.indexOf("name")) ?: ""
                    v.getOrNull(f.indexOf("alignment"))?.toIntOrNull()?.let { styleAlign[name] = it }
                }
                t.startsWith("Dialogue:", true) && eventFormat != null -> {
                    val f = eventFormat!!
                    val v = t.substringAfter(':').split(',', limit = f.size)
                    val text = v.getOrNull(f.size - 1)
                    val effect = v.getOrNull(f.indexOf("effect"))?.trim() ?: ""
                    val start = v.getOrNull(f.indexOf("start"))?.let(::ms)
                    val end = v.getOrNull(f.indexOf("end"))?.let(::ms)
                    val style = v.getOrNull(f.indexOf("style"))?.trim()
                    if (text == null || start == null || end == null || style == null) { out += raw; continue }
                    if (FX.containsMatchIn(effect)) {
                        // A piece of a template: kept only as a syllable for the rebuilt line
                        changed = true
                        if (firstFx < 0) firstFx = out.size
                        val plain = plain(text)
                        if (DRAW.containsMatchIn(text) || plain.isBlank() || end <= start) continue
                        // No place of its own: a whole line drawn in layers; shown once, as it is
                        val place = PLACE.find(text)
                        if (place == null) { loose.putIfAbsent("$style|$start|$end|${plain.trim()}", Line(style, start, end, plain.trim())); continue }
                        val an = AN.find(text)?.groupValues?.get(1)?.toInt() ?: styleAlign[style] ?: 2
                        frags += Frag(style, place.groupValues[1].toDouble(), place.groupValues[2].toDouble(), an, plain, start, end)
                        continue
                    }
                    if (DRAW.containsMatchIn(text)) {
                        changed = true
                        val kept = undrawn(text)
                        if (plain(kept).isBlank()) continue
                        out += t.substringBefore(':') + ":" + v.dropLast(1).joinToString(",") + "," + kept
                        lastEvent = out.size - 1
                        continue
                    }
                    lastEvent = out.size
                }
            }
            out += raw
        }
        if (!changed) return ass
        val rebuilt = (rebuild(frags) + loose.values).sortedBy { it.start }.map { l ->
            val f = eventFormat!!
            "Dialogue: " + f.joinToString(",") { name ->
                when (name) {
                    "start" -> stamp(l.start); "end" -> stamp(l.end); "style" -> l.style
                    "text" -> l.text; "layer" -> "0"; "marginl", "marginr", "marginv" -> "0"
                    else -> ""
                }
            }
        }
        // Where the template was, so the file stays in time order
        out.addAll((if (firstFx >= 0) firstFx else lastEvent + 1).coerceIn(0, out.size), rebuilt)
        return out.joinToString("\n")
    }

    /**
     * Line by line, for a parser that sees one line at a time (an ASS track inside Matroska): template lines
     * (Effect `fx`) and drawings left out, since a line cannot be rebuilt from one syllable. [format] is the
     * Format line the lines follow, when [text] has none of its own. The same instance when nothing changed.
     */
    fun withoutTemplate(text: String, format: String? = null): String {
        var f = format?.let(::fields)
        var changed = false
        val out = ArrayList<String>()
        for (raw in text.split('\n')) {
            val t = raw.trimEnd('\r').trimStart()
            if (t.startsWith("Format:", true)) f = fields(t)
            val cols = f
            if (cols == null || !t.startsWith("Dialogue:", true)) { out += raw; continue }
            val v = t.substringAfter(':').split(',', limit = cols.size)
            val body = v.getOrNull(cols.size - 1)
            if (body == null) { out += raw; continue }
            if (FX.containsMatchIn(v.getOrNull(cols.indexOf("effect")) ?: "")) { changed = true; continue }
            if (DRAW.containsMatchIn(body)) {
                changed = true
                val kept = undrawn(body)
                if (plain(kept).isNotBlank()) out += t.substringBefore(':') + ":" + v.dropLast(1).joinToString(",") + "," + kept
                continue
            }
            out += raw
        }
        return if (changed) out.joinToString("\n") else text
    }

    private class Line(val style: String, val start: Long, val end: Long, val text: String)

    private class Frag(val style: String, val x: Double, val y: Double, val an: Int, val text: String, val start: Long, val end: Long)

    private class Group(val style: String, val y: Double, val an: Int, var start: Long, var end: Long) {
        val pieces = HashMap<Int, String>()
        val starts = HashSet<Long>()
        val ends = HashSet<Long>()
        fun fits(o: Group) = o.pieces.all { (x, t) -> pieces.none { (x2, t2) -> abs(x - x2) <= 3 && t != t2 } }
        fun shares(o: Group) = o.pieces.any { (x, t) -> pieces.any { (x2, t2) -> abs(x - x2) <= 3 && t == t2 } }
        fun take(o: Group) {
            o.pieces.forEach { (x, t) -> if (pieces.keys.none { abs(it - x) <= 3 }) pieces[x] = t }
            starts += o.starts; ends += o.ends
            start = minOf(start, o.start); end = maxOf(end, o.end)
        }
    }

    /**
     * Syllables to lines. One take of a line shares its start or its end (the template's layers), or a
     * syllable at the same place, close in time (the part before it is sung and the part after). Two
     * different syllables at the same place are never one line.
     */
    private fun rebuild(frags: List<Frag>): List<Line> {
        val byKey = LinkedHashMap<String, Group>()
        for (f in frags) {
            val g = byKey.getOrPut("${f.style}|${(f.y / 10).roundToInt()}|${f.start}|${f.end}") {
                Group(f.style, f.y, f.an, f.start, f.end).apply { starts += f.start; ends += f.end }
            }
            g.pieces.putIfAbsent(f.x.roundToInt(), f.text)
        }
        var groups = byKey.values.sortedWith(compareBy<Group> { it.start }.thenByDescending { it.end })
        do {
            var merged = false
            val out = ArrayList<Group>()
            for (g in groups) {
                val into = out.firstOrNull { m ->
                    m.style == g.style && abs(m.y - g.y) < 10 && m.start <= g.end + NEAR_MS && g.start <= m.end + NEAR_MS &&
                        m.fits(g) && (m.starts.any { it in g.starts } || m.ends.any { it in g.ends } || m.shares(g))
                }
                if (into != null) { into.take(g); merged = true } else out += g
            }
            groups = out
        } while (merged)

        val scale = groups.groupBy { it.style }.mapValues { (_, gs) ->
            val r = gs.flatMap { g ->
                val p = g.pieces.toSortedMap().entries.toList()
                p.zipWithNext { a, b -> span(a.value, b.value, g.an).takeIf { it > 0 }?.let { (b.key - a.key) / it } }.filterNotNull()
            }.sorted()
            r.getOrNull(r.size / 4) ?: 0.0
        }
        val lines = groups.map { g -> Line(g.style, g.start, g.end, place(g, scale[g.style] ?: 0.0)) to letters(g) }
        // Highlights and leftovers repeat a part of a line on screen at the time: the line stays
        val kept = ArrayList<Pair<Line, String>>()
        for (l in lines.sortedByDescending { it.second.length }) {
            if (l.second.isEmpty()) continue
            if (kept.any { (k, s) -> k.style == l.first.style && k.start < l.first.end && l.first.start < k.end && l.second in s }) continue
            kept += l
        }
        return kept.map { it.first }.sortedBy { it.start }
    }

    private fun letters(g: Group) = g.pieces.toSortedMap().values.joinToString("").filterNot { it.isWhitespace() }

    /** One line in the middle of where its syllables were, anchored as they were (top, middle or bottom). */
    private fun place(g: Group, s: Double): String {
        val p = g.pieces.toSortedMap().entries.toList()
        val c = ((g.an - 1) % 3) / 2.0
        val text = if (p.size == 1) p[0].value.trim()
            else if (p.any { it.value != it.value.trim() }) p.joinToString("") { it.value }.trim()
            else buildString {
                append(p[0].value)
                p.zipWithNext { a, b ->
                    val gap = (b.key - a.key) - s * span(a.value, b.value, g.an)
                    if (s > 0 && gap > SPACE_EM / 2 * s) append(' ')
                    append(b.value)
                }
            }
        val left = p.first().key - c * s * width(p.first().value)
        val right = p.last().key + (1 - c) * s * width(p.last().value)
        if (p.size == 1) return "{\\an${g.an}\\pos(${p[0].key},${g.y.roundToInt()})}$text"
        val row = (g.an - 1) / 3
        return "{\\an${row * 3 + 2}\\pos(${((left + right) / 2).roundToInt()},${g.y.roundToInt()})}$text"
    }

    /** Distance between two anchors with no space between the syllables, in em ([an]: left, center, right). */
    private fun span(a: String, b: String, an: Int): Double {
        val c = ((an - 1) % 3) / 2.0
        return width(a) * (1 - c) + width(b) * c
    }

    /** A rough proportional width in em: enough to tell a space between syllables from none. */
    internal fun width(s: String) = s.sumOf { ch ->
        when (ch) {
            ' ' -> SPACE_EM
            in "il.,:;'|!" -> 0.24; in "jftI" -> 0.3; 'r' -> 0.36; in "sczJ\"" -> 0.5
            in "FTLZ" -> 0.62; in "ABEKPSVXY" -> 0.67; in "CDHNRUw" -> 0.72; in "GOQ" -> 0.78
            'm', 'M' -> 0.84; 'W' -> 0.95
            else -> 0.56
        }
    }

    /** Text with the parts in drawing mode (\p1 until \p0) left out. */
    private fun undrawn(text: String): String {
        val sb = StringBuilder()
        var drawing = false
        var i = 0
        while (i < text.length) {
            if (text[i] == '{') {
                val close = text.indexOf('}', i).let { if (it < 0) text.length - 1 else it }
                val block = text.substring(i, close + 1)
                DRAW_ANY.findAll(block).lastOrNull()?.let { drawing = it.groupValues[1] != "0" }
                sb.append(block); i = close + 1
            } else { if (!drawing) sb.append(text[i]); i++ }
        }
        return sb.toString()
    }

    private fun plain(t: String) = t.replace(TAGS, "").replace("\\N", " ").replace("\\n", " ").replace("\\h", " ")

    private fun fields(format: String) = format.substringAfter(':').split(',').map { it.trim().lowercase() }

    private fun ms(s: String): Long? {
        val p = s.trim().split(':')
        if (p.size != 3) return null
        val h = p[0].toLongOrNull() ?: return null
        val m = p[1].toLongOrNull() ?: return null
        val sec = p[2].toDoubleOrNull() ?: return null
        return ((h * 3600 + m * 60) * 1000) + (sec * 1000).roundToInt()
    }

    private fun stamp(ms: Long): String {
        val cs = (ms + 5) / 10
        return "%d:%02d:%02d.%02d".format(cs / 360000, cs / 6000 % 60, cs / 100 % 60, cs % 100)
    }

    /** A template's output: "fx", or e.g. "Effector [fx]". */
    private val FX = Regex("""\bfx\b""", RegexOption.IGNORE_CASE)
    private val PLACE = Regex("""\\(?:pos|move)\(\s*(-?[0-9.]+)\s*,\s*(-?[0-9.]+)""")
    private val AN = Regex("""\\an([1-9])""")
    private val DRAW = Regex("""\{[^}]*\\p[1-9]""")
    private val DRAW_ANY = Regex("""\\p([0-9]+)""")
    private val TAGS = Regex("""\{[^}]*\}""")

    /** Two takes of a line this close in time (ms) may be the parts before and after it is sung. */
    private const val NEAR_MS = 2500L
    private const val SPACE_EM = 0.28
}
