package app.bingepilot.desktop

import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.bingepilot.LocalContextApp
import app.bingepilot.app
import app.bingepilot.ui.Accents
import app.bingepilot.ui.BingePilotTheme
import app.bingepilot.ui.LoadingView
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.LocalServer
import app.bingepilot.ui.Nav
import app.bingepilot.ui.Pal
import app.bingepilot.ui.Screen
import app.bingepilot.ui.UpdateHost
import app.bingepilot.ui.screens.*

/** Every screen but the player, as the TV app's MainActivity shows them. */
class MainActivity : ComponentActivity() {
    private var generation by mutableIntStateOf(0)
    /** Another language or accent: all of it is drawn again, from the first screen. */
    override fun recreate() { applyPrefs(); generation++ }
    internal fun applyPrefs() {
        Strings.use(app.prefs.language)
        Accents.current = Accents.byId(app.prefs.accent)
    }

    /** [first]: for tests; else the TV's own choice. */
    @Composable
    fun Content(fullscreen: Boolean, toggleFullscreen: () -> Unit, first: Screen? = null, onNav: (Nav) -> Unit = {}) = key(generation) {
        TvFrame(this) {
            var start by remember { mutableStateOf(first) }
            LaunchedEffect(Unit) { if (start == null) start = Boot.decide(app) }
            val nav = start?.let { s -> remember { Nav(s).also(onNav) } }
            Box(Modifier.fillMaxSize().background(Pal.Bg).remoteKeys { nav?.pop() ?: false }) {
                if (nav == null) LoadingView() else AppNav(nav)
                // In the margin every page leaves beside its content
                FullscreenButton(fullscreen, toggleFullscreen, Modifier.align(AbsoluteAlignment.TopRight).padding(top = 26.dp, end = 10.dp))
            }
        }
    }
}

/** The TV's screen is 960x540 dp whatever its pixels: the window is scaled to the same, with more room on one side when its shape differs. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun TvFrame(activity: ComponentActivity, content: @Composable () -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val scale = minOf(constraints.maxWidth / 960f, constraints.maxHeight / 540f).coerceAtLeast(0.5f)
    CompositionLocalProvider(
        LocalContext provides activity, LocalLifecycleOwner provides activity, LocalDensity provides Density(scale, 1f),
        LocalLayoutDirection provides if (Strings.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr, LocalBringIntoViewSpec provides TvScroll,
    ) { BingePilotTheme(content) }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private val WhenNeeded = object : BringIntoViewSpec {}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun AppNav(nav: Nav) {
    val app = LocalContextApp()
    // Theme belongs to a show and its episodes; anything else silences it
    LaunchedEffect(nav.current) {
        val c = nav.current
        if (c !is Screen.Show && c !is Screen.Detail) app.theme.stop()
    }
    CompositionLocalProvider(LocalNav provides nav, LocalServer provides app.server) {
        when (val s = nav.current) {
            is Screen.Welcome -> WelcomeScreen(s.firstRun)
            Screen.Login -> LoginScreen()
            Screen.Servers -> ServersScreen()
            Screen.Jellyfin -> JellyfinScreen()
            Screen.Home -> HomeScreen()
            is Screen.Library -> LibraryScreen(s.section)
            // As on the episode page: scroll only when needed, or opening it hides the title and the Home button
            is Screen.Show -> CompositionLocalProvider(LocalBringIntoViewSpec provides WhenNeeded) { ShowScreen(s.id) }
            is Screen.Detail -> DetailScreen(s.id)
            Screen.Settings -> SettingsScreen()
            Screen.Watchlist -> WatchlistScreen()
            Screen.Search -> SearchScreen()
            is Screen.Profiles -> ProfilesScreen(s.fromMenu)
            is Screen.Libraries -> LibrariesScreen(s.firstRun)
            is Screen.Person -> PersonScreen(s)
        }
        if (nav.current != Screen.Login) UpdateHost()
    }
}

/** Four corners: pointing out, or in while the window is full screen. For the mouse; the keyboard has F11. */
@Composable
fun FullscreenButton(on: Boolean, toggle: () -> Unit, modifier: Modifier) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    Canvas(modifier.size(28.dp).clip(RoundedCornerShape(6.dp)).background(if (hovered) Pal.Accent else Color.Transparent)
        .focusProperties { canFocus = false }.semantics { contentDescription = if (on) "Exit full screen" else "Full screen" }
        .clickable(source, null, onClick = toggle).padding(7.dp)) {
        val arm = size.width * 0.36f
        val color = if (hovered) Pal.OnAccent else Pal.Text
        for (x in 0..1) for (y in 0..1) {
            val edge = Offset(size.width * x, size.height * y)
            val inner = Offset(if (x == 0) arm else size.width - arm, if (y == 0) arm else size.height - arm)
            val corner = if (on) inner else edge
            val end = if (on) edge else inner
            drawLine(color, corner, Offset(end.x, corner.y), 1.5.dp.toPx())
            drawLine(color, corner, Offset(corner.x, end.y), 1.5.dp.toPx())
        }
    }
}
