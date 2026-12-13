package app.bingepilot.player

import android.app.Activity

/** The TV switches its HDMI rate; on a PC the monitor stays as the user set it. */
@Suppress("UNUSED_PARAMETER", "RedundantSuspendModifier")
object DisplayMode {
    suspend fun match(activity: Activity, fps: Double?, timeoutMs: Long = 0) {}
    fun target(activity: Activity, fps: Double?): Any? = null
    fun reset(activity: Activity) {}
}
