package app.bingepilot.core

/**
 * The audio referee (SPEC 1): which English subtitle fits the film's speech, from a few minutes of its sound. It only chooses: it never
 * moves a subtitle (the user decided, 2026-12-13: syncing by speech did not hold on noisy files). The best
 * shift is measured for the log only.
 * Speech is a loud frame in the speech band ([SpeechMeter]): above the 55th percentile of the frames heard.
 * A subtitle's fit is the share of speech inside its lines minus the share outside. Measured on Slime S1E1
 * (three 1-minute windows): the right one 0.10 at 0 s, the one 3.5 s early −0.17 (0.14 once shifted).
 */
object AudioJudge {
    /** Fit at no shift, the best fit and its shift (ms to add to the subtitle's times), and frames used. */
    class Fit(val at0: Double, val best: Double, val shiftMs: Long, val frames: Int)

    const val MIN_FRAMES = 1200    // 2 minutes heard, outside intro and credits
    const val MAX_SHIFT_MS = 6000L
    const val STEP_MS = 100L
    const val MARGIN = 0.05        // a clear difference
    /** The winner's own fit at 0 at least (Slime S1E1 on 3 windows: the right one 0.32–0.37, the early one −0.06). */
    const val MIN_FIT = 0.1
    const val SAME = 0.03          // as good as

    /** [levels] from [SpeechMeter.levels]; [skip] film times with music, not speech (Plex intro and credits). */
    fun fit(levels: FloatArray, cues: List<LongRange>, skip: List<LongRange> = emptyList(), minFrames: Int = MIN_FRAMES): Fit? {
        val fm = SpeechMeter.FRAME_MS
        val known = BooleanArray(levels.size) { i -> !levels[i].isNaN() && skip.none { (i.toLong() * fm) in it } }
        val heard = levels.filterIndexed { i, _ -> known[i] }.sorted()
        if (heard.size < minFrames) return null
        val thr = heard[(heard.size * 0.55).toInt()]
        val speech = BooleanArray(levels.size) { known[it] && levels[it] > thr }
        val totalSpeech = speech.count { it }
        fun score(shift: Long): Double {
            val inLine = BooleanArray(levels.size)
            for (c in cues) {
                val a = ((c.first + shift) / fm).toInt().coerceAtLeast(0)
                val b = ((c.last + shift) / fm).toInt().coerceAtMost(levels.size)
                for (k in a until b) inLine[k] = true
            }
            var inN = 0; var inS = 0
            for (k in levels.indices) if (known[k] && inLine[k]) { inN++; if (speech[k]) inS++ }
            val outN = heard.size - inN
            if (inN < 200 || outN < 200) return -1.0
            return inS.toDouble() / inN - (totalSpeech - inS).toDouble() / outN
        }
        val at0 = score(0)
        var best = at0; var bestShift = 0L
        var s = -MAX_SHIFT_MS
        while (s <= MAX_SHIFT_MS) {
            val v = score(s)
            if (v > best + 1e-9) { best = v; bestShift = s }
            s += STEP_MS
        }
        if (at0 < -0.99) return null
        return Fit(at0, best, bestShift, heard.size)
    }

    /** The one that fits clearly better than every other, each at its own times; null: no clear answer. */
    fun pick(fits: Map<String, Fit>): String? {
        val by = fits.entries.sortedByDescending { it.value.at0 }
        if (by.size < 2) return null
        val top = by[0].value
        // Also fits on its own: speech clearly inside its lines, and not better at another shift. Otherwise all
        // may be another episode's (a server with other names lets those through, SubMatch.others)
        if (top.at0 < MIN_FIT || top.best - top.at0 >= MARGIN) return null
        return by[0].key.takeIf { top.at0 - by[1].value.at0 >= MARGIN }
    }
}
