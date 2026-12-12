package app.bingepilot.desktop.player

import app.bingepilot.core.Marker
import app.bingepilot.core.MarkerType

/** "button", "auto" or "off" for each marker, as in the TV app's settings. */
data class SkipPrefs(val intro: String = "button", val credits: String = "button",
                     val countdownSecs: Int = 5, val early: Boolean = false)

/** The skip button on screen; [left] (1..0) and [secs] only while the auto skip counts down. */
data class SkipButton(val marker: Marker, val left: Float? = null, val secs: Int = 0)

/** The TV player's intro/credits rules (PlayerActivity.checkMarkers), without the UI. One per played item. */
class SkipLogic(private val markers: List<Marker>, private val prefs: SkipPrefs) {
    var button: SkipButton? = null
        private set
    private var done = -1L
    private var cancelled = -1L
    private var countingFor = -1L
    private var countingFrom = 0L

    /** Feeds the position; returns the marker to skip now, when a countdown just ended. */
    fun update(t: Long): Marker? {
        val lead = if (prefs.early) EARLY_MS else 0L
        fun active(type: MarkerType, mode: String) = if (mode == "off") null else
            markers.firstOrNull { it.type == type && t >= it.startMs - lead && t < it.endMs - 1000 }
        val intro = active(MarkerType.Intro, prefs.intro)
        val mk = intro ?: active(MarkerType.Credits, prefs.credits)
        val mode = if (intro != null) prefs.intro else prefs.credits
        if (mk == null || done == mk.startMs) { countingFor = -1; button = null; return null }
        if (mode != "auto" || cancelled == mk.startMs) { button = SkipButton(mk); return null }
        // Counts from the marker itself, so an early button doesn't eat into it
        if (countingFor != mk.startMs) { countingFor = mk.startMs; countingFrom = maxOf(t, mk.startMs) }
        val total = prefs.countdownSecs * 1000L
        val left = (total - (t - countingFrom)).coerceAtMost(total)
        if (left <= 0 && t >= countingFrom) { finish(mk); return mk }
        button = if (total == 0L) SkipButton(mk) else SkipButton(mk, left.toFloat() / total, ((left + 999) / 1000).toInt())
        return null
    }

    /** OK on the button: cancels a running countdown (null), else the marker to skip now. */
    fun press(): Marker? {
        val b = button ?: return null
        if (b.left != null) { cancelled = b.marker.startMs; countingFor = -1; button = SkipButton(b.marker); return null }
        finish(b.marker)
        return b.marker
    }

    private fun finish(mk: Marker) { done = mk.startMs; countingFor = -1; button = null }

    private companion object { const val EARLY_MS = 2000L }
}
