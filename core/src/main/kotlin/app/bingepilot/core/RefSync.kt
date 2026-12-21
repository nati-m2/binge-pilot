package app.bingepilot.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.roundToLong

/**
 * Subtitle sync against a reference subtitle that is in time with the video (one inside the file),
 * the alass idea: only line times are compared, never text or language.
 * 1. The whole file at 50ms: for each common frame-rate ratio, FFT cross-correlation of "a line is
 *    showing" in both subtitles gives the ratio and the overall shift.
 * 2. Per line, on a 100ms grid around that shift: the shift that overlaps the reference most, where
 *    staying costs nothing, moving 100ms costs a little (drift) and anything else costs [JUMP] (a cut,
 *    a different edit). Then each run between cuts is tuned at 10ms.
 * Text references only: PGS/VobSub give start events only (two per line with PGS), and Hebrew line
 * starts met them no better at the right shift than at a wrong one.
 */
object RefSync {
    class Result(
        /** Shift (ms) for each target line, same order as given. */
        val offsets: LongArray,
        /** Frame-rate ratio applied (1.0: none). */
        val ratio: Double,
        /** Mean share of each line that lands on the reference (0..1). */
        val score: Double,
        /** How far the overall match stands above the other shifts (standard deviations). */
        val z: Double,
    )

    private val RATIOS = doubleArrayOf(1.0, 25 / 23.976, 23.976 / 25, 24 / 23.976, 23.976 / 24, 25.0 / 24, 24.0 / 25)
    private const val GRID = 50L
    private const val MAX_SHIFT = 120_000L
    private const val STEP = 100L
    private const val SPAN = 60_000L
    private const val DRIFT = 0.05
    /** A cut must be worth about 15 lines (3 let the intro and sparse stretches jump back and forth). */
    private const val JUMP = 15.0
    /**
     * Below this, the reference does not tell: the path per line finds some overlap for any subtitle (unrelated
     * episodes: up to 0.43, a quarter of them over 0.35; other cuts of the same episode: 0.51 and up).
     */
    const val MIN_SCORE = 0.47
    /** The overall match must stand this far above chance (unrelated pairs reach 5.0, so [MIN_SCORE] is needed too). */
    const val MIN_Z = 4.0

    private val TEXT = setOf("srt", "subrip", "ass", "ssa", "mov_text", "webvtt", "vtt", "text")

    /**
     * Text subtitles inside [version] to sync against, best first: the audio's language, then English,
     * then the rest; forced (partial) never, SDH last.
     * Empty: no reference, so no auto sync for this file (Matroska only: [MkvCues]).
     */
    fun references(version: MediaVersion, audioLanguage: String? = null): List<Track> {
        if (version.container?.lowercase() != "mkv") return emptyList()
        return version.subtitles.filter { !it.external && !it.forced && it.streamIndex != null && it.codec?.lowercase() in TEXT }
            .sortedWith(compareBy<Track>(
                { val sdh = (it.title.orEmpty() + " " + it.label.orEmpty()).contains(Regex("SDH|[Hh]earing")); if (sdh) 1 else 0 },
                { when (it.languageCode) { null -> 3; audioLanguage -> 0; "eng", "en" -> 1; else -> 2 } },
            ))
    }

    /**
     * Shifts for [target] (sorted line times, ms) to match [reference], or null when they do not agree
     * well enough.
     */
    fun align(target: List<LongRange>, reference: List<LongRange>): Result? =
        // Most lines run on to the next one (each stays until the next: Amazon WEB-DLs, a TV episode, 747 of
        // 970): the gaps between sentences are gone, so the whole-file match has no sharp peak. Their starts
        // still tell (z 8.3 there, against 4.0 needed).
        // Lines cut very differently (each Hebrew line spanning 2-3 English ones, The Ark S3E1): whole lines
        // give a flat match (z 3.7, shift 0), starts a clear one (z 19, -0.2s). Starts when lines do not tell.
        // Lines with no length (image subtitles) say nothing here; they go through RefPick's referee
        if (reference.count { it.last <= it.first } > reference.size / 2) null
        else if (glued(reference) || glued(target)) alignRanges(starts(target), starts(reference))
        else alignRanges(target, reference) ?: alignRanges(starts(target), starts(reference))

    /** Most lines end where the next one starts. */
    fun glued(cues: List<LongRange>) = cues.size > 20 && cues.zipWithNext().count { (a, b) -> a.last >= b.first } > cues.size / 2

    private fun alignRanges(target: List<LongRange>, reference: List<LongRange>): Result? {
        if (target.size < 20 || reference.size < 20) return null
        // Lines with no length (image subtitles) say nothing here
        if (reference.count { it.last <= it.first } > reference.size / 2) return null
        val ref = reference; val tgt = target
        val cover = Coverage(ref)

        // 1. Ratio and overall shift
        var best: Triple<Double, Long, Double>? = null
        var bestZ = 0.0
        val end = maxOf(ref.maxOf { it.last }, (tgt.maxOf { it.last } * RATIOS.max()).toLong()) + MAX_SHIFT
        val n = (end / GRID).toInt() + 1
        val size = 1 shl ceil(ln(2.0 * n) / ln(2.0)).toInt()
        val rRe = DoubleArray(size); val rIm = DoubleArray(size)
        fill(rRe, ref, 1.0)
        Fft.transform(rRe, rIm, false)
        val sRe = DoubleArray(size); val sIm = DoubleArray(size)
        val lagMax = (MAX_SHIFT / GRID).toInt()
        for (ratio in RATIOS) {
            sRe.fill(0.0); sIm.fill(0.0)
            fill(sRe, tgt, ratio)
            Fft.transform(sRe, sIm, false)
            // corr[lag] = sum r[k] s[k - lag]: R * conj(S)
            for (i in 0 until size) {
                val re = rRe[i] * sRe[i] + rIm[i] * sIm[i]
                val im = rIm[i] * sRe[i] - rRe[i] * sIm[i]
                sRe[i] = re; sIm[i] = im
            }
            Fft.transform(sRe, sIm, true)
            var sum = 0.0; var sq = 0.0; var top = Double.NEGATIVE_INFINITY; var topLag = 0
            for (lag in -lagMax..lagMax) {
                val v = sRe[if (lag >= 0) lag else size + lag]
                sum += v; sq += v * v
                if (v > top) { top = v; topLag = lag }
            }
            val count = 2 * lagMax + 1
            val mean = sum / count
            val sd = kotlin.math.sqrt((sq / count - mean * mean).coerceAtLeast(1e-9))
            val z = (top - mean) / sd
            if (best == null || top > best.third) { best = Triple(ratio, topLag * GRID, top); bestZ = z }
        }
        val (ratio, shift) = best ?: return null
        if (bestZ < MIN_Z) return null

        // 2. Per line, a path over shifts around the overall one
        val states = (2 * SPAN / STEP).toInt() + 1
        val m = tgt.size
        val starts = LongArray(m) { (tgt[it].first * ratio).roundToLong() + shift - SPAN }
        val lens = LongArray(m) { ((tgt[it].last - tgt[it].first) * ratio).roundToLong().coerceAtLeast(1) }
        fun score(i: Int, s: Int): Double {
            val a = starts[i] + s * STEP
            return cover.between(a, a + lens[i]).toDouble() / lens[i]
        }
        var prev = DoubleArray(states) { score(0, it) }
        var cur = DoubleArray(states)
        val back = ByteArray(m * states) // 0 stay, 1 from s-1, 2 from s+1, 3 jump from the previous row's best
        val rowBest = IntArray(m)
        rowBest[0] = prev.indices.maxBy { prev[it] }
        for (i in 1 until m) {
            val jumpFrom = prev[rowBest[i - 1]] - JUMP
            var top = 0
            for (s in 0 until states) {
                var v = prev[s]; var how = 0
                if (s > 0 && prev[s - 1] - DRIFT > v) { v = prev[s - 1] - DRIFT; how = 1 }
                if (s + 1 < states && prev[s + 1] - DRIFT > v) { v = prev[s + 1] - DRIFT; how = 2 }
                if (jumpFrom > v) { v = jumpFrom; how = 3 }
                cur[s] = v + score(i, s)
                back[i * states + s] = how.toByte()
                if (cur[s] > cur[top]) top = s
            }
            rowBest[i] = top
            val t = prev; prev = cur; cur = t
        }
        val path = IntArray(m)
        path[m - 1] = rowBest[m - 1]
        for (i in m - 1 downTo 1) {
            val s = path[i]
            path[i - 1] = when (back[i * states + s].toInt()) { 1 -> s - 1; 2 -> s + 1; 3 -> rowBest[i - 1]; else -> s }
        }

        // 3. Each run between jumps tuned at 10ms
        val fine = LongArray(m) { path[it] * STEP }
        var runStart = 0
        for (i in 1..m) {
            if (i < m && abs(path[i] - path[i - 1]) <= 1) continue
            var bestD = 0L; var bestV = -1L
            for (d in -STEP..STEP step 10) {
                var v = 0L
                for (k in runStart until i) { val a = starts[k] + fine[k] + d; v += cover.between(a, a + lens[k]) }
                if (v > bestV) { bestV = v; bestD = d }
            }
            for (k in runStart until i) fine[k] += bestD
            runStart = i
        }
        var total = 0.0
        for (k in 0 until m) { val a = starts[k] + fine[k]; total += cover.between(a, a + lens[k]).toDouble() / lens[k] }
        val score = total / m
        if (score < MIN_SCORE) return null

        // Shift of each line's start
        val offsets = LongArray(m) { starts[it] + fine[it] - tgt[it].first }
        return Result(offsets, ratio, score, bestZ)
    }

    private fun fill(a: DoubleArray, cues: List<LongRange>, ratio: Double) {
        for (c in cues) {
            val from = ((c.first * ratio) / GRID).toInt().coerceAtLeast(0)
            val to = ((c.last * ratio) / GRID).toInt().coerceAtMost(a.size - 1)
            for (k in from..to) a[k] = 1.0
        }
    }

    /** How much of a time span the reference lines cover (merged, prefix sums, binary search). */
    private class Coverage(cues: List<LongRange>) {
        private val from: LongArray
        private val to: LongArray
        private val before: LongArray // covered time before interval k

        init {
            val merged = ArrayList<LongArray>()
            for (c in cues.sortedBy { it.first }) {
                val last = merged.lastOrNull()
                if (last != null && c.first <= last[1]) last[1] = maxOf(last[1], c.last)
                else merged += longArrayOf(c.first, c.last)
            }
            from = LongArray(merged.size) { merged[it][0] }
            to = LongArray(merged.size) { merged[it][1] }
            before = LongArray(merged.size)
            for (k in 1 until merged.size) before[k] = before[k - 1] + (to[k - 1] - from[k - 1])
        }

        /** Covered time in [0, x). */
        private fun upTo(x: Long): Long {
            var lo = 0; var hi = from.size // first interval starting at or after x
            while (lo < hi) { val mid = (lo + hi) ushr 1; if (from[mid] < x) lo = mid + 1 else hi = mid }
            if (lo == 0) return 0
            val k = lo - 1
            return before[k] + (minOf(x, to[k]) - from[k])
        }

        fun between(a: Long, b: Long) = upTo(b) - upTo(a)
    }

    /**
     * Line starts only, as short lines: an image subtitle in the file (PGS/VobSub: start events, no lengths)
     * against a text one in the same language, whose lines start at the same moments. Tested on 17421
     * (English text vs English PGS): z 7.7-22, the file's four sections found.
     */
    fun starts(times: List<LongRange>, lenMs: Long = 400): List<LongRange> = times.map { it.first..it.first + lenMs }

    /**
     * Offsets of [target] lines when it was aligned to [via] ([targetToVia]) and [via] to the file
     * ([viaOffsets]): each target line also takes the correction of the [via] line nearest to it.
     */
    fun compose(target: List<LongRange>, targetToVia: LongArray, via: List<LongRange>, viaOffsets: LongArray): LongArray {
        val starts = via.map { it.first }
        return LongArray(target.size) { i ->
            val t = target[i].first + targetToVia[i]
            var j = java.util.Collections.binarySearch(starts, t).let { if (it < 0) -it - 2 else it }.coerceIn(0, via.size - 1)
            if (j + 1 < via.size && kotlin.math.abs(starts[j + 1] - t) < kotlin.math.abs(starts[j] - t)) j++
            targetToVia[i] + viaOffsets[j]
        }
    }

    /** A subtitle already in time: nearly every line within [tolMs] (the per-line pass leaves a few strays). */
    fun inSync(offsets: LongArray, tolMs: Long = 300): Boolean =
        offsets.isNotEmpty() && offsets.count { kotlin.math.abs(it) <= tolMs } >= offsets.size * 0.9

    /** Line times (ms) from SRT, WebVTT or ASS/SSA text; other formats give none. */
    fun cueTimes(text: String): List<LongRange> {
        val out = mutableListOf<LongRange>()
        // Hours are optional in WebVTT ("00:04.856")
        val arrow = Regex("""(?:(\d+):)?(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(?:(\d+):)?(\d{2}):(\d{2})[,.](\d{1,3})""")
        arrow.findAll(text).forEach { m ->
            val g = m.groupValues
            out += ms(g[1], g[2], g[3], g[4])..ms(g[5], g[6], g[7], g[8])
        }
        if (out.isEmpty()) {
            // ASS: "Dialogue: 0,0:00:04.85,0:00:08.29,..." (centiseconds)
            val ass = Regex("""^Dialogue:\s*[^,]*,(\d+):(\d{2}):(\d{2})\.(\d{1,3}),(\d+):(\d{2}):(\d{2})\.(\d{1,3}),""", RegexOption.MULTILINE)
            ass.findAll(text).forEach { m ->
                val g = m.groupValues
                out += ms(g[1], g[2], g[3], g[4])..ms(g[5], g[6], g[7], g[8])
            }
        }
        return out.filter { it.last > it.first }.sortedBy { it.first }
    }

    /**
     * [text] with each line moved by its offset: [offsets] belong to [cues] ([cueTimes] of the same text);
     * a line between two cues takes the nearest one's. Same format back (SRT/WebVTT or ASS).
     */
    fun shift(text: String, cues: List<LongRange>, offsets: LongArray): String {
        if (cues.isEmpty()) return text
        val starts = LongArray(cues.size) { cues[it].first }
        fun off(t: Long): Long {
            val i = starts.binarySearch(t).let { if (it >= 0) it else -it - 1 }
            val k = when { i <= 0 -> 0; i >= starts.size -> starts.size - 1
                t - starts[i - 1] <= starts[i] - t -> i - 1; else -> i }
            return offsets[k]
        }
        fun two(v: Long) = v.toString().padStart(2, '0')
        val arrow = Regex("""(?:(\d+):)?(\d{2}):(\d{2})([,.])(\d{1,3})(\s*-->\s*)(?:(\d+):)?(\d{2}):(\d{2})[,.](\d{1,3})""")
        if (arrow.containsMatchIn(text)) return arrow.replace(text) { m ->
            val g = m.groupValues
            val a = ms(g[1], g[2], g[3], g[5]); val b = ms(g[7], g[8], g[9], g[10]); val o = off(a)
            fun fmt(t: Long): String { val v = maxOf(0L, t + o)
                return "${two(v / 3_600_000)}:${two(v / 60_000 % 60)}:${two(v / 1000 % 60)}${g[4]}${(v % 1000).toString().padStart(3, '0')}" }
            fmt(a) + g[6] + fmt(b)
        }
        val ass = Regex("""^(Dialogue:\s*[^,]*,)(\d+):(\d{2}):(\d{2})\.(\d{1,3}),(\d+):(\d{2}):(\d{2})\.(\d{1,3}),""", RegexOption.MULTILINE)
        return ass.replace(text) { m ->
            val g = m.groupValues
            val a = ms(g[2], g[3], g[4], g[5]); val b = ms(g[6], g[7], g[8], g[9]); val o = off(a)
            fun fmt(t: Long): String { val v = maxOf(0L, t + o)
                return "${v / 3_600_000}:${two(v / 60_000 % 60)}:${two(v / 1000 % 60)}.${two(v % 1000 / 10)}" }
            "${g[1]}${fmt(a)},${fmt(b)},"
        }
    }

    private fun ms(h: String, m: String, s: String, frac: String): Long {
        val f = frac.padEnd(3, '0').take(3).toLong()
        return (((h.toLongOrNull() ?: 0) * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + f
    }
}
