package app.bingepilot.data

import app.bingepilot.BuildConfig
import app.bingepilot.core.Testers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * The developer tools: switches for those who test the app, in a settings group of their own. Open only on the devices in
 * the developer's list ([Testers]), known by the code that is in every report. Nobody else sees them, or asks about the list: that
 * is done by who presses the version in About [PRESSES] times and says yes, and where they are open each time the app is opened.
 */
class DevTools(private val prefs: Prefs, /** Its own in a test. */ var ask: (String) -> Boolean = { Testers.ask(BuildConfig.REPORT_URL, it) }) {
    private val open = MutableStateFlow(prefs.devTools)
    val isOpen: StateFlow<Boolean> get() = open

    /** This device's, as it is shown. */
    val code: String get() = Testers.shown(prefs.installCode)

    /** The subtitle lines the tagger changed in colour ([MachineTranslator.paint]). */
    var paintTags: Boolean
        get() = prefs.devTools && prefs.devPaintTags
        set(v) { if (prefs.devTools) prefs.devPaintTags = v }

    /** Opens or closes the tools by the list as it is now; null: no answer, and they stay as they were. */
    suspend fun check(): Boolean? {
        val on = withContext(Dispatchers.IO) { runCatching { ask(prefs.installCode) }.getOrNull() } ?: return null
        // Taken out: added again, it starts with every switch off
        if (!on) prefs.devPaintTags = false
        prefs.devTools = on; open.value = on
        return on
    }

    /** The app was opened: where they are open, a device taken out of the list loses them. A TV that just woke may have no network yet. */
    suspend fun recheck(waitMs: Long = 10_000) {
        repeat(3) { n -> if (!open.value || check() != null) return; if (n < 2) delay(waitMs) }
    }

    companion object { const val PRESSES = 7 }
}
