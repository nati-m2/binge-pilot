package app.bingepilot.ui

import android.app.Activity
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import kotlin.math.exp
import kotlin.math.sin

/** Nothing to silence: the player never clicks here. */
fun Activity.muteUiSounds() {}
/** Read from Prefs at each key. */
@Suppress("UNUSED_PARAMETER")
fun Activity.setUiSounds(on: Boolean) {}

/** Windows has no focus sound: a short soft tick, made here. */
object Tick {
    private fun clip(hz: Double): Clip? = runCatching {
        val rate = 44100
        val data = ByteArray(rate / 40 * 2)
        for (i in 0 until data.size / 2) {
            val v = (sin(2 * Math.PI * hz * i / rate) * exp(-i / 160.0) * 2600).toInt()
            data[2 * i] = v.toByte(); data[2 * i + 1] = (v shr 8).toByte()
        }
        AudioSystem.getClip().apply { open(AudioFormat(rate.toFloat(), 16, 1, true, false), data, 0, data.size) }
    }.getOrNull()
    private val move by lazy { clip(1500.0) }
    private val press by lazy { clip(1000.0) }
    fun move() = play(move)
    fun press() = play(press)
    private fun play(c: Clip?) { c?.run { stop(); framePosition = 0; start() } }
}
