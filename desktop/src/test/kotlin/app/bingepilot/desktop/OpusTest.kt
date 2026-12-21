package app.bingepilot.desktop

import ai.onnxruntime.OrtEnvironment
import app.bingepilot.data.OpusMt
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** The TV app's translator on this computer. The models are built for ARM, so a real run matters. */
class OpusTest {
    @Test fun onnxRuntimeLoads() { assertTrue("CPU" in OrtEnvironment.getAvailableProviders().toString()) }

    /** Only where the app has the Hebrew model; nothing is downloaded here. */
    @Test fun translatesToHebrew() {
        val opus = OpusMt(File(System.getenv("LOCALAPPDATA") ?: ".", "BingePilot/opus"), OkHttpClient())
        assumeTrue(opus.ready(opus.model("he")))
        val lines = listOf("Where are you going?", "I don't know.", "")
        val started = System.currentTimeMillis()
        val out = runBlocking { opus.translate(lines, "he") }
        println("opus: $out in ${System.currentTimeMillis() - started}ms")
        assertEquals(3, out.size)
        assertTrue(out.take(2).all { l -> l.any { it in 'א'..'ת' } })
        assertEquals("", out[2])
    }
}
