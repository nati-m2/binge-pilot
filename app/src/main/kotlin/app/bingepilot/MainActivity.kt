package app.bingepilot

import app.bingepilot.data.WatchNext
import app.bingepilot.core.SubText
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import app.bingepilot.data.Locales
import app.bingepilot.data.OpusMt
import app.bingepilot.player.PlayerActivity
import app.bingepilot.player.ServerAudio
import app.bingepilot.player.SubPilot
import app.bingepilot.ui.*
import app.bingepilot.ui.screens.*

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Locales.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Debug test hook: --es test_prefs "speakers=2,subScale=80" before anything reads them
        if (BuildConfig.DEBUG) intent.getStringExtra("test_prefs")?.split(',')?.forEach { kv ->
            val (k, v) = kv.split('=', limit = 2).takeIf { it.size == 2 } ?: return@forEach
            app.prefs.debugSet(k.trim(), v.trim())
        }
        // Debug: --es test_mt <file in Android/data/app.bingepilot/files, or "store" for every English kept in
        // store/entext> [--es test_mt_lang he]: translates as SubPilot would, writes <name>.en.srt and
        // <name>.mt-<lang>.srt in that folder (time per file in logcat, tag BP-MT)
        // Debug: --es test_opus_dl <id>: installs that opus model from Android/data/app.bingepilot/files/opus/<id>-*
        // (as a tick in the settings would, checksums included); logcat BP-MT "opus <id> ok" or the error
        if (BuildConfig.DEBUG) intent.getStringExtra("test_opus_dl")?.let { l ->
            lifecycleScope.launch {
                val r = runCatching { app.translator.opus.install(l) }
                android.util.Log.i("BP-MT", "opus $l " + (r.exceptionOrNull()?.message ?: "ok"))
            }
        }
        // Debug: --ei test_threads <n>: cores the translator and the tag step take, until the app is closed
        if (BuildConfig.DEBUG) intent.getIntExtra("test_threads", 0).takeIf { it > 0 }?.let { OpusMt.threads = it }
        // Debug: --es test_judge <item id>: the audio referee on the .srt files in Android/data/app.bingepilot/files/judge
        // (no download); logcat BingePilot "judge ..." lines, then "test_judge <id>: <picked>"
        if (BuildConfig.DEBUG) intent.getStringExtra("test_judge")?.let { id ->
            lifecycleScope.launch {
                // Boot connects first: wait for the server
                var found: app.bingepilot.core.MediaServer? = null
                repeat(60) { if (found == null) { found = runCatching { app.requireServer() }.getOrNull(); if (found == null) kotlinx.coroutines.delay(500) } }
                val server = found ?: return@launch
                val m = server.item(id); val v = m?.version
                val texts = java.io.File(getExternalFilesDir(null), "judge").listFiles { f -> f.name.endsWith(".srt") }.orEmpty()
                    .sortedBy { it.name }.map { it.name to it.readText() }
                val pick = if (m == null || v == null) null
                    else SubPilot(server, app.store, app.translator, ServerAudio()).judgeTexts(m, v, texts)
                android.util.Log.i("BingePilot", "test_judge $id: ${texts.size} files, picked $pick")
            }
        }
        if (BuildConfig.DEBUG) intent.getStringExtra("test_mt")?.let { name ->
            val lang = intent.getStringExtra("test_mt_lang") ?: "he"
            val dir = getExternalFilesDir(null)!!
            val files = if (name == "store") java.io.File(filesDir, "store/entext").listFiles().orEmpty().sortedBy { it.name }
                else listOf(java.io.File(dir, name))
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                for (f in files) {
                    // A kept English starts with its name on the first line
                    val text = f.readText().let { if (name == "store") it.substringAfter('\n') else it }
                    val cues = SubText.parse(text)
                    val base = f.nameWithoutExtension
                    if (name == "store") java.io.File(dir, "$base.en.srt").writeText(SubText.toSrt(cues))
                    // What the translator gets: cue numbers, speaker dash, text
                    java.io.File(dir, "$base.pieces.tsv").writeText(SubText.pieces(cues)
                        .joinToString("") { "${it.cues.joinToString(",")}\t${it.dash}\t${it.text}\n" })
                    val t0 = System.currentTimeMillis()
                    val out = app.translator.translate(cues, lang)
                    java.io.File(dir, "$base.mt-$lang.srt").writeText(SubText.toSrt(out))
                    dir.listFiles()?.forEach { it.setReadable(true, false) } // adb pull on Android 14
                    android.util.Log.i("BP-MT", "$base: ${cues.size} cues in ${System.currentTimeMillis() - t0} ms")
                }
                android.util.Log.i("BP-MT", "done")
            }
        }
        setContent {
            BingePilotTheme {
                var start by remember { mutableStateOf<Screen?>(null) }
                LaunchedEffect(Unit) {
                    // Debug: "am start ... --es screen welcome|login" opens the way in without signing out
                    start = when (intent.getStringExtra("screen").takeIf { BuildConfig.DEBUG }) {
                        "welcome" -> Screen.Welcome(); "login" -> Screen.Login; else -> Boot.decide(app)
                    }
                    // Debug: --es test_detail <item id> opens that item's page
                    if (BuildConfig.DEBUG && !start.signingIn) intent.getStringExtra("test_detail")?.let { start = Screen.Detail(it) }
                    if (BuildConfig.DEBUG && !start.signingIn && intent.getStringExtra("screen") == "settings") start = Screen.Settings
                    // Debug test hook: --es test_play <item id> [--el test_offset <ms>] opens the player once signed in
                    if (BuildConfig.DEBUG && !start.signingIn) intent.getStringExtra("test_play")?.let {
                        PlayerActivity.testFail = intent.getBooleanExtra("test_fail", false)
                        PlayerActivity.start(this@MainActivity, it, intent.getLongExtra("test_offset", 0))
                        intent.removeExtra("test_play")
                    }
                    // From the Play Next row on the TV's home screen
                    if (!start.signingIn) intent.getStringExtra(WatchNext.EXTRA_PLAY)?.let {
                        PlayerActivity.start(this@MainActivity, it, intent.getLongExtra(WatchNext.EXTRA_OFFSET, 0))
                        intent.removeExtra(WatchNext.EXTRA_PLAY)
                    }
                }
                val s = start
                val focus = LocalFocusManager.current
                val audio = remember { getSystemService(AudioManager::class.java) }
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(Pal.Bg)
                    // Click sound first (a focused button consumes OK); arrows last, so screens can take them
                    .onPreviewKeyEvent { e -> clickSound(e, audio) }
                    .onKeyEvent { e -> navSound(e, focus, audio) }) {
                    if (s == null) LoadingView() else AppNav(s)
                }
            }
        }
        if (!app.prefs.uiSounds) muteUiSounds()
    }

    override fun onStop() {
        super.onStop()
        app.theme.stop() // leaving the app or opening the player
    }
}

private fun MainActivity.clickSound(e: KeyEvent, audio: AudioManager): Boolean {
    // repeatCount 0 only: a held OK (long press) repeats KeyDown and would click twice
    if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0 && app.prefs.uiSounds &&
        (e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter)) {
        audio.playSoundEffect(AudioManager.FX_KEY_CLICK, -1f)
    }
    return false
}

/**
 * Compose moves focus without the View system, so no system sounds play.
 * Runs after the screen had the key (onKeyEvent): move focus here and click only when it really moved.
 */
private fun MainActivity.navSound(e: KeyEvent, focus: FocusManager, audio: AudioManager): Boolean {
    if (e.type != KeyEventType.KeyDown || !app.prefs.uiSounds) return false
    val (dir, fx) = when (e.key) {
        Key.DirectionUp -> FocusDirection.Up to AudioManager.FX_FOCUS_NAVIGATION_UP
        Key.DirectionDown -> FocusDirection.Down to AudioManager.FX_FOCUS_NAVIGATION_DOWN
        Key.DirectionLeft -> FocusDirection.Left to AudioManager.FX_FOCUS_NAVIGATION_LEFT
        Key.DirectionRight -> FocusDirection.Right to AudioManager.FX_FOCUS_NAVIGATION_RIGHT
        else -> return false
    }
    // -1f: music volume -3dB; the float overload ignores the system toggle, ours decides
    return if (focus.moveFocus(dir)) { audio.playSoundEffect(fx, -1f); true } else false
}

@Composable
private fun AppNav(start: Screen) {
    val nav = remember { Nav(start) }
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
    val app = LocalContextApp()
    // Theme belongs to a show and its episodes; anything else silences it
    LaunchedEffect(nav.current) {
        val c = nav.current
        if (c !is Screen.Show && c !is Screen.Detail) app.theme.stop()
    }
    // The last screen's focused item is gone: without this, the new screen's first requestFocus took
    // focus but its Surface didn't draw as focused (the Plex sign-in's only button, seen on the Shield)
    val focus = LocalFocusManager.current
    LaunchedEffect(nav.current) { focus.clearFocus(force = true) }
    CompositionLocalProvider(LocalNav provides nav, LocalServer provides app.server) {
        when (val s = nav.current) {
            is Screen.Welcome -> WelcomeScreen(s.firstRun)
            Screen.Login -> LoginScreen()
            Screen.Servers -> ServersScreen()
            Screen.Jellyfin -> JellyfinScreen()
            Screen.Home -> HomeScreen()
            is Screen.Library -> LibraryScreen(s.section)
            is Screen.Show -> ShowScreen(s.id)
            is Screen.Detail -> DetailScreen(s.id)
            Screen.Settings -> SettingsScreen()
            Screen.Watchlist -> WatchlistScreen()
            Screen.Search -> SearchScreen()
            is Screen.Profiles -> ProfilesScreen(s.fromMenu)
            is Screen.Libraries -> LibrariesScreen(s.firstRun)
            is Screen.Person -> PersonScreen(s)
        }
        if (!start.signingIn) UpdateHost()
    }
}

@Composable
fun LocalContextApp(): AppContainer = androidx.compose.ui.platform.LocalContext.current.app
