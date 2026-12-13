package app.bingepilot.player

import app.bingepilot.core.SpeechMeter
import app.bingepilot.desktop.player.LibMpv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A few windows of the film's sound, read from the server, as speech levels for the audio referee (the TV
 * app's reads with MediaExtractor). Here a second libmpv, with no picture and no sound device, decodes each
 * window to 16 kHz mono PCM in a file (ao=pcm, as fast as it can).
 */
class ServerAudio {
    /** Levels per [SpeechMeter.FRAME_MS] (NaN outside [windows]); null: mpv could not read the file. mpv seeks in MPEG-TS too. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun levels(url: String, windows: List<LongRange>, mpegTs: Boolean, durationMs: Long, timeoutMs: Long = 90_000): FloatArray? =
        withContext(Dispatchers.IO) { withTimeoutOrNull(timeoutMs) { runInterruptible { read(url, windows) } } }

    private fun read(url: String, windows: List<LongRange>): FloatArray? {
        val lib = runCatching { LibMpv.instance }.getOrNull() ?: return null
        val meter = SpeechMeter()
        for (w in windows) {
            val pcm = File.createTempFile("bp-judge", ".raw")
            try {
                if (!window(lib, url, w, pcm)) continue
                val bytes = pcm.readBytes()
                if (bytes.isEmpty()) continue
                meter.feed(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN), w.first * 1000, 1, RATE, float = false)
            } finally { pcm.delete() }
        }
        return meter.levels().takeIf { meter.frames > 0 }
    }

    /** One window into [out]; false: mpv failed or did not finish in time. */
    private fun window(lib: LibMpv, url: String, w: LongRange, out: File): Boolean {
        val h = lib.mpv_create() ?: return false
        try {
            mapOf(
                "config" to "no", "terminal" to "no", "ytdl" to "no", "idle" to "no",
                "vid" to "no", "sid" to "no", "vo" to "null", "audio-display" to "no",
                "ao" to "pcm", "ao-pcm-file" to out.absolutePath, "ao-pcm-waveheader" to "no",
                "audio-format" to "s16", "audio-channels" to "mono", "audio-samplerate" to RATE.toString(),
                "untimed" to "yes", "hr-seek" to "yes",
                "start" to seconds(w.first), "end" to seconds(w.last),
            ).forEach { (k, v) -> lib.mpv_set_option_string(h, k, v) }
            if (lib.mpv_initialize(h) < 0) return false
            lib.mpv_command_async(h, 0, arrayOf("loadfile", url))
            val until = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < until) {
                if (Thread.interrupted()) throw InterruptedException()
                // struct mpv_event { int id; int error; uint64 reply; void *data; }
                val e = lib.mpv_wait_event(h, 0.5)
                when (e.getInt(0)) {
                    SHUTDOWN -> return false
                    // struct mpv_event_end_file { int reason; ... }: 0 the end (here, "end"), 4 an error
                    END_FILE -> return e.getPointer(16)?.getInt(0) == 0
                }
            }
            return false
        } finally {
            lib.mpv_terminate_destroy(h)
        }
    }

    private fun seconds(ms: Long) = String.format(java.util.Locale.ROOT, "%.3f", ms / 1000.0)

    private companion object {
        const val RATE = 16_000
        const val SHUTDOWN = 1
        const val END_FILE = 7
    }
}
