package app.bingepilot

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.bingepilot.data.Locales
import app.bingepilot.mobile.*
import app.bingepilot.offline.DownloadService
import app.bingepilot.offline.Offline
import app.bingepilot.player.PlayerActivity
import app.bingepilot.ui.Downloads
import app.bingepilot.ui.Nav
import app.bingepilot.ui.Screen
import app.bingepilot.ui.screens.Boot
import app.bingepilot.ui.screens.homeOrWizard
import app.bingepilot.ui.signingIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The phone app's window. The pages are in mobile/; what they show comes from the code shared with the TV app. */
class MainActivity : ComponentActivity() {
    companion object {
        /** The open pages, for a window made again (another language or color) while the app runs. */
        private var pages: Nav? = null
        /** For the player, whose menus lead to them. */
        fun openPages() = pages
    }

    override fun attachBaseContext(newBase: Context) {
        phoneDefaults(newBase, newBase.app)
        Offline.of(newBase) // before the first connection, which goes through it
        super.attachBaseContext(Locales.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        // A tablet turns; a phone browses upright (the player turns by itself)
        if (resources.configuration.smallestScreenWidthDp < 600) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        val kept = pages.takeIf { savedInstanceState != null && app.server != null }
        val debug = BuildConfig.DEBUG
        // Debug, as in the TV app: --es test_prefs "k=v,..."
        if (debug) intent.getStringExtra("test_prefs")?.split(',')?.forEach { kv ->
            val (k, v) = kv.split('=', limit = 2).takeIf { it.size == 2 } ?: return@forEach
            app.prefs.debugSet(k.trim(), v.trim())
        }
        setContent {
            PhoneTheme {
                Box(Modifier.fillMaxSize().background(P.Bg)) {
                    var nav by remember { mutableStateOf(kept) }
                    var away by remember { mutableStateOf(false) }
                    var attempt by remember { mutableIntStateOf(0) }
                    var offline by remember { mutableStateOf(false) }
                    LaunchedEffect(attempt) {
                        if (nav != null) return@LaunchedEffect
                        val start = boot { offline = true }
                        away = start == null
                        if (start == null) return@LaunchedEffect
                        // Debug: --es test_detail <item id>, --es test_play <item id> [--el test_offset <ms>]
                        val page = intent.getStringExtra("test_detail")?.takeIf { debug && !start.signingIn }?.let { Screen.Detail(it) } ?: start
                        nav = Nav(page).also { n -> pages = n; if (page == Screen.Home && (offline || asked(intent))) n.push(Downloads) }
                        if (debug && !start.signingIn) intent.getStringExtra("test_play")?.let {
                            PlayerActivity.start(this@MainActivity, it, intent.getLongExtra("test_offset", 0)); intent.removeExtra("test_play")
                        }
                    }
                    val n = nav
                    when {
                        n != null -> PhoneShell(n)
                        away -> {
                            Away({ attempt++ }, onDownloads = { offline = true; attempt++ })
                            BrandBar(Modifier.padding(top = topBar())) { nav = Nav(Screen.Profiles()).also { pages = it } }
                        }
                        else -> Waiting()
                    }
                }
            }
        }
    }

    /** Where to start; null: there is a server, but it isn't reachable from here (which, unlike on a TV, is an everyday thing). */
    private suspend fun boot(onOffline: () -> Unit): Screen? {
        if (app.activeConnection() == null) return Boot.decide(app)
        val off = Offline.of(this)
        val some = withContext(Dispatchers.IO) { off.hasAny() }
        // With something to watch here nobody waits for a server that may not be there; the search goes on behind it
        val there = if (some) withTimeoutOrNull(2_500) { off.look(force = true) } == true else off.look(force = true)
        if (!there) {
            if (!some) return null
            app.standIn(off.server); onOffline()
            return Screen.Home
        }
        app.ensureProfile()
        return if (!app.prefs.autoProfile) Screen.Profiles() else homeOrWizard(app)
    }

    /** Opened from the downloads' notification. */
    private fun asked(i: Intent) = i.getBooleanExtra(DownloadService.OPEN, false).also { i.removeExtra(DownloadService.OPEN) }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (asked(intent)) pages?.takeIf { app.server != null && !it.current.signingIn }?.toDownloads()
    }

    override fun onStart() { super.onStart(); Offline.of(this).shown(true) }

    override fun onStop() {
        super.onStop()
        Offline.of(this).shown(false)
        app.theme.stop() // leaving the app or opening the player
    }

    override fun onDestroy() {
        if (isFinishing) pages = null
        super.onDestroy()
    }
}

@Composable
fun LocalContextApp(): AppContainer = LocalContext.current.app
