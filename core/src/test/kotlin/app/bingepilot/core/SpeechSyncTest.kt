package app.bingepilot.core

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechSyncTest {
    /** Random talk: lines of 1–4s with 0.3–3s gaps, over [minutes]. */
    private fun talk(minutes: Int, seed: Int = 7): List<LongRange> {
        val r = Random(seed); var t = 2000L; val out = mutableListOf<LongRange>()
        while (t < minutes * 60_000L) {
            val len = r.nextLong(1000, 4000); out += t..t + len; t += len + r.nextLong(300, 3000)
        }
        return out
    }

    private fun frames(cues: List<LongRange>, n: Int, noise: Double = 0.15, seed: Int = 3): FloatArray {
        val r = Random(seed); val v = FloatArray(n)
        cues.forEach { c -> for (i in (c.first / 10).toInt() until minOf(n, (c.last / 10).toInt())) v[i] = 1f }
        for (i in 0 until n) if (r.nextDouble() < noise) v[i] = 1f - v[i] // detector mistakes
        return v
    }

    @Test fun findsShiftBothWays() {
        val speech = talk(10)
        val audio = frames(speech, 60_000).map { it * 2 - 1 }.toFloatArray()
        for (shift in longArrayOf(3700, -12_500, 0)) {
            // Subtitle lines [shift] ms off: the answer moves them back
            val subs = speech.map { (it.first + shift)..(it.last + shift) }
            val offs = SpeechSync.Sections(subs).update(audio)!!
            val right = offs.count { abs(it + shift) <= 40 }
            assertTrue("shift $shift: $right of ${offs.size} lines", right >= offs.size * 0.95)
            assertEquals(shift == 0L, SpeechSync.inSync(offs))
        }
    }

    @Test fun sectionsFollowAnEditedCut() {
        // 30 minutes; the subtitle is 4s late up to minute 12, then 20s early (a scene missing in its edit)
        val speech = talk(30, seed = 11)
        val audio = frames(speech, 180_000).map { it * 2 - 1 }.toFloatArray()
        val subs = speech.map { c -> val d = if (c.first < 12 * 60_000) 4000 else -20_000; (c.first + d)..(c.last + d) }
        val offs = SpeechSync.Sections(subs).update(audio)!!
        val right = subs.indices.count { i -> val want = if (speech[i].first < 12 * 60_000) -4000L else 20_000L; abs(offs[i] - want) <= 100 }
        assertTrue("$right of ${subs.size} lines right", right >= subs.size * 0.95)
    }

    @Test fun sectionsFollowDrift() {
        // 30 minutes: right for 10 minutes, then drifting 0.3s a minute (6s by the end)
        val speech = talk(30, seed = 7)
        val audio = frames(speech, 180_000).map { it * 2 - 1 }.toFloatArray()
        fun lag(t: Long) = if (t < 10 * 60_000) 0L else (t - 10 * 60_000) * 300 / 60_000
        val subs = speech.map { c -> val d = -lag(c.first); (c.first + d)..(c.last + d) }
        val offs = SpeechSync.Sections(subs).update(audio)!!
        val right = subs.indices.count { i -> abs(offs[i] - lag(speech[i].first)) <= 200 }
        assertTrue("$right of ${subs.size} lines within 0.2s", right >= subs.size * 0.9)
    }

    @Test fun sectionsWaitForHeardAudio() {
        val speech = talk(10)
        val map = FloatArray(60_000) // nothing heard
        assertEquals(null, SpeechSync.Sections(speech).update(map))
    }

    @Test fun cueTimesFromSrtAndAss() {
        val srt = "1\n00:00:04,856 --> 00:00:08,295\nhi\n\n2\n01:02:03,5 --> 01:02:04,000\nyo\n"
        assertEquals(listOf(4856L..8295L, 3_723_500L..3_724_000L), SpeechSync.cueTimes(srt))
        val ass = "[Events]\nDialogue: 0,0:00:04.85,0:00:08.29,Default,,0,0,0,,hi\n"
        assertEquals(listOf(4850L..8290L), SpeechSync.cueTimes(ass))
        val vtt = "WEBVTT\n\n00:04.856 --> 00:08.295\nhi\n"
        assertEquals(listOf(4856L..8295L), SpeechSync.cueTimes(vtt))
    }

    @Test fun detectorMarksLoudVoiceBand() {
        // 1s of 1kHz tone, 1s of silence, repeated: about half the frames are speech, in the right places
        val rate = 48_000; val d = SpeechSync.Detector(rate)
        val pcm = ShortArray(rate * 4) { i ->
            if ((i / rate) % 2 == 0) (8000 * kotlin.math.sin(2 * Math.PI * 1000 * i / rate)).toInt().toShort() else 0
        }
        d.feed(pcm)
        val s = d.speech()
        assertEquals(400, s.size)
        assertEquals(1f, s[50], 0f); assertEquals(0f, s[150], 0f); assertEquals(1f, s[250], 0f)
    }

    /** Real audio from the prototype (12 min, 16kHz s16) when it is on this machine; skipped elsewhere. */
    @Test fun realEpisode() {
        val pcm = System.getenv("SYNC_PCM")?.let(::File)?.takeIf { it.exists() } ?: return
        val srt = File(System.getenv("SYNC_SRT") ?: return).readText()
        val bytes = pcm.readBytes()
        val shorts = ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
        val d = SpeechSync.Detector(16_000); d.feed(shorts)
        val map = d.speech().map { it * 2 - 1 }.toFloatArray()
        val cues = SpeechSync.cueTimes(srt)
        val t0 = System.nanoTime()
        val offs = SpeechSync.Sections(cues).update(map)!!
        println("real episode sections (${(System.nanoTime() - t0) / 1_000_000}ms): " +
            cues.indices.filter { it == 0 || abs(offs[it] - offs[it - 1]) > 300 }.joinToString { "${cues[it].first / 1000}s:${offs[it]}" })
        // Per-line truth (ms, blank where unknown), from a well-timed subtitle of the same video
        val truth = System.getenv("SYNC_TRUTH")?.let(::File)?.takeIf { it.exists() }?.readLines() ?: return
        val err = cues.indices.mapNotNull { i -> truth.getOrNull(i)?.trim()?.toLongOrNull()?.let { abs(offs[i] - it) } }
        fun pct(ms: Long) = err.count { it <= ms } * 100 / err.size
        println("real episode: ${err.size} lines, within 0.3s ${pct(300)}%, 0.5s ${pct(500)}%, 1s ${pct(1000)}%")
        // As on the device: listening from 2 minutes before the viewer at about 20x, 30s steps.
        // Per step: lines the viewer sees in the next minute that are more than 1s off; last, the full result's.
        val known = truth.map { it.trim().toLongOrNull() }
        for (startMin in listOf(5, 10, 15, 20, 30, 38)) {
            val live = SpeechSync.Sections(cues)
            val heard = FloatArray(map.size)
            val start = (startMin - 2) * 6000
            var at = start
            val line = StringBuilder()
            var steps = 0
            while (at < map.size && steps < 12) {
                val to = minOf(at + 3000, map.size)
                System.arraycopy(map, at, heard, at, to - at); at = to; steps++
                val o = live.update(heard)
                val viewer = startMin * 60_000L + (at - start) * 10L / 20
                val near = cues.indices.filter { cues[it].first in viewer - 30_000..viewer + 30_000 && known.getOrNull(it) != null }
                val bad = if (o == null) "-" else near.count { abs(o[it] - known[it]!!) > 1000 }.toString()
                val fin = near.count { abs(offs[it] - known[it]!!) > 1000 }
                line.append("$bad/$fin/${near.size} ")
            }
            println("live from $startMin min (step: off now/off in the full result/lines): $line")
        }
    }
}
