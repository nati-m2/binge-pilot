package app.bingepilot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

class AudioJudgeTest {
    private val rate = 16_000

    /** Lines of 1–4 s with gaps of 0.5–3 s, over [minutes]. */
    private fun lines(minutes: Int, seed: Int): List<LongRange> {
        val r = Random(seed); var t = 2_000L
        return buildList { while (t < minutes * 60_000L) { val d = 1_000L + r.nextLong(3_000); add(t..t + d); t += d + 500 + r.nextLong(2_500) } }
    }

    /** Speech-band noise during [cues], quiet hiss elsewhere, fed in 0.5 s buffers. */
    private fun meter(cues: List<LongRange>, minutes: Int): SpeechMeter {
        val m = SpeechMeter(); val r = Random(7)
        val n = rate / 2
        var start = 0L
        while (start < minutes * 60_000L) {
            val b = ByteBuffer.allocate(n * 2).order(ByteOrder.nativeOrder())
            var prev = 0.0
            for (i in 0 until n) {
                val t = start + i * 1000L / rate
                val loud = cues.any { t in it }
                // Low-passed noise sits in the speech band
                prev = 0.7 * prev + 0.3 * (r.nextDouble() * 2 - 1)
                b.putShort(((if (loud) 0.3 else 0.01) * prev * 32767).toInt().toShort())
            }
            b.flip()
            m.feed(b, start * 1000, 1, rate, float = false)
            start += 500
        }
        return m
    }

    @Test fun picksTheTimedOne() {
        val film = lines(5, 1)
        val levels = meter(film, 5).levels()
        val right = AudioJudge.fit(levels, film)!!
        val early = AudioJudge.fit(levels, film.map { it.first - 3_000..it.last - 3_000 })!!
        val other = AudioJudge.fit(levels, lines(5, 2))!!
        assertTrue("right ${right.at0} ${right.shiftMs}", right.at0 > 0.5 && kotlin.math.abs(right.shiftMs) <= 200)
        assertTrue("early ${early.shiftMs}", kotlin.math.abs(early.shiftMs - 3_000L) <= 200)
        assertTrue(early.at0 < right.at0 - 0.3 && other.at0 < right.at0 - 0.3)
        assertEquals("a", AudioJudge.pick(mapOf("a" to right, "b" to early)))
        assertEquals("a", AudioJudge.pick(mapOf("c" to other, "a" to right)))
        // One alone, or two alike: no answer
        assertEquals(null, AudioJudge.pick(mapOf("a" to right)))
        assertEquals(null, AudioJudge.pick(mapOf("a" to right, "a2" to right)))
        // Every one off on its own (another episode): no answer
        assertEquals(null, AudioJudge.pick(mapOf("b" to early, "c" to other)))
    }

    @Test fun notEnoughHeard() {
        val film = lines(1, 3)
        assertEquals(null, AudioJudge.fit(meter(film, 1).levels(), film))
    }

    /**
     * A real episode when AUDIO_FIXTURE is set: a folder with audio.raw (16 kHz mono s16le, from 0 s) and
     * one .srt per candidate; prints each fit. an anime episode: Erai-raws fits, NF is 3.5 s early.
     */
    @Test fun realEpisode() {
        val dir = System.getenv("AUDIO_FIXTURE")?.let(::File) ?: return
        val raw = File(dir, "audio.raw").readBytes()
        val m = SpeechMeter()
        val chunk = rate / 2 * 2
        var at = 0
        while (at < raw.size) {
            val len = minOf(chunk, raw.size - at)
            m.feed(ByteBuffer.wrap(raw, at, len).slice(), at / 2 * 1_000_000L / rate, 1, rate, float = false)
            at += len
        }
        val levels = m.levels()
        dir.listFiles { f -> f.name.endsWith(".srt") }!!.sorted().forEach { f ->
            val fit = AudioJudge.fit(levels, RefSync.cueTimes(f.readText()))
            assertNotNull(fit)
            println("AUDIO ${f.name}: at0 %.3f best %.3f shift %d frames %d".format(fit!!.at0, fit.best, fit.shiftMs, fit.frames))
        }
    }
}
