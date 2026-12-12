package app.bingepilot.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.bingepilot.core.Item
import app.bingepilot.desktop.player.PlayerState
import app.bingepilot.desktop.screens.DetailScreen
import app.bingepilot.desktop.screens.HomeScreen
import app.bingepilot.desktop.screens.LoginScreen
import app.bingepilot.desktop.screens.PlayerScreen
import app.bingepilot.desktop.screens.ShowScreen
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory

fun main() = application {
    val app = remember { Container() }
    val state = rememberWindowState(width = 1600.dp, height = 900.dp)
    // Screenshots and tests: -Dbp.fullscreen=false keeps a plain window
    if (System.getProperty("bp.fullscreen") == "true") state.placement = WindowPlacement.Fullscreen
    val nav = remember { Nav(if (app.config.accountToken != null) Screen.Home else Screen.Login) }
    var player by remember { mutableStateOf<PlayerState?>(null) }
    fun fullscreen() {
        state.placement = if (state.placement == WindowPlacement.Fullscreen) WindowPlacement.Floating else WindowPlacement.Fullscreen
    }
    Window(onCloseRequest = { player?.leaveAndWait(); exitApplication() }, state = state, title = "Binge Pilot",
        onPreviewKeyEvent = { e ->
            val p = player
            when {
                // The controls window has the keys; they come here when this one was clicked (its title bar)
                p != null -> p.onKey(e)
                e.type != KeyEventType.KeyDown -> false
                e.key == Key.F11 -> { fullscreen(); true }
                e.key == Key.Escape || e.key == Key.Backspace -> nav.back()
                else -> false
            }
        }) {
        // Test hook: -Dbp.shot=<file.png> -Dbp.shotAfter=<ms> saves the window and quits
        System.getProperty("bp.shot")?.let { path ->
            androidx.compose.runtime.LaunchedEffect(Unit) {
                // -Dbp.shotLoop=true keeps running and refreshes the file every 3s
                val loop = System.getProperty("bp.shotLoop") == "true"
                kotlinx.coroutines.delay(System.getProperty("bp.shotAfter")?.toLong() ?: 8000)
                do {
                    javax.imageio.ImageIO.write(java.awt.Robot().createScreenCapture(window.bounds), "png", java.io.File(path))
                    if (loop) kotlinx.coroutines.delay(3000)
                } while (loop)
                exitApplication()
            }
        }
        setSingletonImageLoaderFactory { ctx ->
            ImageLoader.Builder(ctx)
                .components { add(OkHttpNetworkFetcherFactory(callFactory = { app.http })) }
                .memoryCache { MemoryCache.Builder().maxSizeBytes(64L shl 20).build() }
                .build()
        }
        BpTheme {
            val play = { item: Item, offset: Long ->
                app.server?.let { player = PlayerState(app, it, item.id, offset, ::fullscreen) { player = null } }
                Unit
            }
            val focus = LocalFocusManager.current
            // Arrows move focus like a TV remote; gamepads map to the same keys
            Box(Modifier.fillMaxSize().background(Pal.Bg).onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val dir = when (e.key) {
                    Key.DirectionLeft -> FocusDirection.Left
                    Key.DirectionRight -> FocusDirection.Right
                    Key.DirectionUp -> FocusDirection.Up
                    Key.DirectionDown -> FocusDirection.Down
                    else -> null
                }
                dir != null && focus.moveFocus(dir)
            }) {
                val p = player
                if (p != null) PlayerScreen(app, window, p)
                else when (val screen = nav.current) {
                    Screen.Login -> LoginScreen(app) { nav.replaceAll(Screen.Home) }
                    Screen.Home -> HomeScreen(app, nav::open) { app.signOut(); nav.replaceAll(Screen.Login) }
                    is Screen.Show -> ShowScreen(app, screen.id, nav::open, play)
                    is Screen.Detail -> DetailScreen(app, screen.id, nav::open, play)
                }
            }
        }
    }
}
