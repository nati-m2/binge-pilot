package app.bingepilot.desktop

import app.bingepilot.core.AudioJudge
import app.bingepilot.core.RefSync
import app.bingepilot.player.ServerAudio
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.File

/**
 * The audio referee's reader on a real file, only when JUDGE_FIXTURE is set: a folder with url.txt (the file's
 * address, token included), expect.txt (the .srt that should win) and one .srt per candidate.
 */
class JudgeAudioTest {
    @Test fun picksTheTimedOne() {
        val dir = System.getenv("JUDGE_FIXTURE")?.let(::File) ?: return
        val url = File(dir, "url.txt").readText().trim()
        val windows = listOf(285_000L, 712_000L, 1_140_000L).map { it - 35_000..it + 35_000 }
        val t0 = System.currentTimeMillis()
        val levels = runBlocking { ServerAudio().levels(url, windows, mpegTs = true, durationMs = 1_423_126) }
        println("JUDGE read in ${System.currentTimeMillis() - t0} ms")
        assertNotNull(levels)
        val fits = dir.listFiles { f -> f.name.endsWith(".srt") }!!.associate { f ->
            f.name to AudioJudge.fit(levels!!, RefSync.cueTimes(f.readText()), minFrames = 1000)!!
        }
        fits.forEach { (n, f) -> println("JUDGE $n at0 %.3f best %.3f at %d".format(f.at0, f.best, f.shiftMs)) }
        assertEquals(File(dir, "expect.txt").readText().trim(), AudioJudge.pick(fits))
    }
}
