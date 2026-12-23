package app.bingepilot.mobile

import android.content.Context
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.bingepilot.AppContainer
import app.bingepilot.data.Languages

/** What only the phone app remembers; everything else is in the shared Prefs. */
class PhoneMemo(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("phone", Context.MODE_PRIVATE)
    /** The library last open in the Libraries tab. */
    var lastLibrary: String?
        get() = sp.getString("lastLibrary", null)
        set(v) = sp.edit().putString("lastLibrary", v).apply()
    /** The player's gestures were shown. */
    var gesturesSeen: Boolean
        get() = sp.getBoolean("gesturesSeen", false)
        set(v) = sp.edit().putBoolean("gesturesSeen", v).apply()
    /** Whether the picture fills the screen, chosen by hand; null: as [fills] says. Apart for films [wider] than the screen. */
    fun fill(wider: Boolean): Boolean? = (if (wider) "fillWide" else "fillTall").let { if (sp.contains(it)) sp.getBoolean(it, false) else null }
    fun setFill(wider: Boolean, on: Boolean) = sp.edit().putBoolean(if (wider) "fillWide" else "fillTall", on).apply()
    /** Downloads may use mobile data too. */
    var mobileData: Boolean
        get() = sp.getBoolean("mobileData", false)
        set(v) = sp.edit().putBoolean("mobileData", v).apply()
    /** Offline mode of a show: how many of its next episodes are on the phone. */
    var keepCount: Int
        get() = sp.getInt("keepCount", 5)
        set(v) = sp.edit().putInt("keepCount", v).apply()
    var downloadsPaused: Boolean
        get() = sp.getBoolean("downloadsPaused", false)
        set(v) = sp.edit().putBoolean("downloadsPaused", v).apply()
    /** Asked once to show the downloads' progress as a notification. */
    var notifyAsked: Boolean
        get() = sp.getBoolean("notifyAsked", false)
        set(v) = sp.edit().putBoolean("notifyAsked", v).apply()
    var started: Boolean
        get() = sp.getBoolean("started", false)
        set(v) = sp.edit().putBoolean("started", v).apply()
}

/**
 * Until chosen by hand: a [film] (width / height) wider than the [screen] fills it, when that cuts only a little of its
 * sides. One less wide stays whole: filling would cut heads, and subtitles that are part of the picture.
 */
fun fills(film: Float, screen: Float) = film > screen && screen / film >= 0.85f

@Composable fun rememberMemo(): PhoneMemo { val c = LocalContext.current; return remember { PhoneMemo(c) } }

/**
 * A phone's own values for settings that a TV's sound system decides: it always decodes the audio itself, to stereo,
 * so the server never converts it. On the first run also: the phone's language, no theme music (it is in a pocket),
 * and night mode among the player's options.
 */
fun phoneDefaults(context: Context, app: AppContainer) {
    val memo = PhoneMemo(context)
    app.roams = true
    app.prefs.speakers = 2
    app.prefs.audioMode = "pcm"
    if (memo.started) return
    memo.started = true
    app.prefs.themeMusic = false
    app.prefs.nightOption = true
    if (app.activeConnection() == null) {
        val system = Resources.getSystem().configuration.locales
        (0 until system.size()).firstNotNullOfOrNull { i -> Languages.all.firstOrNull { it.tag == system[i].toLanguageTag().substringBefore('-') } }
            ?.let { app.prefs.language = it.code }
    }
}
