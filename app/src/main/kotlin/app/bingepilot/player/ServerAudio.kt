package app.bingepilot.player

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import app.bingepilot.core.SpeechMeter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URL

/**
 * A few windows of the film's sound, read from the server and decoded here (MediaExtractor over HTTP,
 * MediaCodec to PCM), as speech levels for the audio referee. Only when SubPilot is in doubt.
 *
 * MPEG-TS has no index and Android's extractor can't seek in it (an anime episode went back to 0 s each time): there
 * each window is read from its estimated byte offset, and its film time comes from the PES timestamps.
 */
class ServerAudio {
    /**
     * Levels per [SpeechMeter.FRAME_MS] (NaN outside [windows]); null: no audio this device can decode.
     * [mpegTs] for a .ts file, with the film's [durationMs].
     */
    suspend fun levels(url: String, windows: List<LongRange>, mpegTs: Boolean, durationMs: Long, timeoutMs: Long = 90_000): FloatArray? =
        withContext(Dispatchers.IO) {
            withTimeoutOrNull(timeoutMs) { runInterruptible { if (mpegTs) readTs(url, windows, durationMs) else read(url, windows) } }
        }

    private fun log(s: String) = android.util.Log.d("BingePilot", "judge audio: $s")

    /** Files with an index (MKV, MP4): one extractor, a seek per window. */
    private fun read(url: String, windows: List<LongRange>): FloatArray? {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(url)
            val meter = SpeechMeter()
            for (w in windows) {
                if (!selectAudio(ex)) return null
                ex.seekTo(w.first * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                // A file that can't seek would be read from the start: skip that window
                if (ex.sampleTime in 0 until (w.first - 15_000) * 1000) {
                    log("seek to ${w.first / 1000}s landed at ${ex.sampleTime / 1_000_000}s, window skipped"); continue
                }
                if (!decode(ex, w, 0, meter)) return null
            }
            return meter.levels().takeIf { meter.frames > 0 }
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            log("$e"); return null
        } finally { ex.release() }
    }

    /** MPEG-TS: each window from its byte offset; times from the first PES timestamps of the file and the window. */
    private fun readTs(url: String, windows: List<LongRange>, durationMs: Long): FloatArray? {
        try {
            val size = size(url) ?: return null
            val zero = Pes.first(get(url, 0, PROBE), audioOnly = false) ?: return null
            val meter = SpeechMeter()
            for (w in windows) {
                val near = locate(url, size, durationMs, zero, (w.first - 3_000).coerceAtLeast(0)) ?: continue
                val probe = get(url, near, PROBE)
                // The extractor wants a packet start at 0 (the file may not be in steps of 188 from its start)
                val base = near + (Pes.sync(probe) ?: continue)
                val audioPts = Pes.first(probe, audioOnly = true) ?: continue
                // The end is found less exactly (an anime episode lost 15 s of a window): a quarter more
                val end = locate(url, size, durationMs, zero, w.last + 3_000)?.let { it + (it - base) / 4 + PROBE }?.coerceAtMost(size) ?: size
                if (end - base !in PROBE..MAX_WINDOW_BYTES) { log("window ${w.first / 1000}s: ${end - base} bytes, skipped"); continue }
                // The extractor reads a data source across processes in small steps (28 s a window): a temp file is fast
                val file = java.io.File.createTempFile("judge", ".ts")
                val ex = MediaExtractor()
                try {
                    val t0 = System.currentTimeMillis()
                    download(url, base, end, file)
                    log("window ${w.first / 1000}s: ${(end - base) shr 20}MB in ${System.currentTimeMillis() - t0} ms")
                    ex.setDataSource(file.path)
                    if (!selectAudio(ex)) return null
                    // The extractor counts from its own first timestamp: its first audio sample is [audioPts]
                    val first = ex.sampleTime.takeIf { it >= 0 } ?: continue
                    val add = Pes.us(audioPts - zero) - first
                    log("window ${w.first / 1000}s: byte $base, audio at ${Pes.us(audioPts - zero) / 1000} ms, extractor ${first / 1000} ms")
                    if (!decode(ex, w, add, meter)) return null
                } finally { ex.release(); file.delete() }
            }
            return meter.levels().takeIf { meter.frames > 0 }
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            log("$e"); return null
        }
    }

    /**
     * A byte offset a little before [targetMs]: the byte rate is not even (an anime episode: the share of the size
     * for 10:29 landed at 8:12), so it is corrected from the timestamps found there, a few times.
     */
    private fun locate(url: String, size: Long, durationMs: Long, zero: Long, targetMs: Long): Long? {
        var perMs = size / durationMs.toDouble()
        var base = (targetMs * perMs).toLong()
        var last: Pair<Long, Long>? = null
        repeat(6) {
            base = base.coerceIn(0, size - PROBE) / 188 * 188
            val at = Pes.first(get(url, base, PROBE), audioOnly = false)?.let { Pes.us(it - zero) / 1000 } ?: return null
            val off = at - targetMs
            // Up to 2 s before is right
            if (off in -2_000..0) return base
            // The local byte rate, from the last two probes
            last?.let { (b, t) -> if (t != at && b != base) ((base - b) / (at - t).toDouble()).takeIf { it > 0 }?.let { perMs = it } }
            last = base to at
            base -= ((off + 1_000) * perMs).toLong()
        }
        return base
    }

    private fun selectAudio(ex: MediaExtractor): Boolean {
        val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            ?: return false
        ex.selectTrack(track)
        return true
    }

    /** Decodes from where [ex] stands to the end of [w]; sample time + [addUs] is film time. False: no decoder. */
    private fun decode(ex: MediaExtractor, w: LongRange, addUs: Long, meter: SpeechMeter): Boolean {
        val fmt = ex.getTrackFormat(ex.sampleTrackIndex.takeIf { it >= 0 } ?: return true)
        // No decoder (DTS, TrueHD on most devices): no answer
        val c = runCatching { MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!) }.getOrNull() ?: return false
        try {
            c.configure(fmt, null, null, 0); c.start()
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var float = false
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var idle = 0
            var fed = 0
            val t0 = System.currentTimeMillis()
            while (true) {
                if (Thread.interrupted()) throw InterruptedException()
                if (!inputDone) {
                    val i = c.dequeueInputBuffer(2_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(c.getInputBuffer(i)!!, 0)
                        if (n < 0 || ex.sampleTime + addUs > w.last * 1000) {
                            c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true
                        } else { c.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                // Waiting here for each buffer made a window take 35 s
                val o = c.dequeueOutputBuffer(info, if (inputDone) 10_000 else 0)
                // A decoder that never gives back its end: stop after 3 s of nothing
                if (o == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone && ++idle > 300) break
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (o >= 0) {
                    val b = c.getOutputBuffer(o)!!
                    val t = info.presentationTimeUs + addUs
                    if (info.size > 0 && t >= w.first * 1000) {
                        b.position(info.offset); b.limit(info.offset + info.size)
                        meter.feed(b, t, channels, rate, float); fed++
                    }
                    c.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            log("decoded ${w.first / 1000}s..${w.last / 1000}s: $fed buffers in ${System.currentTimeMillis() - t0} ms")
            return true
        } finally {
            runCatching { c.stop() }; runCatching { c.release() }
        }
    }

    /** Timestamps at the start of PES packets in MPEG-TS bytes. */
    private object Pes {
        /** The first PTS (90 kHz) in [bytes]: of any stream, or of audio only (stream ids 0xC0–0xDF, 0xBD). */
        /** Where the first packet starts: five sync bytes 188 apart. */
        fun sync(bytes: ByteArray): Int? = (0 until minOf(188, bytes.size)).firstOrNull { k ->
            (0 until 5).all { n -> k + n * 188 >= bytes.size || bytes[k + n * 188] == SYNC }
        }

        fun first(bytes: ByteArray, audioOnly: Boolean): Long? {
            var i = sync(bytes) ?: return null
            while (i + 188 <= bytes.size) {
                if (bytes[i] == SYNC && bytes[i + 1].toInt() and 0x40 != 0) {
                    val adaptation = (bytes[i + 3].toInt() shr 4) and 3
                    var p = i + 4
                    if (adaptation == 2 || adaptation == 3) p += 1 + (bytes[p].toInt() and 0xFF)
                    if (adaptation != 2 && p + 14 <= i + 188 && bytes[p] == 0.toByte() && bytes[p + 1] == 0.toByte() && bytes[p + 2] == 1.toByte()) {
                        val id = bytes[p + 3].toInt() and 0xFF
                        val audio = id in 0xC0..0xDF || id == 0xBD
                        val video = id in 0xE0..0xEF
                        val hasPts = (bytes[p + 7].toInt() and 0x80) != 0
                        if (hasPts && (audio || (!audioOnly && video))) return pts(bytes, p + 9)
                    }
                }
                i += 188
            }
            return null
        }

        private fun pts(b: ByteArray, p: Int): Long {
            fun u(k: Int) = (b[p + k].toLong() and 0xFF)
            return ((u(0) shr 1) and 0x07 shl 30) or (u(1) shl 22) or ((u(2) shr 1) shl 15) or (u(3) shl 7) or (u(4) shr 1)
        }

        /** 90 kHz ticks (33 bits, wrapping) to microseconds. */
        fun us(ticks: Long): Long = Math.floorMod(ticks, 1L shl 33).let { if (it > 1L shl 32) it - (1L shl 33) else it } * 100 / 9

        private const val SYNC = 0x47.toByte()
    }

    private companion object {
        const val PROBE = 1 shl 20
        const val MAX_WINDOW_BYTES = 96L shl 20

        /** Bytes [from, to) of [url] into [file]. */
        fun download(url: String, from: Long, to: Long, file: java.io.File) {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 10_000; c.readTimeout = 15_000
                c.setRequestProperty("Range", "bytes=$from-${to - 1}")
                if (c.responseCode != 206) throw java.io.IOException("range ${c.responseCode}")
                c.inputStream.use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw InterruptedException()
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
            } finally { c.disconnect() }
        }

        fun size(url: String): Long? {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 10_000; c.readTimeout = 15_000
                c.setRequestProperty("Range", "bytes=0-0")
                return c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
            } finally { c.disconnect() }
        }

        fun get(url: String, at: Long, length: Int): ByteArray {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 10_000; c.readTimeout = 15_000
                c.setRequestProperty("Range", "bytes=$at-${at + length - 1}")
                if (c.responseCode != 206) return ByteArray(0)
                return c.inputStream.use { it.readBytes() }
            } finally { c.disconnect() }
        }
    }
}
