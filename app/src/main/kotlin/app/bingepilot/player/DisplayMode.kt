package app.bingepilot.player

import android.app.Activity
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs

/** Switch refresh rate to the video's frame rate (same resolution). */
object DisplayMode {
    /**
     * Requests the best mode and suspends until the display reports it (HDMI re-sync),
     * so the player surface is created after the switch, not during it.
     */
    suspend fun match(activity: Activity, fps: Double?, timeoutMs: Long = 4000) {
        val best = target(activity, fps) ?: return
        val display = activity.display ?: return

        val dm = activity.getSystemService(DisplayManager::class.java)
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val listener = object : DisplayManager.DisplayListener {
                    override fun onDisplayAdded(id: Int) {}
                    override fun onDisplayRemoved(id: Int) {}
                    override fun onDisplayChanged(id: Int) {
                        if (id == display.displayId && display.mode.modeId == best.modeId && cont.isActive) {
                            dm.unregisterDisplayListener(this)
                            cont.resume(Unit)
                        }
                    }
                }
                dm.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
                cont.invokeOnCancellation { dm.unregisterDisplayListener(listener) }
                val lp = activity.window.attributes
                lp.preferredDisplayModeId = best.modeId
                activity.window.attributes = lp
            }
        }
        // TV/AVR needs a moment after HDMI re-sync before audio is accepted
        kotlinx.coroutines.delay(500)
    }

    /** The mode to switch to for [fps], or null when the current one fits (or none does). */
    fun target(activity: Activity, fps: Double?): Display.Mode? {
        if (fps == null || fps <= 0) return null
        val current = activity.display?.mode ?: return null
        val best = activity.display!!.supportedModes.filter {
            it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
        }.minByOrNull { score(it, fps) } ?: return null
        return best.takeIf { score(it, fps) <= 0.05 && it.modeId != current.modeId }
    }

    fun reset(activity: Activity) {
        val lp = activity.window.attributes
        if (lp.preferredDisplayModeId != 0) { lp.preferredDisplayModeId = 0; activity.window.attributes = lp }
    }

    // Exact rate first, then an integer multiple (e.g. 24 -> 48)
    private fun score(m: Display.Mode, fps: Double): Double {
        val r = m.refreshRate.toDouble()
        val exact = abs(r - fps)
        val multiple = (r / fps).let { abs(it - Math.round(it)) * fps } + 0.01
        return minOf(exact, multiple)
    }
}
