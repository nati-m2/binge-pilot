package app.bingepilot.media

import app.bingepilot.core.StreamSource
import app.bingepilot.desktop.player.MpvEngine
import app.bingepilot.desktop.player.MpvEvent
import javax.swing.Timer
import kotlin.math.cbrt

/** Show theme song while browsing a show, in an mpv of its own with no picture. */
class ThemeMusic {
    private var player: MpvEngine? = null
    private var volume = 0.03f
    var currentKey: String? = null
        private set

    fun play(showKey: String, url: String, volume: Float) {
        if (currentKey == showKey) return
        stop()
        currentKey = showKey
        this.volume = volume
        runCatching {
            var p: MpvEngine? = null
            p = MpvEngine(null) { if ((it == MpvEvent.Ended || it is MpvEvent.Failed) && player === p) stop() }
            player = p
            p.set("volume", percent(volume))
            p.open(StreamSource(url), 0, "Binge Pilot")
        }.onFailure { android.util.Log.w("BingePilot", "theme start failed: $it"); stop() }
    }

    /** Short fade, then release. */
    fun stop() {
        currentKey = null
        val p = player ?: return
        player = null
        val from = volume
        var v = from
        Timer(60, null).apply {
            addActionListener {
                v -= from / 6
                if (v > from / 100) p.set("volume", percent(v)) else { stop(); p.release(wait = false) }
            }
            start()
        }
    }

    /** Android's gain is linear; mpv's volume is its cube root. */
    private fun percent(gain: Float) = "%.1f".format(java.util.Locale.ROOT, 100 * cbrt(gain))
}
