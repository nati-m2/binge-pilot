package app.bingepilot.core

import org.junit.Assert.assertNotNull

import org.junit.Assert.assertFalse

import java.io.File
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RefSyncTest {
    /** Reference lines: 1–5s with 0.3–6s gaps, over [minutes]. */
    private fun reference(minutes: Int, seed: Int = 11): List<LongRange> {
        val r = Random(seed); var t = 5000L; val out = mutableListOf<LongRange>()
        while (t < minutes * 60_000L) {
            val len = r.nextLong(1000, 5000); out += t..t + len; t += len + r.nextLong(300, 6000)
        }
        return out
    }

    /**
     * Another translation of the same lines: times off by up to 150ms, some lines merged, some dropped.
     * Returns each target line with the reference start it came from.
     */
    private fun translation(ref: List<LongRange>, seed: Int = 5): List<Pair<LongRange, Long>> {
        val r = Random(seed); val out = mutableListOf<Pair<LongRange, Long>>()
        var i = 0
        while (i < ref.size) {
            val c = ref[i]
            when {
                r.nextDouble() < 0.05 -> i++ // dropped
                r.nextDouble() < 0.1 && i + 1 < ref.size && ref[i + 1].first - c.last < 1500 -> {
                    out += (c.first + r.nextLong(-150, 150))..(ref[i + 1].last + r.nextLong(-150, 150)) to c.first; i += 2
                }
                else -> { out += (c.first + r.nextLong(-150, 150))..(c.last + r.nextLong(-150, 150)) to c.first; i++ }
            }
        }
        return out
    }

    /** Share of target lines whose corrected start is within [tol] of the true one. */
    private fun within(target: List<LongRange>, truth: List<Long>, res: RefSync.Result, tol: Long = 300): Double =
        target.indices.count { abs(target[it].first + res.offsets[it] - truth[it]) <= tol }.toDouble() / target.size

    @Test fun cueTimesFromSrtAndAss() {
        val srt = "1\n00:00:04,856 --> 00:00:08,295\nhi\n\n2\n01:02:03,5 --> 01:02:04,000\nyo\n"
        assertEquals(listOf(4856L..8295L, 3_723_500L..3_724_000L), RefSync.cueTimes(srt))
        val ass = "[Events]\nDialogue: 0,0:00:04.85,0:00:08.29,Default,,0,0,0,,hi\n"
        assertEquals(listOf(4850L..8290L), RefSync.cueTimes(ass))
        val vtt = "WEBVTT\n\n00:04.856 --> 00:08.295\nhi\n"
        assertEquals(listOf(4856L..8295L), RefSync.cueTimes(vtt))
    }

    @Test fun shiftMovesEachLineByItsOffset() {
        val srt = "1\n00:00:04,856 --> 00:00:08,295\nA\n\n2\n01:02:03,500 --> 01:02:04,000\nB\n"
        val out = RefSync.shift(srt, RefSync.cueTimes(srt), longArrayOf(-4_000, 1_250))
        assertEquals(listOf(856L..4295L, 3_724_750L..3_725_250L), RefSync.cueTimes(out))
        assertTrue("\nA\n" in out && "\nB\n" in out)
        val ass = "[Events]\nDialogue: 0,0:00:04.85,0:00:08.29,Default,,0,0,0,,Hi\n"
        assertEquals(listOf(14850L..18290L), RefSync.cueTimes(RefSync.shift(ass, RefSync.cueTimes(ass), longArrayOf(10_000))))
        val vtt = "WEBVTT\n\n00:04.856 --> 00:08.295\nA\n"
        assertEquals(listOf(0L..3295L), RefSync.cueTimes(RefSync.shift(vtt, RefSync.cueTimes(vtt), longArrayOf(-5_000))))
    }

    @Test fun inSyncNeedsNearlyEveryLine() {
        assertTrue(RefSync.inSync(LongArray(100) { if (it < 95) 100L else 5000L }))
        assertTrue(!RefSync.inSync(LongArray(100) { if (it < 80) 0L else 2000L }))
    }

    @Test fun constantShift() {
        val ref = reference(45)
        val tr = translation(ref)
        for (shift in listOf(3700L, -12_500L, 450L)) {
            val target = tr.map { (c, _) -> (c.first - shift)..(c.last - shift) }
            val res = RefSync.align(target, ref)!!
            val ok = within(target, tr.map { it.second }, res)
            assertTrue("shift $shift: $ok in time", ok > 0.95)
            assertEquals(1.0, res.ratio, 1e-9)
        }
    }

    @Test fun frameRate() {
        val ref = reference(45)
        val tr = translation(ref)
        // Made for 25fps (PAL speed-up), played at 23.976: target times are ref / (25/23.976), plus 2s
        val k = 25 / 23.976
        val target = tr.map { (c, _) -> ((c.first / k).roundToLong() + 2000)..((c.last / k).roundToLong() + 2000) }
        val res = RefSync.align(target, ref)!!
        assertEquals(k, res.ratio, 1e-6)
        val ok = within(target, tr.map { it.second }, res)
        assertTrue("$ok in time", ok > 0.95)
    }

    @Test fun cutInTheMiddle() {
        val ref = reference(50)
        val tr = translation(ref)
        // A different edit: first half 2s late, after minute 25 the target is 24s early
        val target = tr.map { (c, _) -> val d = if (c.first < 25 * 60_000) -2000L else 24_000L; (c.first - d)..(c.last - d) }
        val res = RefSync.align(target, ref)!!
        val ok = within(target, tr.map { it.second }, res)
        assertTrue("$ok in time", ok > 0.93)
    }

    @Test fun startOnlyReferenceIsRefused() {
        val ref = reference(45)
        val pgs = ref.flatMap { listOf(it.first..it.first, it.last..it.last) }
        assertNull(RefSync.align(translation(ref).map { it.first }, pgs))
    }

    /** Any two episodes overlap somewhere: with a low bar a quarter of unrelated pairs passed, and another show's was shown. */
    @Test fun unrelatedEpisodesAreRefused() {
        fun episode(seed: Long) = java.util.Random(seed).let { r ->
            var t = 3000L
            List(380) { val len = 700L + r.nextInt(2200); (t..t + len).also { t += len + if (r.nextInt(5) == 0) 1500 + r.nextInt(6000) else r.nextInt(500) } }
        }
        val eps = (1L..14L).map { episode(it) }
        for (a in eps) for (b in eps) if (a !== b) assertNull(RefSync.align(a, b))
        // The same episode by another translator: ends and starts moved, some lines left out, all 4 s late
        val r = java.util.Random(3)
        for (a in eps) {
            val h = a.filter { r.nextInt(10) > 0 }.map { l -> (l.first + 4000 + r.nextInt(500) - 250).let { it..maxOf(it + 400, l.last + 4000 + r.nextInt(800) - 400) } }
            org.junit.Assert.assertNotNull(RefSync.align(h, a))
        }
    }

    @Test fun unrelatedSubtitleIsRefused() {
        val a = reference(45, seed = 1); val b = reference(45, seed = 2)
        assertNull(RefSync.align(a, b))
        for (seed in 3..12) assertNull("seed $seed", RefSync.align(reference(45, seed), reference(50, seed + 100)))
    }

    /** Real pairs (Hebrew download vs the file's own English), when present: prints what it finds. */
    @Test fun realPairs() {
        val dir = System.getenv("SUBS_DIR")?.let(::File) ?: return
        dir.listFiles { f -> f.name.endsWith("-heb.srt") }?.forEach { heb ->
            val key = heb.name.substringBefore("-")
            val target = RefSync.cueTimes(heb.readText())
            dir.listFiles { f -> f.name.startsWith("$key-ref") }?.forEach { refFile ->
                val ref = refFile.readLines().filter { it.isNotBlank() }.map { l -> l.split(",").let { it[0].toLong()..it[1].toLong() } }
                val t0 = System.currentTimeMillis()
                val res = RefSync.align(target, ref)
                val ms = System.currentTimeMillis() - t0
                if (res == null) println("$key ${refFile.name}: no match ($ms ms)") else {
                    val secs = mutableListOf<String>(); var last = Long.MIN_VALUE
                    target.forEachIndexed { i, c -> if (abs(res.offsets[i] - last) > 1000) { secs += "${c.first / 1000}s:${res.offsets[i] / 100 / 10.0}"; last = res.offsets[i] } }
                    println("  sections ${secs.joinToString(" ")}")
                    val o = res.offsets.sorted()
                    println("$key ${refFile.name}: ratio ${"%.4f".format(res.ratio)} score ${"%.2f".format(res.score)} z ${"%.1f".format(res.z)} " +
                        "offsets p10 ${o[o.size / 10]} median ${o[o.size / 2]} p90 ${o[o.size * 9 / 10]} ($ms ms)")
                }
            }
        }
    }
}

class RefSyncComposeTest {
    @Test fun composeAddsTheNearestViaLineCorrection() {
        val via = (0 until 10).map { (it * 10_000L)..(it * 10_000L + 2000) }
        val viaOffs = LongArray(10) { if (it < 5) -4000 else 28_000 }
        val target = listOf(1000L..3000L, 61_000L..63_000L)
        val toVia = longArrayOf(-900, -1200)
        val out = RefSync.compose(target, toVia, via, viaOffs)
        assertEquals(-4900L, out[0])
        assertEquals(26_800L, out[1])
        assertEquals(400L, RefSync.starts(listOf(5L..9000L))[0].let { it.last - it.first })
    }
}

class RefSyncGluedTest {
    /** Speech-like lines: random lengths and gaps. */
    private fun lines(n: Int, seed: Long): List<LongRange> {
        val r = java.util.Random(seed); var t = 2_000L
        return List(n) { val len = 800L + r.nextInt(3200); val a = t; t += len + 150 + r.nextInt(2500); a..a + len }
    }

    @Test fun gluedReferenceStillAligns() {
        val ref = lines(600, 7)
        // The reference shown "until the next line": every gap closed
        val glued: List<LongRange> = ref.zipWithNext { a, b -> a.first..b.first } + listOf(ref.last())
        assertTrue(RefSync.glued(glued))
        val target = ref.map { (it.first - 3_000)..(it.last - 3_000) }
        val res = RefSync.align(target, glued)
        assertNotNull(res)
        val mid = res!!.offsets[target.size / 2]
        assertTrue("offset $mid", kotlin.math.abs(mid - 3_000) <= 100)
    }

    @Test fun normalLinesAreNotGlued() {
        assertFalse(RefSync.glued(lines(600, 3)))
    }
}
