@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package app.bingepilot.desktop

import android.content.Intent
import android.view.KeyEvent
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import app.bingepilot.AppContainer
import app.bingepilot.BingePilotApp
import app.bingepilot.core.*
import app.bingepilot.player.PlayerActivity
import app.bingepilot.ui.Screen
import app.bingepilot.ui.screens.Boot
import app.bingepilot.ui.screens.BrowserSignIn
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.awt.Frame
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.SwingUtilities

/**
 * The user's own server, only when asked for: -PbpReal=true. It only reads: [ReadOnly] stops everything that would
 * change the server (positions, watched marks, downloads, conversions). Settings are a copy, deleted at the end.
 * Screens are drawn off screen; the player runs outside the desktop, silent. Pictures: build/shots/real-*.
 */
class RealServerTest {
    private val dir = Files.createTempDirectory("bp-real").toFile()
    private val blocked = CopyOnWriteArrayList<String>()
    private lateinit var app: BingePilotApp
    private lateinit var server: MediaServer

    private inner class ReadOnly(real: MediaServer) : MediaServer by real {
        private val to = real
        override val personalList: PersonalList? = real.personalList?.let { l ->
            object : PersonalList by l {
                override suspend fun add(key: String) { blocked += "list add" }
                override suspend fun remove(key: String) { blocked += "list remove" }
            }
        }
        override suspend fun setWatched(id: String, watched: Boolean) { blocked += "watched" }
        override suspend fun refresh(id: String) { blocked += "refresh" }
        override suspend fun delete(id: String) { blocked += "delete" }
        override suspend fun rememberAudio(version: MediaVersion, track: Track) { blocked += "audio" }
        override suspend fun rememberSubtitle(version: MediaVersion, track: Track?) { blocked += "subtitle" }
        override suspend fun searchSubtitles(item: Item, language: String) = emptyList<SubtitleResult>()
        override suspend fun downloadSubtitle(item: Item, result: SubtitleResult): Track? { blocked += "download"; return null }
        override suspend fun removeSubtitle(item: Item, track: Track): Boolean { blocked += "remove subtitle"; return false }
        override suspend fun stream(item: Item, request: StreamRequest): StreamSource {
            check(!request.convertAudio && !request.convertVideo) { "asked the server to convert" }
            return to.stream(item, request)
        }
        override suspend fun stopStream(session: String) { blocked += "stop" }
        override suspend fun report(item: Item, state: PlayState, positionMs: Long, durationMs: Long) { blocked += "report $state" }
    }

    @Before fun connect() {
        assumeTrue(System.getProperty("bp.real") == "true")
        File(System.getenv("APPDATA"), "BingePilot/settings.properties").copyTo(File(dir, "settings.properties"))
        File("mpv/windows-x64").absoluteFile.let { System.setProperty("bp.mpvDir", it.path) }
        app = BingePilotApp(Config(dir))
        val first = runBlocking { Boot.decide(app.container) }
        println("REAL first screen ${first::class.simpleName}")
        server = ReadOnly(app.container.requireServer())
        AppContainer::class.java.getDeclaredField("server").apply { isAccessible = true }.set(app.container, server)
    }
    @After fun clean() { dir.deleteRecursively(); println("REAL blocked ${blocked.groupingBy { it }.eachCount()}") }

    private fun shot(screen: Screen, name: String) = runDesktopComposeUiTest(1600, 900) {
        val main = MainActivity().also { it.launch(app, Intent(app, MainActivity::class.java)); it.applyPrefs() }
        setContent { main.Content(false, {}, screen) }
        // Network and pictures take real time
        repeat(20) { Thread.sleep(200); mainClock.advanceTimeBy(200); waitForIdle() }
        val f = File("build/shots/real-$name.png").apply { parentFile.mkdirs() }
        javax.imageio.ImageIO.write(onAllNodes(isRoot()).onLast().captureToImage().toAwtImage(), "png", f)
    }

    @Test fun screens() {
        val libs = runBlocking { server.libraries() }
        val watching = runBlocking { server.continueWatching() }
        println("REAL ${libs.size} libraries, ${watching.size} to continue")
        val failed = mutableListOf<String>()
        fun look(s: Screen, name: String) { runCatching { shot(s, name) }.onFailure { failed += "$name: $it" } }
        look(Screen.Home, "home")
        libs.forEachIndexed { i, l -> look(Screen.Library(l), "library-$i") }
        val movie = libs.firstOrNull { it.type == LibraryType.Movies }?.let { runBlocking { server.recentlyAdded(it, 1) }.firstOrNull() }
        movie?.let { look(Screen.Detail(it.id), "movie") }
        val episode = watching.firstOrNull { it.type == ItemType.Episode }
        episode?.let { look(Screen.Detail(it.id), "episode"); it.showId?.let { s -> look(Screen.Show(s), "show") } }
        look(Screen.Watchlist, "watchlist"); look(Screen.Search, "search"); look(Screen.Profiles(true), "profiles")
        look(Screen.Servers, "servers"); look(Screen.Libraries(false), "libraries"); look(Screen.Settings, "settings")
        assertTrue(failed.joinToString("\n"), failed.isEmpty())
    }

    /** Signed out, with Plex's own codes: the button opens the page behind the QR code. Nothing is signed in. */
    @Test fun signIn() = listOf("en", "iw", "ru").forEach { lang ->
        val out = BingePilotApp(Config(File(dir, "signed-out-$lang"))).also { it.container.prefs.language = lang }
        val opened = CopyOnWriteArrayList<String>()
        val real = BrowserSignIn.browse
        BrowserSignIn.browse = { opened += it }
        try {
            runDesktopComposeUiTest(1600, 900) {
                val main = MainActivity().also { it.launch(out, Intent(out, MainActivity::class.java)); it.applyPrefs() }
                setContent { main.Content(false, {}, Screen.Login) }
                repeat(15) { Thread.sleep(200); mainClock.advanceTimeBy(100); waitForIdle() }
                javax.imageio.ImageIO.write(onAllNodes(isRoot()).onLast().captureToImage().toAwtImage(), "png", File("build/shots/real-login-$lang.png").apply { parentFile.mkdirs() })
                onNodeWithText(BrowserSignIn.label).performClick(); waitForIdle()
            }
        } finally { BrowserSignIn.browse = real }
        assertTrue("$lang: ${opened.size}", opened.single().startsWith("https://app.plex.tv/auth#?clientID=") && "&code=" in opened.single())
        java.net.URI(opened.single())
    }

    private fun <T> ui(block: () -> T): T { var r: Result<T>? = null; SwingUtilities.invokeAndWait { r = runCatching(block) }; return r!!.getOrThrow() }

    /** A few seconds of what is being watched: start, seek, pause, next episode, previews. */
    @Test fun plays() {
        val items = runBlocking { server.continueWatching() }.filter { it.type == ItemType.Episode || it.type == ItemType.Movie }.take(4)
        val failed = mutableListOf<String>()
        items.forEachIndexed { i, item ->
            val frame = Frame("real").apply { focusableWindowState = false; setBounds(-9000, 0, 640, 360) }
            val p = ui {
                PlayerActivity().also { p ->
                    app.open = { p.launch(app, it) }
                    PlayerActivity.start(app, item.id, 60_000)
                    p.surface.changeVolume(-100)
                    frame.add(p.surface.canvas); frame.isVisible = true
                }
            }
            fun wait(what: String, ms: Long = 20_000, test: () -> Boolean): Boolean {
                val from = System.currentTimeMillis()
                while (!ui(test)) {
                    if (System.currentTimeMillis() - from > ms) { failed += "$i $what: at ${p.ui.timeMs.value} error ${p.ui.error.value} buffering ${p.ui.buffering.value}"; return false }
                    Thread.sleep(50)
                }
                println("REAL $i $what ${System.currentTimeMillis() - from}ms"); return true
            }
            fun key(code: Int) = ui { p.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)) }
            try {
                if (wait("start") { p.ui.playing.value && p.ui.timeMs.value in 60_500..90_000 }) {
                    ui { p.player.seekTo(p.ui.durationMs.value / 2) }
                    wait("seek") { !p.ui.buffering.value && p.ui.timeMs.value > p.ui.durationMs.value / 2 + 500 }
                    key(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
                    wait("preview", 8000) { p.ui.preview.value != null || p.ui.scrubMs.value == null }
                    println("REAL $i preview ${ui { p.ui.preview.value != null }}")
                    Thread.sleep(2500)
                    if (ui { p.ui.stats.value } == null) key(KeyEvent.KEYCODE_MENU)
                    if (wait("statistics", 5000) { p.ui.stats.value != null }) println("REAL $i stats ${ui { p.ui.stats.value }!!.filterNot { it.startsWith("File") }}")
                    println("REAL $i audio ${ui { p.ui.audioTracks.value.size }} subtitles ${ui { p.ui.subTracks.value.map { it.second } }}")
                    if (item.type == ItemType.Episode) {
                        val title = ui { p.ui.title.value }
                        key(KeyEvent.KEYCODE_MEDIA_NEXT)
                        wait("next episode") { p.ui.title.value != title && p.ui.playing.value && p.ui.timeMs.value in 500..60_000 }
                    }
                }
            } finally { ui { p.userLeaves() }; Thread.sleep(500); ui { frame.dispose() } }
        }
        assertTrue(failed.joinToString("\n"), failed.isEmpty())
    }
}
