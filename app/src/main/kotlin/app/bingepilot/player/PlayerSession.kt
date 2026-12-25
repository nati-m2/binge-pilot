package app.bingepilot.player

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import app.bingepilot.AppContainer
import app.bingepilot.app
import app.bingepilot.core.AudioRoute
import app.bingepilot.core.Item
import app.bingepilot.core.MediaServer
import app.bingepilot.core.MediaVersion
import kotlinx.coroutines.CoroutineScope

/**
 * What the player's parts share, one per player window: the item playing, its engine, the screen state.
 * [PlayerController] owns the lifecycle (start, switch, leave); the parts ([PlayerTracks] and the others)
 * read and change this instead of reaching into it.
 */
class PlayerSession(private val activity: ComponentActivity, val ui: PlayerUi) {
    lateinit var server: MediaServer
    var engine: PlaybackEngine? = null
    var item: Item? = null
    var part: MediaVersion? = null
    var route: AudioRoute = AudioRoute.DecodePcm

    val sub = SubState()

    /** The subtitle autopilot; [onPilotMark]: a try's mark changed (SubPilot's page follows it). */
    val pilot by lazy { SubPilot(server, app.store, app.translator, ServerAudio(), upload = { app.prefs.subUpload }).also { it.onMark = { onPilotMark() } } }
    var onPilotMark: () -> Unit = {}

    /** Closes the side panel, focus back on its button (set by the controller). */
    var closePanel: () -> Unit = {}
    /** Redraws the delay bar if it is open (set by the controller). */
    var refreshDelay: () -> Unit = {}
    /** Redraws the subtitles window if it is open, keeping the focused row (set by the controller). */
    var refreshSubs: () -> Unit = {}

    val ctx: Context get() = activity
    val scope: CoroutineScope get() = activity.lifecycleScope
    val app: AppContainer get() = activity.app

    /** On the UI thread after the current work; [runOnUi]: now if already on it. */
    fun post(r: () -> Unit) { activity.window.decorView.post(r) }
    fun postDelayed(ms: Long, r: () -> Unit) { activity.window.decorView.postDelayed(r, ms) }
    fun runOnUi(r: () -> Unit) = activity.runOnUiThread(r)

    fun str(id: Int): String = activity.getString(id)
    fun str(id: Int, vararg args: Any): String = activity.getString(id, *args)
}

/** Subtitle work shared by sync, SubPilot and the subtitles window. */
class SubState {
    /** The subtitle's own file while a shifted copy of it is shown (engines without sections). */
    var shiftedFrom: String? = null
    /** The translated file in the engine, and its language, to name its track. */
    var mtUrl: String? = null
    var mtLang = ""
    /** A download or an English sync is running: the window and SubPilot wait. */
    var busy = false
    /** SubPilot is running (its job is [SubSync.syncJob]): the window stays usable, and a choice there stops it. */
    var pilotBusy = false
    /** Files whose timing was checked against the film (auto sync, English sync, a checked human one). */
    val checked = mutableSetOf<String>()
}

/**
 * runCatching that lets cancellation through. A cancelled switch or restart that swallowed
 * it went on to start a second player that was never released.
 */
internal inline fun <T> attempt(block: () -> T): T? = try {
    block()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Exception) {
    android.util.Log.w("BingePilot", "player call failed: $e")
    null
}
