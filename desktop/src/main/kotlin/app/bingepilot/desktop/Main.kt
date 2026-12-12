package app.bingepilot.desktop

import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.bingepilot.BingePilotApp
import app.bingepilot.player.PlayerActivity
import app.bingepilot.ui.Screen
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okio.Path.Companion.toOkioPath

fun main() = application { BingePilot(remember { BingePilotApp() }) }

/** The window, its screens and the player over them. [first], [onWindow] and [onPlayer] are for tests. */
@Composable
fun ApplicationScope.BingePilot(app: BingePilotApp, first: Screen? = null, onWindow: (ComposeWindow, toggleFullscreen: () -> Unit) -> Unit = { _, _ -> }, onPlayer: (PlayerActivity?) -> Unit = {}) {
    val main = remember { MainActivity().also { it.launch(app, Intent(app, MainActivity::class.java)); it.applyPrefs() } }
    // 1600x900, or what the screen has room for, in the same shape
    val room = remember { java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }
    val fit = minOf(1f, room.width / 1600f, room.height / 900f)
    val state = rememberWindowState(width = (1600 * fit).dp, height = (900 * fit).dp, position = WindowPosition(Alignment.Center))
    var player by remember { mutableStateOf<PlayerActivity?>(null) }
    val full = remember { FullScreen() }
    var shown by remember { mutableStateOf<ComposeWindow?>(null) }
    fun toggleFullscreen() { shown?.let(full::toggle) }
    remember {
        app.open = { intent ->
            if (player == null) {
                app.container.theme.stop()
                main.resumed(false)
                val p = PlayerActivity()
                // The screens under it load again: watched marks and positions changed
                p.onGone = { player = null; main.resumed(true); onPlayer(null) }
                p.launch(app, intent)
                if (!p.isFinishing) { player = p; onPlayer(p) }
            }
        }
    }
    var closing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun close() {
        if (closing) return
        val p = player
        closing = true // the window goes now; the server gets its last calls after it
        scope.launch {
            if (p != null) {
                p.userLeaves()
                delay(300)
                repeat(27) { if (app.container.http.dispatcher.runningCallsCount() > 0) delay(100) }
            }
            exitApplication()
        }
    }
    Window(onCloseRequest = ::close, visible = !closing, state = state, title = "Binge Pilot",
        onPreviewKeyEvent = { e ->
            val p = player
            when {
                // The controls window has the keys; they come here when this one was clicked (its title bar)
                p != null -> playerKey(p, e, ::toggleFullscreen)
                e.type == KeyEventType.KeyDown && e.key == Key.F11 -> { toggleFullscreen(); true }
                else -> false
            }
        }) {
        remember { shown = window; onWindow(window, ::toggleFullscreen) }
        LaunchedEffect(Unit) { window.iconImages = windowIcons }
        // Test hook: -Dbp.shot=<file.png> -Dbp.shotAfter=<ms> saves the window and quits
        System.getProperty("bp.shot")?.let { path ->
            LaunchedEffect(Unit) {
                // -Dbp.shotLoop=true keeps running and refreshes the file every 3s
                val loop = System.getProperty("bp.shotLoop") == "true"
                delay(System.getProperty("bp.shotAfter")?.toLong() ?: 8000)
                do {
                    javax.imageio.ImageIO.write(java.awt.Robot().createScreenCapture(window.bounds), "png", java.io.File(path))
                    if (loop) delay(3000)
                } while (loop)
                exitApplication()
            }
        }
        setSingletonImageLoaderFactory { ctx ->
            ImageLoader.Builder(ctx)
                .components { add(OkHttpNetworkFetcherFactory(callFactory = { app.container.http })) }
                .memoryCache { MemoryCache.Builder().maxSizeBytes(64L shl 20).build() }
                .diskCache { DiskCache.Builder().directory(app.cacheDir.resolve("img").toOkioPath()).maxSizeBytes(96L shl 20).build() }
                .build()
        }
        Box(Modifier.fillMaxSize()) {
            main.Content(full.on, ::toggleFullscreen, first)
            player?.let { PlayerHost(window, it, full.on, ::toggleFullscreen) }
        }
    }
}

/** One picture per size, so Windows doesn't shrink a big one for the title bar. Made by scripts/make_desktop_icon.py. */
private val windowIcons by lazy {
    listOf(16, 20, 24, 32, 40, 48, 64, 128, 256).map { javax.imageio.ImageIO.read(BingePilotApp::class.java.getResource("/icon/$it.png")) }
}
