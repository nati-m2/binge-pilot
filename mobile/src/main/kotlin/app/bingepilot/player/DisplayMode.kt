package app.bingepilot.player

import android.app.Activity
import android.view.Display

/** A phone's screen picks its own rate; there is no HDMI mode to switch. */
@Suppress("UNUSED_PARAMETER", "RedundantSuspendModifier")
object DisplayMode {
    suspend fun match(activity: Activity, fps: Double?, timeoutMs: Long = 0) {}
    fun target(activity: Activity, fps: Double?): Display.Mode? = null
    fun reset(activity: Activity) {}
}
