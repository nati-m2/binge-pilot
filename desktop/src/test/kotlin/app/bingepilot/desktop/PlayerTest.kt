package app.bingepilot.desktop

import android.view.KeyEvent
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.window.application
import app.bingepilot.AppContainer
import app.bingepilot.BingePilotApp
import app.bingepilot.core.*
import app.bingepilot.desktop.player.MpvPlayback
import app.bingepilot.player.Btn
import app.bingepilot.player.EngineEvent
import app.bingepilot.player.Hit
import app.bingepilot.player.PanelItem
import app.bingepilot.player.PlayerActivity
import app.bingepilot.player.PlayerController
import app.bingepilot.player.PlayerMouse
import app.bingepilot.player.PlayerSession
import app.bingepilot.ui.Screen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import java.awt.Component
import java.awt.Frame
import java.awt.Rectangle
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.SwingUtilities
import kotlin.concurrent.thread

/**
 * The TV's player and its subtitle flow against a made-up server, with the real mpv; skipped where the DLL is missing.
 * On Linux, with the system's libmpv: BP_SYSTEM_MPV=1 xvfb-run sh gradlew -Pdesktop :desktop:test --tests '*PlayerTest*'
 */
class PlayerTest {
    private val dir = Files.createTempDirectory("bp-subs-test").toFile()
    private val random = java.util.Random(7)
    /** When the film's lines are spoken. */
    private val film = generateSequence(5_000L) { it + 2500 + random.nextInt(6000) }.take(300).map { it..it + 1200 + random.nextInt(1200) }.toList()

    private fun srt(name: String, shiftMs: Long, times: List<LongRange> = film): File = File(dir, "$name.srt").apply {
        writeText(SubText.toSrt(times.mapIndexed { i, t -> SubText.Cue(t.first + shiftMs, t.last + shiftMs, "?שורה $i, מה נשמע") }))
    }

    private val inFile = Track("1", TrackType.Subtitle, "srt", "English", "eng", streamIndex = 2)

    /** One movie with English inside. Downloads replace each other, as on Plex. */
    private inner class Server(first: Track?, val line: Line? = null) : MediaServer {
        val calls = CopyOnWriteArrayList<String>()
        @Volatile var external = first
        val files = mutableMapOf<String, File>()
        var online = listOf<SubtitleResult>()
        override val id = "s"; override val name = "Test"; override val kind = ServerKind.Plex
        override val features = Features(subtitleSearch = true, serverConversion = line != null)
        override val personalList: PersonalList? = null
        override suspend fun libraries() = emptyList<Library>()
        override suspend fun browse(library: Library, start: Int, size: Int, sort: SortBy, filter: Filter) = Page(emptyList<Item>(), 0)
        override suspend fun genres(library: Library) = emptyList<Tag>()
        override suspend fun continueWatching(limit: Int) = emptyList<Item>()
        override suspend fun recentlyAdded(library: Library, limit: Int) = emptyList<Item>()
        override suspend fun item(id: String): Item {
            if (line?.up == false) throw java.io.IOException("no network")
            return Item(id, ItemType.Movie, "Some Film", versions = listOf(
                MediaVersion("v", "ref", 1_200_000, container = "mkv", tracks = listOfNotNull(inFile, external))))
        }
        override suspend fun children(id: String) = emptyList<Item>()
        override suspend fun episodes(showId: String) = emptyList<Item>()
        override suspend fun setWatched(id: String, watched: Boolean) {}
        override suspend fun refresh(id: String) {}
        override suspend fun delete(id: String) {}
        override suspend fun rememberAudio(version: MediaVersion, track: Track) {}
        override suspend fun rememberSubtitle(version: MediaVersion, track: Track?) { calls += "remember ${track?.id}" }
        override suspend fun searchSubtitles(item: Item, language: String) = online.filter { it.languageCode == language }
        override suspend fun downloadSubtitle(item: Item, result: SubtitleResult): Track {
            calls += "download ${result.id}"
            return hebrew(result.id, temporary = true).also { external = it }
        }
        override fun subtitleUrl(track: Track) = files[track.id]?.toURI()?.toString()
        override suspend fun subtitleTimes(version: MediaVersion, track: Track) = film.takeIf { track.id == "1" }
        override fun imageUrl(ref: String?, width: Int, height: Int, blur: Int): String? = null
        override fun themeUrl(item: Item): String? = null
        override suspend fun stream(item: Item, request: StreamRequest) = StreamSource(
            line?.url?.also { if (request.convertVideo) calls += "convert" } ?: "av://lavfi:color=c=navy:duration=1200:size=640x360:rate=25",
            subtitleUrls = listOfNotNull(external).mapNotNull { t -> subtitleUrl(t)?.let { t.id to it } }.toMap())
        override suspend fun stopStream(session: String) {}
        override suspend fun report(item: Item, state: PlayState, positionMs: Long, durationMs: Long) { calls += "report $state" }
    }

    /** Twenty minutes of silence over a connection that can break: until [mend], only [sent] bytes of it come through. */
    private class Line(private val sent: Long) : AutoCloseable {
        private val rate = 96_000 // bytes a second: 48 kHz, 16 bits
        private val size = 44L + 1200 * rate
        private val head = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt((size - 8).toInt()); put("WAVEfmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(rate / 2); putInt(rate); putShort(2); putShort(16); put("data".toByteArray()); putInt((size - 44).toInt())
        }.array()
        @Volatile var up = true; private set
        @Volatile private var whole = false
        private var door = java.net.ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())
        private val port = door.localPort
        private val open = CopyOnWriteArrayList<java.net.Socket>()
        val url = "http://127.0.0.1:$port/film.wav"
        init { listen() }

        private fun listen() { val d = door; thread(isDaemon = true) { runCatching { while (true) d.accept().let { s -> open += s; thread(isDaemon = true) { runCatching { answer(s) } } } } } }

        private fun answer(s: java.net.Socket) {
            val asked = s.inputStream.bufferedReader().lineSequence().takeWhile { it.isNotEmpty() }.toList()
            val from = asked.firstNotNullOfOrNull { Regex("(?i)range: bytes=(\\d+)-.*").find(it) }?.groupValues?.get(1)?.toLong() ?: 0
            val out = s.outputStream
            out.write("HTTP/1.1 206 Partial Content\r\nContent-Type: audio/wav\r\nAccept-Ranges: bytes\r\nContent-Length: ${size - from}\r\nContent-Range: bytes $from-${size - 1}/$size\r\nConnection: close\r\n\r\n".toByteArray())
            var at = from
            while (at < size) {
                if (!whole && at >= sent) { Thread.sleep(20); if (s.isClosed) return; continue }
                val n = minOf(4096, size - at, if (whole) size else sent - at).toInt()
                out.write(ByteArray(n) { i -> if (at + i < 44) head[(at + i).toInt()] else 0 }); at += n
            }
            s.close()
        }

        fun cut() { up = false; door.close(); open.forEach { it.close() } }
        fun mend() { whole = true; door = java.net.ServerSocket(port, 50, java.net.InetAddress.getLoopbackAddress()); listen(); up = true }
        override fun close() { door.close(); open.forEach { it.close() } }
    }

    private fun hebrew(id: String, temporary: Boolean) =
        Track(id, TrackType.Subtitle, "srt", "Hebrew", "heb", selected = true, external = true, temporary = temporary)

    private val systemMpv = System.getenv("BP_SYSTEM_MPV") != null
    @Before fun mpv() {
        val mpv = File("mpv/windows-x64").absoluteFile
        assumeTrue(File(mpv, "libmpv-2.dll").isFile || systemMpv)
        System.setProperty("bp.mpvDir", mpv.path)
    }
    @After fun clean() { dir.deleteRecursively() }

    private fun <T> ui(block: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(block) }; return r!!.getOrThrow() }

    private fun app(server: Server) = BingePilotApp(Config(File(dir, "config"))).also { app ->
        AppContainer::class.java.getDeclaredField("server").apply { isAccessible = true }.set(app.container, server)
        app.container.prefs.run { subLangs = listOf("he", "en"); serverId = "s"; serverName = "Test"; sleepTimerOption = true; nightOption = true }
        Strings.use("en")
    }

    private fun play(server: Server, check: (PlayerActivity) -> Unit) {
        val app = app(server)
        val frame = Frame("player test")
        val p = ui {
            PlayerActivity().also { p ->
                app.open = {
                    p.launch(app, it)
                    // A made-up screen has no OpenGL and no sound
                    if (systemMpv) p.surface.use { m -> m.set("vo", "null"); m.set("ao", "null") }
                }
                PlayerActivity.start(app, "m", 0)
                frame.add(p.surface.canvas); frame.setSize(640, 400); frame.isVisible = true
            }
        }
        try { check(p) } finally { ui { p.userLeaves() }; ui { frame.dispose() } }
    }

    private fun waitFor(what: String, p: PlayerActivity, test: () -> Boolean) {
        val until = System.currentTimeMillis() + 25_000
        while (!ui(test)) {
            assertTrue("no $what: ring ${p.ui.syncProgress.value} ${p.ui.syncStatus.value}, done ${p.ui.syncDone.value}, error ${p.ui.error.value}, at ${p.ui.timeMs.value}",
                System.currentTimeMillis() < until)
            Thread.sleep(100)
        }
    }
    private fun key(p: PlayerActivity, code: Int) = ui { p.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)) }

    @Test fun playsSeeksAndTellsTheServer() {
        val server = Server(null)
        play(server) { p ->
            waitFor("playback", p) { p.ui.playing.value && p.ui.timeMs.value > 500 }
            ui { p.player.seekTo(10_000) }
            waitFor("seek", p) { p.ui.timeMs.value in 10_000..16_000 }
            key(p, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            waitFor("pause", p) { !p.ui.playing.value }
        }
        val until = System.currentTimeMillis() + 3000
        while ("report Stopped" !in server.calls && System.currentTimeMillis() < until) Thread.sleep(50)
        assertTrue("${server.calls}", "report Stopped" in server.calls)
    }

    /** The network goes and comes back: the same file from the same place, and nothing is asked of the server but to be there. */
    @Test fun aBrokenConnectionIsWaitedFor() = Line(sent = 44 + 96_000 * 8).use { line ->
        val server = Server(null, line)
        play(server) { p ->
            waitFor("playback", p) { p.ui.timeMs.value > 2_000 }
            line.cut()
            waitFor("the break", p) { p.ui.offline.value }
            val at = ui { p.ui.timeMs.value }
            assertTrue("broke at $at", at in 5_000..9_000)
            Thread.sleep(5_000)
            assertTrue(ui { p.ui.offline.value && p.ui.buffering.value && !p.ui.error.value })
            line.mend()
            waitFor("going on", p) { !p.ui.offline.value && p.ui.timeMs.value > at + 1_000 }
            assertTrue("went on at ${p.ui.timeMs.value}, broke at $at", p.ui.timeMs.value < at + 4_000)
            assertTrue("${server.calls}", "convert" !in server.calls)
        }
    }

    /** mpv only says that the file ended. */
    @Test fun whereAFileEndedTellsWhy() {
        val hour = 3_600_000L
        assertEquals(EngineEvent.Ended, MpvPlayback.ended(hour - 2_000, hour, -1))
        assertEquals(EngineEvent.Lost, MpvPlayback.ended(1_000_000, hour, -1))
        assertEquals(EngineEvent.Lost, MpvPlayback.ended(hour * 95 / 100, hour, -1))
        assertEquals("another break, further on", EngineEvent.Lost, MpvPlayback.ended(1_200_000, hour, 1_000_000))
        assertEquals("cut short there", EngineEvent.Error, MpvPlayback.ended(1_000_200, hour, 1_000_000))
        assertEquals("a length that is too long", EngineEvent.Ended, MpvPlayback.ended(hour * 95 / 100, hour, hour * 95 / 100))
        assertEquals("no length known", EngineEvent.Ended, MpvPlayback.ended(5_000, 0, -1))
    }

    @Test fun smartSyncMovesALateSubtitle() {
        val server = Server(hebrew("10", temporary = false))
        server.files["10"] = srt("late", 3_000)
        play(server) { p ->
            waitFor("sync", p) { p.ui.syncDone.value }
            assertEquals(-3000.0, ui { p.ui.subTotalMs() }.toDouble(), 150.0)
            assertTrue("the server is left alone: ${server.calls}", server.calls.none { !it.startsWith("report") })
        }
    }

    @Test fun subPilotTakesTheHumanSubtitleThatFits() {
        val server = Server(null)
        val other = java.util.Random(99)
        server.files["bad"] = srt("bad", 0, generateSequence(9_000L) { it + 2000 + other.nextInt(9000) }.take(280).map { it..it + 900 + other.nextInt(2000) }.toList())
        server.files["good"] = srt("good", 0)
        server.online = listOf("bad", "good").map { SubtitleResult(it, "Some.Film.2020.$it", "he", "Test", 5) }
        play(server) { p ->
            waitFor("playback", p) { p.ui.playing.value }
            ui { PlayerMouse.player = p; PlayerMouse.click(Hit.Button(Btn.Subs), 0.5f) }
            waitFor("subtitles window", p) { p.ui.panel.value == "subsearch" && p.ui.panelItems.value.any { it is PanelItem.Choice && it.label == "SubPilot" } }
            ui { PlayerMouse.click(Hit.Row(p.ui.panelItems.value.indexOfFirst { it is PanelItem.Choice && it.label == "SubPilot" }), 0.5f) }
            waitFor("subtitle", p) { p.ui.syncDone.value }
            assertEquals(listOf("download bad", "download good"), server.calls.filter { it.startsWith("download") })
        }
    }

    private fun engine(p: PlayerActivity) =
        (PlayerController::class.java.getDeclaredField("session").apply { isAccessible = true }.get(p.player) as PlayerSession).engine as MpvPlayback

    @Test fun theDelayOutlivesARetry() = play(Server(null)) { p ->
        waitFor("playback", p) { p.ui.timeMs.value > 500 }
        ui { engine(p).run { setSubtitleDelay(1500); open(StreamSource("av://lavfi:color=c=green:duration=60:size=640x360:rate=25"), 5_000, 60_000) } }
        waitFor("the second opening", p) { p.ui.timeMs.value in 5_500..20_000 }
        assertEquals(1.5, p.surface.stats["sub-delay"]!!.toDouble(), 0.001)
    }

    @Test fun aSubtitleTurnedOffWhileItLoadsStaysOff() = play(Server(null)) { p ->
        waitFor("playback", p) { p.ui.timeMs.value > 500 }
        val url = srt("slow", 0).toURI().toString()
        ui { engine(p).addSubtitle(url, true, "srt", null) }
        waitFor("subtitle", p) { (p.surface.stats["sid"] ?: "no") != "no" }
        ui { engine(p).selectSubtitle(app.bingepilot.player.PlaybackEngine.NONE) }
        val other = srt("other", 0)
        ui { p.surface.use { it.addSubtitle(other.absolutePath); it.subtitle(null) } }
        Thread.sleep(1500)
        assertEquals("no", p.surface.stats["sid"])
    }

    @Test fun aClickOnTheBarBeatsTheArrows() = play(Server(null)) { p ->
        waitFor("playback", p) { p.ui.playing.value && p.ui.timeMs.value > 500 && p.ui.durationMs.value > 0 }
        ui { PlayerMouse.player = p }
        key(p, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
        assertTrue(ui { p.ui.scrubMs.value != null })
        ui { PlayerMouse.click(Hit.Bar, 10_000f / p.ui.durationMs.value) }
        Thread.sleep(1800)
        assertTrue("at ${p.ui.timeMs.value}", ui { p.ui.timeMs.value } in 9_500..20_000)
    }

    @Test fun languageArrowsWaitForADownload() = play(Server(null)) { p ->
        val subs = p.player.subWin
        ui { PlayerMouse.player = p; p.ui.panel.value = "subsearch"; subs.pickBaseFor = "heb"; p.player.subBusy = true; PlayerMouse.click(Hit.Step(1), 0.5f) }
        assertEquals("heb", subs.pickBaseFor)
        ui { p.player.subBusy = false }
    }

    /** The real window, with the controls over the video; pictures in build/shots. */
    @Test fun theWindow() {
        val server = Server(hebrew("10", temporary = false))
        server.files["10"] = srt("late", 3_000)
        val app = app(server)
        var window: ComposeWindow? = null; var player: PlayerActivity? = null
        var exit = {}; var toggle = {}
        val t = thread { application(exitProcessOnExit = false) {
            exit = ::exitApplication
            BingePilot(app, Screen.Detail("m"), { w, t -> window = w; toggle = t }, { player = it })
        } }
        fun shot(name: String) {
            Thread.sleep(700)
            val f = File("build/shots/$name.png").apply { parentFile.mkdirs() }
            javax.imageio.ImageIO.write(java.awt.Robot().createScreenCapture(ui { window!!.contentPane.run { java.awt.Rectangle(locationOnScreen, size) } }), "png", f)
        }
        try {
            val until = System.currentTimeMillis() + 15_000
            while (window == null && System.currentTimeMillis() < until) Thread.sleep(100)
            ui { window!!.isAlwaysOnTop = true }
            Thread.sleep(2500); shot("w-detail")
            assertEquals(9, ui { window!!.iconImages.size })
            javax.imageio.ImageIO.write(java.awt.Robot().createScreenCapture(ui { window!!.bounds }), "png", File("build/shots/w-title.png"))
            ui { PlayerActivity.start(app, "m", 60_000) }
            while (player == null && System.currentTimeMillis() < until) Thread.sleep(100)
            val p = player!!
            waitFor("playback", p) { p.ui.playing.value && p.ui.timeMs.value > 61_000 }
            ui { p.player.showOverlay() }; shot("w-controls")
            ui { PlayerMouse.click(Hit.Button(Btn.Tracks), 0.5f) }; shot("w-options")
            key(p, KeyEvent.KEYCODE_BACK)
            ui { PlayerMouse.click(Hit.Button(Btn.Subs), 0.5f) }; shot("w-subtitles")
            key(p, KeyEvent.KEYCODE_BACK)
            key(p, KeyEvent.KEYCODE_MENU); Thread.sleep(1500); shot("w-stats")
            key(p, KeyEvent.KEYCODE_MENU)
            // Full screen and back: the window, the video and the controls have their sizes again
            fun sizes() = ui {
                val r = WinDef.RECT()
                User32.INSTANCE.GetWindowRect(WinDef.HWND(Native.getComponentPointer(window!!)), r)
                val controls = window!!.ownedWindows.first { it.isVisible }
                fun onScreen(c: Component) = Rectangle(c.locationOnScreen, c.size)
                listOf("windows ${r.toRectangle()}", "java ${window!!.bounds}", "pane ${onScreen(window!!.contentPane)}",
                    "video ${onScreen(p.surface.canvas)}", "controls ${controls.bounds}")
            }
            val before = sizes()
            println("SIZES scale ${window!!.graphicsConfiguration.defaultTransform.scaleX} before $before")
            ui { toggle() }
            Thread.sleep(1500); println("SIZES full ${sizes()}"); shot("w-full")
            ui { toggle() }
            Thread.sleep(1500); val back = sizes(); println("SIZES back $back"); shot("w-back")
            assertEquals(before, back)
            ui { p.userLeaves() }
            Thread.sleep(1500); shot("w-after")
            assertEquals(null, player)
        } finally { ui { exit() }; t.join(5000) }
    }

    /** Playing from full screen stays in full screen, and so does coming back. */
    @Test fun playingKeepsFullScreen() {
        val app = app(Server(null))
        var window: ComposeWindow? = null; var player: PlayerActivity? = null
        var exit = {}; var toggle = {}
        val t = thread { application(exitProcessOnExit = false) {
            exit = ::exitApplication
            BingePilot(app, Screen.Detail("m"), { w, t -> window = w; toggle = t }, { player = it })
        } }
        fun now(what: String) = ui {
            val r = WinDef.RECT()
            User32.INSTANCE.GetWindowRect(WinDef.HWND(Native.getComponentPointer(window!!)), r)
            println("SIZES $what state ${window!!.extendedState} ${r.toRectangle()} java ${window!!.bounds} owned ${window!!.ownedWindows.map { it.bounds }}")
            window!!.extendedState to r.toRectangle()
        }
        try {
            val until = System.currentTimeMillis() + 15_000
            while (window == null && System.currentTimeMillis() < until) Thread.sleep(100)
            Thread.sleep(2000)
            ui { toggle() }
            Thread.sleep(1500); val full = now("full")
            ui { PlayerActivity.start(app, "m", 60_000) }
            for (i in 1..6) { Thread.sleep(500); now("play $i") }
            assertEquals(full, now("playing"))
            ui { player!!.userLeaves() }
            Thread.sleep(1500)
            assertEquals(full, now("after"))
            // Another program comes to the front: the window stays where it is
            ui { window!!.dispatchEvent(java.awt.event.WindowEvent(window, java.awt.event.WindowEvent.WINDOW_DEACTIVATED)) }
            Thread.sleep(1000)
            assertEquals(full, now("deactivated"))
            // From maximized and back
            ui { toggle(); window!!.extendedState = Frame.MAXIMIZED_BOTH }
            Thread.sleep(1000); val max = now("maximized")
            assertEquals(Frame.MAXIMIZED_BOTH, max.first)
            ui { toggle() }; Thread.sleep(1000); assertEquals(full.second, now("full from maximized").second)
            ui { toggle() }; Thread.sleep(1000); assertEquals(max, now("maximized again"))
        } finally { ui { exit() }; t.join(5000) }
    }

    /** Full screen on inside the player and off after it: the window must still take the keys and the mouse. */
    @Test fun theWindowIsNeverLocked() {
        val app = app(Server(null))
        var window: ComposeWindow? = null; var player: PlayerActivity? = null
        var exit = {}; var toggle = {}
        val t = thread { application(exitProcessOnExit = false) {
            exit = ::exitApplication
            BingePilot(app, Screen.Detail("m"), { w, f -> window = w; toggle = f }, { player = it })
        } }
        fun open(what: String) = ui { assertTrue("locked $what", User32.INSTANCE.GetWindowLong(WinDef.HWND(Native.getComponentPointer(window!!)), -16) and 0x08000000 == 0) }
        try {
            val until = System.currentTimeMillis() + 15_000
            while (window == null && System.currentTimeMillis() < until) Thread.sleep(100)
            Thread.sleep(2000)
            for (round in 1..2) {
                ui { PlayerActivity.start(app, "m", 60_000) }; Thread.sleep(2000); open("while playing")
                ui { toggle() }; Thread.sleep(800); open("in full screen")
                if (round == 1) { ui { player!!.userLeaves() }; Thread.sleep(1200); ui { toggle() } }
                else { ui { toggle() }; Thread.sleep(800); ui { player!!.userLeaves() } }
                Thread.sleep(1200); open("after round $round")
            }
            // Closing the window while something plays
            ui { PlayerActivity.start(app, "m", 60_000) }; Thread.sleep(1500)
            ui { window!!.dispatchEvent(java.awt.event.WindowEvent(window, java.awt.event.WindowEvent.WINDOW_CLOSING)) }
            t.join(8000)
            assertTrue("still open", !t.isAlive)
        } finally { if (t.isAlive) { ui { exit() }; t.join(5000) } }
    }

    @Test fun seekPreviewsAreMadeHere() = kotlinx.coroutines.runBlocking {
        val frames = app.bingepilot.player.DeviceFrames("av://lavfi:testsrc2=duration=20:size=640x360:rate=25", emptyMap())
        try { for (ms in listOf(2_000L, 4_000L)) assertEquals("at $ms", 320, frames.frame(ms)?.width) } finally { frames.release() }
    }

    @Test fun themeMusicStartsAndStops() {
        val t = app.bingepilot.media.ThemeMusic()
        ui { t.play("show", "av://lavfi:sine=duration=30", 0.03f) }
        Thread.sleep(1000)
        assertEquals("show", ui { t.currentKey })
        ui { t.stop() }; Thread.sleep(700)
        assertEquals(null, ui { t.currentKey })
    }

    @Test fun autoSyncSectionsGoIntoTheFile() {
        val text = SubText.toSrt(listOf(SubText.Cue(1_000, 2_000, "a"), SubText.Cue(60_000, 61_000, "b")))
        assertEquals(listOf(1_500L..2_500L, 58_000L..59_000L), RefSync.cueTimes(MpvPlayback.shifted(text, listOf(0L to 500L, 30_000L to -2_000L))))
    }

    @Test fun hebrewLinesAreLaidOutLeftToRight() {
        assertEquals("1\n00:00:01,000 --> 00:00:02,000\n\u200E?מי אתה\nWho?",
            MpvPlayback.leftToRight("1\n00:00:01,000 --> 00:00:02,000\n?מי אתה\nWho?"))
    }
}
