package app.bingepilot.desktop.player

import android.content.SharedPreferences
import com.sun.jna.Native
import java.awt.Canvas
import java.awt.Graphics
import javax.swing.SwingUtilities

/**
 * The native window mpv draws into, and its one mpv for as long as the player is open: each item gets a new
 * [MpvPlayback] on top of it. Work asked for before the window exists waits for it.
 */
class VideoSurface(private val prefs: SharedPreferences) : AutoCloseable {
    private var mpv: MpvEngine? = null
    private var failed: String? = null
    private var closed = false
    private val waiting = mutableListOf<(MpvEngine) -> Unit>()
    /** The engine of the playing item. */
    var listener: ((MpvEvent) -> Unit)? = null
        set(v) { field = v; failed?.let { f -> SwingUtilities.invokeLater { if (listener === v) v?.invoke(MpvEvent.Failed(f)) } } }

    val canvas: Canvas = object : Canvas() {
        init { background = java.awt.Color.BLACK; isFocusable = false }
        override fun addNotify() {
            super.addNotify()
            SwingUtilities.invokeLater { if (isDisplayable) start(Native.getComponentID(this)) }
        }
        override fun paint(g: Graphics) {} // mpv owns every pixel
    }

    private fun start(hwnd: Long) {
        if (mpv != null || closed) return
        val m = try { MpvEngine(hwnd) { e -> listener?.invoke(e) } } catch (e: Throwable) {
            android.util.Log.w("BingePilot", "mpv: $e")
            failed = e.toString(); listener?.invoke(MpvEvent.Failed(e.toString())); return
        }
        mpv = m
        m.volume(volume)
        waiting.forEach { it(m) }; waiting.clear()
    }

    fun use(work: (MpvEngine) -> Unit) { if (!closed) mpv?.let(work) ?: run { waiting += work } }
    val stats: Map<String, String> get() = mpv?.stats.orEmpty()

    /** Percent, as it was left last time; not full the first time. Saved on closing, not at every step of the wheel. */
    private val saved = prefs.getInt(VOLUME, 70).coerceIn(0, 100)
    internal var volume = saved; private set
    fun changeVolume(d: Int): Int { volume = (volume + d).coerceIn(0, 100); use { it.volume(volume) }; return volume }

    override fun close() { 
        if (closed) return
        closed = true; waiting.clear(); mpv?.release(); mpv = null
        if (volume != saved) prefs.edit().putInt(VOLUME, volume).apply()
    }

    private companion object { const val VOLUME = "pcVolume" }
}
