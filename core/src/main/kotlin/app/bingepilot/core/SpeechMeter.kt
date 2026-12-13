package app.bingepilot.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln

/**
 * Loudness of the speech band (about 250–3500 Hz) per [FRAME_MS] of film time, from the PCM the player
 * decodes (the audio referee, SPEC 1). Fed on the playback thread; [levels] is read from any thread.
 */
class SpeechMeter {
    private var sum = FloatArray(0)
    private var count = IntArray(0)
    // One-pole filters, kept across buffers of one continuous stream
    private var hpPrevIn = 0f
    private var hpPrevOut = 0f
    private var lp = 0f
    private var nextUs = Long.MIN_VALUE
    private var rate = 0

    /** Frames that have a level. */
    @Volatile var frames = 0
        private set

    /**
     * 16-bit or float PCM, interleaved [channels], at [sampleRate]; [timeUs] is the film time of the first
     * sample. The buffer's position is not moved.
     */
    @Synchronized fun feed(buffer: ByteBuffer, timeUs: Long, channels: Int, sampleRate: Int, float: Boolean) {
        if (channels <= 0 || sampleRate <= 0) return
        val b = buffer.duplicate().order(ByteOrder.nativeOrder())
        val bytes = if (float) 4 else 2
        val n = b.remaining() / (bytes * channels)
        if (n == 0) return
        // A jump (seek) or a new format starts the filters again
        if (sampleRate != rate || kotlin.math.abs(timeUs - nextUs) > 50_000) { hpPrevIn = 0f; hpPrevOut = 0f; lp = 0f; rate = sampleRate }
        val hpA = (1 / (1 + 2 * PI * 250 / sampleRate)).toFloat()
        val lpA = (1 - exp(-2 * PI * 3500 / sampleRate)).toFloat()
        val usPerSample = 1_000_000.0 / sampleRate
        var frame = -1
        var acc = 0f
        var cnt = 0
        for (i in 0 until n) {
            var mono = 0f
            for (c in 0 until channels) mono += if (float) b.float else b.short / 32768f
            mono /= channels
            val hp = hpA * (hpPrevOut + mono - hpPrevIn)
            hpPrevIn = mono; hpPrevOut = hp
            lp += lpA * (hp - lp)
            val f = ((timeUs + i * usPerSample) / 1000 / FRAME_MS).toInt()
            if (f != frame) { if (frame >= 0 && cnt > 0) put(frame, acc, cnt); frame = f; acc = 0f; cnt = 0 }
            // Every 4th sample is enough for a level
            if (i % 4 == 0) { acc += lp * lp; cnt++ }
        }
        if (frame >= 0 && cnt > 0) put(frame, acc, cnt)
        nextUs = timeUs + (n * usPerSample).toLong()
    }

    private fun put(frame: Int, acc: Float, cnt: Int) {
        if (frame < 0 || frame > MAX_FRAMES) return
        if (frame >= sum.size) {
            val size = maxOf(frame + 1, sum.size * 2, 1024)
            sum = sum.copyOf(size); count = count.copyOf(size)
        }
        if (count[frame] == 0) frames++
        sum[frame] += acc; count[frame] += cnt
    }

    /** Log level per frame; NaN where nothing was heard. */
    @Synchronized fun levels(): FloatArray = FloatArray(sum.size) { i ->
        if (count[i] == 0) Float.NaN else ln(1e-9f + sum[i] / count[i])
    }

    companion object {
        const val FRAME_MS = 100
        /** 6 hours. */
        const val MAX_FRAMES = 6 * 3600 * 10
    }
}
