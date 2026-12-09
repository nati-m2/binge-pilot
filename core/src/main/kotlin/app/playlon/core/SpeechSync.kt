package app.playlon.core

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Automatic subtitle sync against the speech in the audio (the ffsubsync idea, no model):
 * mark every 10ms of audio as speech or not, mark every 10ms covered by a subtitle line,
 * and find the shift (and frame-rate ratio) where the two agree most, by FFT cross-correlation.
 * Tested on a real episode: inserted offsets and 25/23.976 ratios came back exactly.
 */
object SpeechSync {
    const val FRAME_MS = 10

    /** Common frame-rate mismatches; 1.0 first so it wins a tie. */
    val RATIOS = doubleArrayOf(1.0, 25 / 23.976, 23.976 / 25, 24 / 23.976, 23.976 / 24, 25.0 / 24, 24.0 / 25)

    /** A subtitle shown at `start * ratio + offsetMs` matches the speech. [confidence]: peak height in standard deviations. */
    data class Result(val offsetMs: Long, val ratio: Double, val confidence: Double) {
        /** Below this the peak is not clearly above the rest: tell the user rather than apply it silently. */
        val sure get() = confidence >= 4.0
    }

    /**
     * Speech per 10ms frame from mono PCM, fed in any chunk sizes. Keeps one float per frame
     * (12 minutes: 288KB), never the audio itself.
     */
    class Detector(private val sampleRate: Int) {
        private val frameLen = sampleRate * FRAME_MS / 1000
        // Voice band only: 300Hz high-pass then 3kHz low-pass (music lows and hiss count less)
        private val hp = Biquad.highPass(sampleRate, 300.0)
        private val lp = Biquad.lowPass(sampleRate, 3000.0)
        private var acc = 0.0
        private var inFrame = 0
        private var energies = FloatArray(1 shl 14)
        var frames = 0; private set

        fun feed(pcm: ShortArray, count: Int = pcm.size) {
            for (i in 0 until count) {
                val y = lp.step(hp.step(pcm[i] / 32768.0))
                acc += y * y
                if (++inFrame == frameLen) {
                    if (frames == energies.size) energies = energies.copyOf(frames * 2)
                    energies[frames++] = log10(acc + 1e-10).toFloat()
                    acc = 0.0; inFrame = 0
                }
            }
        }

        /** 1 for speech, 0 for none: frames louder (in the voice band) than the quietest 40%. */
        fun speech(): FloatArray {
            val e = energies.copyOf(frames)
            if (e.isEmpty()) return e
            val thr = e.sortedArray()[(e.size * 0.4).toInt().coerceAtMost(e.size - 1)]
            return FloatArray(e.size) { if (e[it] > thr) 1f else 0f }
        }
    }

    /**
     * Best shift for [cues] (start to end, ms) against [speech] frames, within ±[maxOffsetMs].
     * Cues are in the subtitle's own time; the result maps them onto the audio.
     */
    fun align(speech: FloatArray, cues: List<LongRange>, maxOffsetMs: Long = 60_000,
              ratios: DoubleArray = RATIOS): Result? {
        val n = speech.size
        if (n < 6000 || cues.size < 20) return null // under a minute or too few lines to tell
        val size = 1 shl ceil(ln(2.0 * n) / ln(2.0)).toInt()
        val maxLag = (maxOffsetMs / FRAME_MS).toInt().coerceAtMost(n - 1)
        val aRe = DoubleArray(size); val aIm = DoubleArray(size)
        for (i in 0 until n) aRe[i] = 2.0 * speech[i] - 1
        Fft.transform(aRe, aIm, false)
        var best: Result? = null
        for (r in ratios) {
            val sRe = DoubleArray(size); val sIm = DoubleArray(size)
            for (i in 0 until n) sRe[i] = -1.0
            for (c in cues) {
                val from = (c.first * r / FRAME_MS).toInt().coerceAtLeast(0)
                val to = (c.last * r / FRAME_MS).toInt().coerceAtMost(n)
                for (i in from until to) sRe[i] = 1.0
            }
            Fft.transform(sRe, sIm, false)
            // a * conj(s): correlation[k] = sum a[t] s[t - k], so k > 0 moves the subtitles later
            for (i in 0 until size) {
                val re = aRe[i] * sRe[i] + aIm[i] * sIm[i]
                val im = aIm[i] * sRe[i] - aRe[i] * sIm[i]
                sRe[i] = re; sIm[i] = im
            }
            Fft.transform(sRe, sIm, true)
            var sum = 0.0; var sq = 0.0; var bestK = 0; var bestV = Double.NEGATIVE_INFINITY
            for (k in -maxLag..maxLag) {
                val v = sRe[if (k >= 0) k else size + k]
                sum += v; sq += v * v
                if (v > bestV) { bestV = v; bestK = k }
            }
            val count = 2 * maxLag + 1
            val mean = sum / count
            val sd = sqrt((sq / count - mean * mean).coerceAtLeast(1e-12))
            val z = (bestV - mean) / sd
            if (best == null || z > best.confidence + 0.2) // another ratio has to win clearly
                best = Result(bestK.toLong() * FRAME_MS, r, z)
        }
        return best
    }

    /**
     * Per-section sync, for a subtitle made for a slightly different edit (one offset will not fit:
     * tested 2026-12-09 on a Blu-ray with a WEB-DL subtitle, -3.9s then -6s then +24s then +28s).
     * Feed it a growing speech map (+1 speech, -1 none, 0 not heard yet; 10ms frames over the whole item)
     * and it returns an offset per line. 3-minute windows are cached once fully heard.
     */
    class Sections(private val cues: List<LongRange>) {
        data class Window(val centerMs: Long, val offsetMs: Long, val z: Double)
        private val done = sortedMapOf<Int, Window?>()

        private val heard = mutableMapOf<Int, Int>() // frames known when each window was solved
        private var pre = DoubleArray(0)

        /**
         * Offset for each of [cues] (same order), or null while no window is clear yet.
         * [final]: a listening pass ended and its speech labels are settled, so every window is solved again.
         */
        fun update(map: FloatArray, final: Boolean = false): LongArray? {
            if (final) { done.clear(); heard.clear() }
            var lo = 0
            while (lo + WIN <= map.size) {
                var known = 0
                for (i in lo until lo + WIN) if (map[i] != 0f) known++
                // Solve once 80% is heard, and again when the rest arrives (a window across the two passes)
                if (known >= WIN * 0.8 && (heard[lo] ?: -1) < known && (lo !in done || known == WIN)) {
                    done[lo] = window(map, lo); heard[lo] = known
                }
                lo += HOP
            }
            val sections = sections(done.values.filterNotNull())
            return if (sections.isEmpty()) null else assign(map, sections)
        }

        private fun window(map: FloatArray, lo: Int): Window? {
            val size = 1 shl ceil(ln(2.0 * WIN) / ln(2.0)).toInt()
            val aRe = DoubleArray(size); val aIm = DoubleArray(size)
            for (i in 0 until WIN) aRe[i] = map[lo + i].toDouble()
            val sRe = DoubleArray(size); val sIm = DoubleArray(size)
            for (i in 0 until WIN) sRe[i] = -1.0
            val base = lo.toLong() * FRAME_MS
            for (c in cues) {
                val from = ((c.first - base) / FRAME_MS).toInt().coerceAtLeast(0)
                val to = ((c.last - base) / FRAME_MS).toInt().coerceAtMost(WIN)
                for (i in from until to) sRe[i] = 1.0
            }
            Fft.transform(aRe, aIm, false); Fft.transform(sRe, sIm, false)
            for (i in 0 until size) {
                val re = aRe[i] * sRe[i] + aIm[i] * sIm[i]
                val im = aIm[i] * sRe[i] - aRe[i] * sIm[i]
                sRe[i] = re; sIm[i] = im
            }
            Fft.transform(sRe, sIm, true)
            var sum = 0.0; var sq = 0.0; var bestK = 0; var bestV = Double.NEGATIVE_INFINITY
            for (k in -MAX_LAG..MAX_LAG) {
                val v = sRe[if (k >= 0) k else size + k]
                sum += v; sq += v * v
                if (v > bestV) { bestV = v; bestK = k }
            }
            val count = 2 * MAX_LAG + 1
            val mean = sum / count
            val sd = sqrt((sq / count - mean * mean).coerceAtLeast(1e-12))
            return Window((lo + WIN / 2).toLong() * FRAME_MS, bestK.toLong() * FRAME_MS, (bestV - mean) / sd)
        }

        private class Section(var firstMs: Long, var lastMs: Long, var offsetMs: Long, val parts: MutableList<Pair<Long, Double>>) {
            val fromMs get() = firstMs - offsetMs // in subtitle time
            val toMs get() = lastMs - offsetMs
        }

        /** Clear windows, lone outliers dropped, neighbours within 0.5s merged (z-weighted). */
        private fun sections(all: List<Window>): List<Section> {
            val w = all.filter { it.z >= MIN_Z }
            val keep = w.filterIndexed { i, x ->
                val nb = listOfNotNull(w.getOrNull(i - 1), w.getOrNull(i + 1))
                !(x.z < SURE_Z && nb.isNotEmpty() && nb.all { kotlin.math.abs(it.offsetMs - x.offsetMs) > TOL_MS })
            }
            val out = mutableListOf<Section>()
            for (x in keep) {
                val last = out.lastOrNull()
                if (last != null && kotlin.math.abs(x.offsetMs - last.offsetMs) <= TOL_MS) {
                    last.parts += x.offsetMs to x.z; last.lastMs = x.centerMs
                    last.offsetMs = (last.parts.sumOf { it.first * it.second } / last.parts.sumOf { it.second } / 10).toLong() * 10
                } else out += Section(x.centerMs, x.centerMs, x.offsetMs, mutableListOf(x.offsetMs to x.z))
            }
            return out
        }

        /** Each line takes its section's offset; between two sections, the one switch point that fits the speech best. */
        private fun assign(map: FloatArray, secs: List<Section>): LongArray {
            val n = map.size
            if (pre.size != n + 1) pre = DoubleArray(n + 1) // reused: a long film is megabytes
            val pre = pre
            for (i in 0 until n) pre[i + 1] = pre[i] + map[i]
            fun score(c: LongRange, off: Long): Double {
                val a = ((c.first + off) / FRAME_MS).coerceIn(0, n.toLong()).toInt()
                val b = ((c.last + off) / FRAME_MS).coerceIn(0, n.toLong()).toInt()
                return pre[b] - pre[a]
            }
            val out = LongArray(cues.size)
            val gap = IntArray(cues.size) { -1 } // index of the section after the gap
            cues.forEachIndexed { i, c ->
                val k = secs.indexOfFirst { c.first < it.toMs }
                when {
                    k == 0 -> out[i] = secs[0].offsetMs
                    k < 0 -> out[i] = secs.last().offsetMs
                    c.first >= secs[k].fromMs -> out[i] = secs[k].offsetMs
                    else -> gap[i] = k
                }
            }
            var i = 0
            while (i < cues.size) {
                if (gap[i] < 0) { i++; continue }
                var j = i
                while (j < cues.size && gap[j] == gap[i]) j++
                val a = secs[gap[i] - 1].offsetMs; val b = secs[gap[i]].offsetMs
                // Best split s: lines i until i+s take a, the rest b
                var acc = 0.0
                for (x in i until j) acc += score(cues[x], b)
                var best = acc; var bestS = 0
                for (s in 1..(j - i)) {
                    val x = i + s - 1
                    acc += score(cues[x], a) - score(cues[x], b)
                    if (acc > best) { best = acc; bestS = s }
                }
                for (x in i until j) out[x] = if (x - i < bestS) a else b
                i = j
            }
            return out
        }

        companion object {
            const val WIN = 18_000 // 3 minutes
            const val HOP = 9_000
            const val MAX_LAG = 6_000 // ±60s
            const val MIN_Z = 3.0
            const val SURE_Z = 4.5
            const val TOL_MS = 500L
        }
    }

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

    private fun ms(h: String, m: String, s: String, frac: String): Long {
        val f = frac.padEnd(3, '0').take(3).toLong()
        return (((h.toLongOrNull() ?: 0) * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + f
    }
}

/** RBJ cookbook second-order filter. */
private class Biquad(private val b0: Double, private val b1: Double, private val b2: Double,
                     private val a1: Double, private val a2: Double) {
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0

    fun step(x: Double): Double {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x; y2 = y1; y1 = y
        return y
    }

    companion object {
        private fun make(rate: Int, f: Double, high: Boolean): Biquad {
            val w = 2 * PI * f / rate
            val alpha = sin(w) / (2 * 0.7071)
            val c = cos(w)
            val a0 = 1 + alpha
            val b0 = (if (high) (1 + c) else (1 - c)) / 2
            val b1 = if (high) -(1 + c) else (1 - c)
            return Biquad(b0 / a0, b1 / a0, b0 / a0, -2 * c / a0, (1 - alpha) / a0)
        }
        fun highPass(rate: Int, f: Double) = make(rate, f, true)
        fun lowPass(rate: Int, f: Double) = make(rate, f, false)
    }
}

/** In-place radix-2 complex FFT; [re]/[im] size must be a power of two. Inverse is scaled by 1/n. */
private object Fft {
    fun transform(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = 2 * PI / len * (if (inverse) 1 else -1)
            val wRe = cos(ang); val wIm = sin(ang)
            var i = 0
            while (i < n) {
                var cRe = 1.0; var cIm = 0.0
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val tRe = re[b] * cRe - im[b] * cIm
                    val tIm = re[b] * cIm + im[b] * cRe
                    re[b] = re[a] - tRe; im[b] = im[a] - tIm
                    re[a] += tRe; im[a] += tIm
                    val nRe = cRe * wRe - cIm * wIm
                    cIm = cRe * wIm + cIm * wRe; cRe = nRe
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) for (i in 0 until n) { re[i] /= n; im[i] /= n }
    }
}
