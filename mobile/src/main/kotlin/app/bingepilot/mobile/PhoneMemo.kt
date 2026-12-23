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
    var started: Boolean
        get() = sp.getBoolean("started", false)
        set(v) = sp.edit().putBoolean("started", v).apply()
}

@Composable fun rememberMemo(): PhoneMemo { val c = LocalContext.current; return remember { PhoneMemo(c) } }

/**
 * A phone's own values for settings that a TV's sound system decides: it always decodes the audio itself, to stereo,
 * so the server never converts it. On the first run also: the phone's language, no theme music (it is in a pocket),
 * and night mode among the player's options.
 */
fun phoneDefaults(context: Context, app: AppContainer) {
    val memo = PhoneMemo(context)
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
