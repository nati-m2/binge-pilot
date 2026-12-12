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
import app.bingepilot.desktop.screens.HomeScreen
import app.bingepilot.desktop.screens.LoginScreen
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory

sealed interface Screen {
    data object Login : Screen
    data object Home : Screen
}

fun main() = application {
    val app = remember { Container() }
    val state = rememberWindowState(width = 1600.dp, height = 900.dp)
    // Screenshots and tests: -Dbp.fullscreen=false keeps a plain window
    if (System.getProperty("bp.fullscreen") == "true") state.placement = WindowPlacement.Fullscreen
    Window(onCloseRequest = ::exitApplication, state = state, title = "Binge Pilot") {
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
            var screen by remember { mutableStateOf<Screen>(if (app.config.accountToken != null) Screen.Home else Screen.Login) }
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
                when (screen) {
                    Screen.Login -> LoginScreen(app) { screen = Screen.Home }
                    Screen.Home -> HomeScreen(app) { app.signOut(); screen = Screen.Login }
                }
            }
        }
    }
}
