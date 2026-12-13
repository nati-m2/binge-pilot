package app.bingepilot.desktop

import app.bingepilot.core.StreamSource
import app.bingepilot.desktop.player.MpvEngine
import app.bingepilot.desktop.player.MpvEvent
import com.sun.jna.Native
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.Canvas
import java.awt.Frame
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.SwingUtilities

/** The real libmpv with a made-up video, in a small window; skipped where the DLL or Vulkan is missing. */
class MpvEngineTest {
    @Test fun playsSeeksAndEnds() {
        val dir = File("mpv/windows-x64").absoluteFile
        assumeTrue(File(dir, "libmpv-2.dll").isFile)
        // libmpv doesn't load without it; it comes with the graphics driver, which the CI's machine lacks
        assumeTrue(File(System.getenv("SystemRoot"), "System32/vulkan-1.dll").isFile)
        System.setProperty("bp.mpvDir", dir.path)
        val events = CopyOnWriteArrayList<MpvEvent>()
        fun waitFor(what: String, test: (MpvEvent) -> Boolean) {
            val until = System.currentTimeMillis() + 15_000
            while (events.none(test)) {
                assertTrue("no $what; got $events", System.currentTimeMillis() < until)
                Thread.sleep(50)
            }
        }
        val frame = Frame("mpv test")
        lateinit var mpv: MpvEngine
        SwingUtilities.invokeAndWait {
            val canvas = Canvas()
            frame.add(canvas); frame.setSize(480, 300); frame.isVisible = true
            mpv = MpvEngine(Native.getComponentID(canvas)) { events += it }
        }
        try {
            val video = StreamSource("av://lavfi:testsrc=duration=20:size=320x180:rate=25")
            SwingUtilities.invokeAndWait { mpv.open(video, 0, "test") }
            waitFor("load") { it is MpvEvent.Loaded }
            waitFor("video track") { e -> e is MpvEvent.Tracks && e.list.any { it.type == "video" } }
            waitFor("time") { it is MpvEvent.Time && it.ms in 500..5000 }
            SwingUtilities.invokeAndWait { mpv.pause(true) }
            waitFor("pause") { it is MpvEvent.Paused && it.on }
            SwingUtilities.invokeAndWait { mpv.seek(18_000); mpv.pause(false) }
            waitFor("seek") { it is MpvEvent.Time && it.ms >= 18_000 }
            waitFor("end") { it is MpvEvent.Ended }
            events.clear()
            // Seek previews: no sound track
            SwingUtilities.invokeAndWait { mpv.open(StreamSource("av://lavfi:sine=duration=20"), 0, "silent", sound = false) }
            waitFor("sound file") { it is MpvEvent.Tracks && it.list.any { t -> t.type == "audio" } }
            assertTrue("aid ${mpv.stats["aid"]}", mpv.stats["aid"] == "no")
            events.clear()
            SwingUtilities.invokeAndWait { mpv.open(StreamSource("no-such-file.mkv"), 0, "missing") }
            waitFor("failure") { it is MpvEvent.Failed }
        } finally {
            SwingUtilities.invokeAndWait { mpv.release(); frame.dispose() }
        }
    }
}
