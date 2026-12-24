package app.bingepilot.player

import android.app.PictureInPictureParams
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Rational
import android.view.OrientationEventListener
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import app.bingepilot.BuildConfig
import app.bingepilot.MainActivity
import app.bingepilot.R
import app.bingepilot.app
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.data.Locales
import app.bingepilot.mobile.LocalContextScope
import app.bingepilot.mobile.PhoneMemo
import app.bingepilot.mobile.PhoneTheme
import app.bingepilot.mobile.PlayerPage
import app.bingepilot.mobile.PlayerWindow
import app.bingepilot.mobile.fills
import app.bingepilot.offline.Offline
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.LocalServer
import app.bingepilot.ui.Nav
import app.bingepilot.ui.Screen
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The phone's player window: [PlayerController] plays, as on the TV, and [PlayerPage] has the screen and the touch.
 * Here is what a phone adds: turning, the small window over other apps, other apps' sound, headset buttons.
 */
class PlayerActivity : ComponentActivity(), PlayerWindow {
    val player = PlayerController(this, 0f)
    val ui get() = player.ui
    private lateinit var host: VideoHost
    private val audio by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
    private var session: MediaSession? = null

    override var full by mutableStateOf(false); private set
    override var small by mutableStateOf(false); private set
    override var canShrink by mutableStateOf(false); private set
    private var lying by mutableStateOf(false)

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Locales.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        volumeControlStream = AudioManager.STREAM_MUSIC
        canShrink = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        lying = resources.configuration.let { it.screenWidthDp > it.screenHeightDp }
        val s = app.server
        val key = intent.getStringExtra(EXTRA_KEY)
        if (s == null || key == null) { finish(); return }
        host = VideoHost(this) { app.prefs.subScale }
        player.stayInSubs = true
        player.attach(s, host)
        setContent {
            PhoneTheme {
                val nav = remember { MainActivity.openPages() ?: Nav(Screen.Home) }
                val scope = rememberCoroutineScope()
                CompositionLocalProvider(LocalServer provides s, LocalNav provides nav, LocalContextScope provides scope) {
                    BackHandler { if (locked) {} else if (ui.panel.value != null) player.closePanel() else player.leave() }
                    PlayerPage(host, player, this)
                }
                // An episode's menu led to another page: it is under the player
                LaunchedEffect(nav) { snapshotFlow { nav.current }.distinctUntilChanged().drop(1).collect { player.leave() } }
                LaunchedEffect(ui.currentKey.value) { ui.currentKey.value.takeIf { it.isNotEmpty() }?.let { Offline.of(this@PlayerActivity).playing = it } }
                val wide = full || lying
                LaunchedEffect(wide) { bars(!wide) }
                LaunchedEffect(full, ui.currentKey.value, ui.durationMs.value) { fit() } // another film, or turned by the button
            }
        }
        listen()
        player.open(key, intent.getLongExtra(EXTRA_OFFSET, 0))
    }

    /** Asked to play something else while this one goes on in its small window. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val key = intent.getStringExtra(EXTRA_KEY) ?: return
        val at = intent.getLongExtra(EXTRA_OFFSET, 0)
        when {
            key != player.wanted?.first -> player.switchTo(Item(key, ItemType.Movie, ""), at)
            ui.error.value -> retry()
            !ui.playing.value -> player.togglePause()
        }
    }

    override fun retry() {
        val (key, at) = player.wanted ?: return
        player.switchTo(Item(key, ItemType.Movie, ""), ui.timeMs.value.takeIf { it > 0 } ?: at)
    }

    // ---- The screen: which way, how bright, awake ----

    private fun bars(show: Boolean) = WindowCompat.getInsetsController(window, window.decorView).run {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (show) show(WindowInsetsCompat.Type.systemBars()) else hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        lying = newConfig.screenWidthDp > newConfig.screenHeightDp
        fit()
    }

    /** The button turned the screen: it stays so until the phone itself is held that way, and then follows it again. */
    private val held by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(deg: Int) {
                if (deg == ORIENTATION_UNKNOWN || locked) return
                val auto = Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
                val upright = deg < 20 || deg > 340 || abs(deg - 180) < 20
                val side = abs(deg - 90) < 20 || abs(deg - 270) < 20
                if (auto && (if (full) side else upright)) { disable(); full = false; requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
            }
        }
    }

    override fun turn(on: Boolean) {
        full = on
        val v = player.item?.version
        // A film shot upright fills an upright screen
        val tall = (v?.height ?: 0) > (v?.width ?: 0)
        requestedOrientation = if (!on) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else if (tall) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        held.enable()
    }

    private var lockedState by mutableStateOf(false)
    private var before = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    override var locked: Boolean
        get() = lockedState
        set(v) {
            if (v == lockedState) return
            lockedState = v
            if (v) { before = requestedOrientation; requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED } else requestedOrientation = before
        }

    private val memo by lazy { PhoneMemo(this) }
    private var fillState by mutableStateOf(false)
    override var fill: Boolean
        get() = fillState
        set(v) {
            if (v == fillState || !(full || lying)) return
            memo.setFill(film() > screen(), v)
            fit()
            ui.toast(getString(if (v) R.string.m_fill else R.string.m_fit), 1500)
        }

    private fun film(): Float { val v = player.item?.version; val w = v?.width ?: 0; val h = v?.height ?: 0; return if (w > 0 && h > 0) w.toFloat() / h else 16f / 9f }
    /** Of the whole screen lying down, also while it still turns. */
    private fun screen(): Float = windowManager.maximumWindowMetrics.bounds
        .let { maxOf(it.width(), it.height()).toFloat() / minOf(it.width(), it.height()).coerceAtLeast(1) }

    /** Upright the picture has a frame of its own; on the whole screen as chosen for films of this shape. */
    private fun fit() {
        fillState = (full || lying) && film().let { f -> memo.fill(f > screen()) ?: fills(f, screen()) }
        if (::host.isInitialized) host.fill = fillState
    }

    override var brightness: Float
        get() = window.attributes.screenBrightness.takeIf { it >= 0 }
            ?: (Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f).coerceIn(0f, 1f)
        set(v) { window.attributes = window.attributes.apply { screenBrightness = v.coerceIn(0.01f, 1f) } }

    override var volume: Float
        get() = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        // Refused while "do not disturb" silences media
        set(v) { runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, (v * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt(), 0) } }

    // ---- Out of the app: the small window ----

    private fun shape(): PictureInPictureParams = PictureInPictureParams.Builder().apply {
        val v = player.item?.version
        val w = v?.width ?: 16; val h = v?.height ?: 9
        // The system refuses anything wider than 2.39:1 or taller than that
        setAspectRatio(if (w <= 0 || h <= 0) Rational(16, 9) else (w.toFloat() / h).coerceIn(0.42f, 2.38f).let { Rational((it * 1000).toInt(), 1000) })
        if (Build.VERSION.SDK_INT >= 31) { setAutoEnterEnabled(ui.playing.value && !lockedState); setSeamlessResizeEnabled(true) }
    }.build()

    override fun shrink() { if (canShrink && !runCatching { enterPictureInPictureMode(shape()) }.getOrDefault(false)) player.leave() }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // From Android 12 on the system does it by itself (setAutoEnterEnabled)
        if (Build.VERSION.SDK_INT < 31 && canShrink && ui.playing.value) runCatching { enterPictureInPictureMode(shape()) }
    }

    private var wasSmall = false
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        small = isInPictureInPictureMode
        if (small) { wasSmall = true; ui.panel.value = null; player.hideOverlay() }
        // Closed with its X, not opened again
        else if (lifecycle.currentState == Lifecycle.State.CREATED) player.leave()
        else player.showOverlay(keepFocus = true)
    }

    override fun onStart() { super.onStart(); player.away = false; Offline.of(this).shown(true) }

    /** Out of sight, also a small window when the screen goes off: nothing goes on playing. */
    override fun onStop() {
        super.onStop()
        Offline.of(this).shown(false)
        // Also what is still opening, and what another app's sound paused: neither starts by itself out of sight
        if (!isChangingConfigurations) { player.away = true; paused = false; player.pause() }
    }

    override fun finish() {
        // Back from a small window of its own, the app's pages are not under this window any more
        if (wasSmall && isTaskRoot && !isInPictureInPictureMode && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        super.finish()
    }

    // ---- With the rest of the phone: other apps' sound, a headset, the system's media buttons ----

    private var paused = false // by another app's sound, to go on after it
    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setOnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> { paused = false; player.pause() }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> { paused = ui.playing.value; player.pause() }
                    AudioManager.AUDIOFOCUS_GAIN -> { if (paused && !ui.playing.value) player.togglePause(); paused = false }
                }
            }.build()
    }

    /** Headphones pulled out: not on with the speaker. */
    private val unplugged = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = player.pause() }
    private var listening = false

    private fun listen() {
        registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        listening = true
        val s = MediaSession(this, "BingePilot").also { session = it }
        s.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { if (!ui.playing.value) player.togglePause() }
            override fun onPause() = player.pause()
            override fun onStop() = player.pause()
            override fun onSeekTo(pos: Long) = player.seekTo(pos)
            override fun onSkipToNext() = player.next()
            override fun onSkipToPrevious() = player.previous()
            override fun onFastForward() = player.seekTo(ui.timeMs.value + 10_000)
            override fun onRewind() = player.seekTo(ui.timeMs.value - 10_000)
        })
        s.isActive = true
        lifecycleScope.launch {
            snapshotFlow { Triple(ui.playing.value, ui.buffering.value, player.nextEp != null) }.distinctUntilChanged().collect { (playing, _, next) ->
                if (playing) audio.requestAudioFocus(focus)
                if (playing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                val can = PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SEEK_TO or
                    PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or (if (next) PlaybackState.ACTION_SKIP_TO_NEXT else 0) or
                    (if (ui.isEpisode.value) PlaybackState.ACTION_SKIP_TO_PREVIOUS else 0)
                s.setPlaybackState(PlaybackState.Builder().setActions(can)
                    .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, ui.timeMs.value, 1f).build())
                if (canShrink) runCatching { setPictureInPictureParams(shape()) }
            }
        }
        lifecycleScope.launch {
            snapshotFlow { ui.currentKey.value to ui.durationMs.value }.distinctUntilChanged().collect { (_, d) ->
                val m = player.item
                s.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, m?.title.orEmpty())
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, m?.showTitle.orEmpty()).putLong(MediaMetadata.METADATA_KEY_DURATION, d).build())
            }
        }
    }

    override fun onDestroy() {
        if (listening) { unregisterReceiver(unplugged); audio.abandonAudioFocusRequest(focus); session?.release(); held.disable(); player.destroy(); Offline.of(this).playing = null }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_KEY = "key"
        private const val EXTRA_OFFSET = "offset"

        fun start(ctx: Context, itemId: String, offsetMs: Long) =
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(EXTRA_KEY, itemId).putExtra(EXTRA_OFFSET, offsetMs))
    }
}
