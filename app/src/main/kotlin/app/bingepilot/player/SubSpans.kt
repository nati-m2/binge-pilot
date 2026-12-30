package app.bingepilot.player

import android.text.BidiFormatter
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextDirectionHeuristics

/**
 * Colours and italics of a right-to-left subtitle, placed so that Media3 draws them over the right letters.
 *
 * Before it draws such a text, Media3 (BidiUtils.wrapText, 1.11.1) puts invisible direction marks around each line, and
 * moves the spans by one mark a side. In an app that runs in Hebrew or Arabic there are two a side, so the last letters
 * lost their colour: one in the first line, three in the second. Here the spans go ahead by what it will miss, and the
 * marks added at the end of each line are their room. PlayerTest.colouredLines asks Media3 itself, for the day it changes.
 */
internal fun forRtl(text: CharSequence): CharSequence {
    if (text !is Spanned || text.none(::isRtl)) return text
    val spans = text.getSpans(0, text.length, Any::class.java)
    if (spans.isEmpty()) return text
    val wrap = BidiFormatter.getInstance()
    val out = SpannableStringBuilder()
    class Line(val from: Int, val to: Int, val at: Int)
    val lines = ArrayList<Line>()
    var real = 0; var counted = 0; var from = 0
    text.split('\n').forEach { line ->
        if (lines.isNotEmpty()) out.append('\n')
        // Between two marks of its own a line gets none from Media3 in a left-to-right app
        val own = "$LRM$line$LRM"
        val marked = wrap.unicodeWrap(own, TextDirectionHeuristics.LTR)
        val marks = marked.length - own.length; val before = marked.indexOf(own)
        real += before; if (marks > 0) counted++
        val short = (real - counted).coerceAtLeast(0)
        lines += Line(from, from + line.length, out.length + 1 + short)
        out.append(own).append("$LRM".repeat(short))
        real += marks - before; if (marks > 0) counted++
        from += line.length + 1
    }
    spans.forEach { s ->
        // An end at a line break belongs to the line it touches
        val start = text.getSpanStart(s); val end = text.getSpanEnd(s)
        val a = lines.firstOrNull { start < it.to } ?: return@forEach
        val b = lines.lastOrNull { end > it.from } ?: return@forEach
        val first = a.at + (start - a.from).coerceAtLeast(0); val last = b.at + (end - b.from).coerceAtMost(b.to - b.from)
        if (first < last) out.setSpan(s, first, last, text.getSpanFlags(s))
    }
    return out
}

private const val LRM = '‎'

private fun isRtl(c: Char) = when (Character.getDirectionality(c)) {
    Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC,
    Character.DIRECTIONALITY_RIGHT_TO_LEFT_EMBEDDING, Character.DIRECTIONALITY_RIGHT_TO_LEFT_OVERRIDE -> true
    else -> false
}
