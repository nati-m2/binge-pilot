package app.bingepilot.core

/**
 * A machine translation filled like a player's buffer: from where the viewer is,
 * forward, while what is ready is already shown. What was translated stays (a seek back costs nothing);
 * past the end it goes back for what was skipped, so the whole file is done in the end.
 *
 * [cues] are the English ones, [pieces] what goes to the translator ([SubText.pieces]); [keep] marks
 * pieces left as they are (credits). Positions are the English file's times. A run that stops half way
 * is thrown away (the model is local, and a half-done file only makes bugs).
 */
class MtBuffer(private val cues: List<SubText.Cue>, val pieces: List<SubText.Piece>, keep: List<Boolean>) {
    /** Each piece's text so far: the translation, the original for kept ones, null while waiting. */
    val out: Array<String?> = Array(pieces.size) { if (keep[it]) pieces[it].text else null }

    private val startMs = LongArray(pieces.size) { cues[pieces[it].cues.first()].startMs }
    private val endMs = LongArray(pieces.size) { cues[pieces[it].cues.last()].endMs }
    /** Pieces in time order (pieces() keeps cue order, but speakers of one cue share a start). */
    private val order = pieces.indices.sortedWith(compareBy({ startMs[it] }, { it }))
    /** The pieces each cue is made of: a cue is ready when all of them are. */
    private val ofCue = List(cues.size) { mutableListOf<Int>() }.also { l -> pieces.forEachIndexed { k, p -> p.cues.forEach { l[it] += k } } }

    val total get() = cues.size
    /** Cues whose every piece is translated (the ring: one line is one share of the file). */
    val done get() = cues.indices.count { ready(it) }
    val complete get() = out.all { it != null }

    fun ready(cue: Int) = ofCue[cue].all { out[it] != null }

    /** Pieces by text: a line repeated (signs redrawn frame by frame, thousands of copies) is translated once. */
    private val same: Map<String, List<Int>> = pieces.indices.groupBy { pieces[it].text }

    fun put(piece: Int, text: String) { same[pieces[piece].text]?.forEach { if (out[it] == null) out[it] = text }; out[piece] = text }

    /**
     * The next pieces to translate for a viewer at [posMs]. Right after a seek (nothing ready close
     * ahead) a few, in time order, so the first line shows soon; while the next [LEAD_MS] are not all
     * ready, [BATCH] in time order; with the lead covered, the [BATCH] most alike in length among the
     * next [WINDOW] (less padding, as the whole-file run sorts by length). Nothing ahead: the start.
     */
    fun next(posMs: Long): List<Int> {
        val from = posMs - BACK_MS
        val ahead = order.filter { out[it] == null && endMs[it] >= from }
        val todo = ahead.ifEmpty { order.filter { out[it] == null } }.distinctBy { pieces[it].text }
        if (todo.isEmpty()) return emptyList()
        val first = todo.first()
        if (ahead.isNotEmpty() && startMs[first] < posMs + COLD_MS) return todo.take(COLD_BATCH)
        if (ahead.isNotEmpty() && startMs[first] < posMs + LEAD_MS) return fill(todo.take(BATCH))
        return fill(todo.take(WINDOW).sortedBy { pieces[it].text.length / rows[it] })
    }

    /** The translator works a sentence a row ([SubText.bySentence]). */
    private val rows = IntArray(pieces.size) { SubText.sentences(pieces[it].text).size.coerceAtLeast(1) }

    /** Of [from], in order, as many as fill [BATCH] rows; at least the first. A few left over would be a run of their own. */
    private fun fill(from: List<Int>): List<Int> {
        var left = BATCH
        return from.filterIndexed { k, i -> (rows[i] <= left || k == 0).also { if (it) left -= rows[i] } }
    }

    /** How long the viewer at [posMs] has until a line that is not ready. */
    fun lead(posMs: Long): Long = order.firstOrNull { out[it] == null && endMs[it] >= posMs }?.let { startMs[it] - posMs } ?: Long.MAX_VALUE

    companion object {
        /** A line that started a moment ago is still on screen: worth translating. */
        const val BACK_MS = 3_000L
        /** Nothing ready this close ahead: the viewer is waiting (a seek, the start). */
        const val COLD_MS = 10_000L
        const val COLD_BATCH = 4
        /** How far ahead the buffer is kept in time order. */
        const val LEAD_MS = 60_000L
        /** The translator's batch ([BATCH] at a time measured 2.8x faster than one). */
        const val BATCH = 16
        const val WINDOW = 64
    }
}
