package app.bingepilot.media

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper

/** Show theme song while browsing a show. Plain MediaPlayer: no second player instance. */
class ThemeMusic {
    private var player: MediaPlayer? = null
    private val main = Handler(Looper.getMainLooper())

    /** Rating key of the show whose theme is playing (or loading). */
    var currentKey: String? = null
        private set

    fun play(showKey: String, url: String, volume: Float) {
        if (currentKey == showKey) return
        stop()
        currentKey = showKey
        this.volume = volume
        player = MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            setVolume(volume, volume)
            setOnPreparedListener { android.util.Log.d("BingePilot", "theme prepared"); if (player === it) it.start() }
            setOnCompletionListener { if (player === it) stop() }
            setOnErrorListener { mp, what, extra ->
                android.util.Log.w("BingePilot", "theme error $what/$extra")
                if (player === mp) stop(); true
            }
        }
        // After the assignment: stop() releases [player], which was still null inside apply
        runCatching { player?.apply { setDataSource(url); prepareAsync() } }
            .onFailure { android.util.Log.w("BingePilot", "theme start failed: $it"); stop() }
    }

    /** Short fade, then release. */
    fun stop() {
        val p = player ?: run { currentKey = null; return }
        player = null; currentKey = null
        val start = volume
        var v = start
        val step = object : Runnable {
            override fun run() {
                v -= start / 6
                if (v <= 0f || !runCatching { p.isPlaying }.getOrDefault(false)) { runCatching { p.release() }; return }
                runCatching { p.setVolume(v, v) }
                main.postDelayed(this, 60)
            }
        }
        main.post(step)
    }

    private var volume = 0.03f
}
