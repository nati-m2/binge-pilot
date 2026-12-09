package app.bingepilot.player

import android.content.Context
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaFormat
import android.util.Log
import app.bingepilot.core.Item
import app.bingepilot.core.MediaServer
import app.bingepilot.core.SpeechSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Subtitle sync by speech: the server converts the item's audio (Opus with every channel, about 21x
 * real time), we decode it as it arrives and listen to the dialogue channel only (the center of 5.1),
 * keeping one value per 10ms ([SpeechSync.Detector]); then the subtitle's line times are aligned to it. Memory: the stream goes to a cache file, never to the heap.
 */
object SubSync {
    private const val TAG = "SubSync"
    /** FFmpeg's MPEG-TS muxer starts timestamps 1.4s in; the item starts at 0. */
    private const val TS_START_US = 1_400_000L

    /**
     * Listens to the whole item: first from [fromMs] to the end (where the viewer is), then from the
     * start up to [fromMs]. [onUpdate] gets the speech map (+1 / -1 / 0 not heard yet, 10ms frames)
     * every [UPDATE_EVERY_MIN] minutes of audio and at the end of each pass, plus how much was heard.
     * [onHeard]: how much was heard so far, every few seconds of audio (for the progress shown).
     */
    suspend fun listen(context: Context, server: MediaServer, item: Item, durationMs: Long, fromMs: Long,
                       onHeard: suspend (heardMs: Long) -> Unit = {},
                       onUpdate: suspend (map: FloatArray, heardMs: Long, final: Boolean) -> Unit) = withContext(Dispatchers.IO) {
        // Audio left behind when the app was stopped mid-sync (100MB+ each); none is in use before a sync
        context.cacheDir.listFiles { f -> f.name.startsWith("sync") && f.name.endsWith(".ts") }?.forEach { it.delete() }
        val map = FloatArray((durationMs / SpeechSync.FRAME_MS).toInt())
        val start = (fromMs / 1000 * 1000).coerceIn(0, durationMs)
        var heard = 0L
        for ((a, b) in listOf(start to durationMs, 0L to start)) {
            if (b - a < 10_000) continue
            pass(context, server, item, a, b, map, { got -> onHeard(heard + got) }) { got -> onUpdate(map, heard + got, false) }
            heard += b - a
            onUpdate(map, heard, true) // this pass's speech labels are final now
        }
    }

    /** Stays false once the device could not open the surround stream: mono from then on. */
    @Volatile private var monoOnly = false

    private suspend fun pass(context: Context, server: MediaServer, item: Item, fromMs: Long, toMs: Long,
                             map: FloatArray, onHeard: suspend (Long) -> Unit, onChunk: suspend (Long) -> Unit) {
        val surround = !monoOnly
        try {
            pass(context, server, item, fromMs, toMs, map, surround, onHeard, onChunk)
        } catch (e: NoAudio) {
            if (!surround) throw e
            Log.w(TAG, "surround audio not playable here (${e.message}), mono from now on")
            monoOnly = true
            pass(context, server, item, fromMs, toMs, map, false, onHeard, onChunk)
        }
    }

    /** The stream's audio could not be opened or decoded before any sound came out. */
    private class NoAudio(msg: String) : Exception(msg)

    private suspend fun pass(context: Context, server: MediaServer, item: Item, fromMs: Long, toMs: Long,
                             map: FloatArray, surround: Boolean, onHeard: suspend (Long) -> Unit, onChunk: suspend (Long) -> Unit) {
        val session = "sync-" + java.util.UUID.randomUUID().toString().take(8)
        val src = server.speechAudio(item, session, fromMs, surround) ?: error("server offers no audio for sync")
        val file = File.createTempFile("sync", ".ts", context.cacheDir)
        val feed = GrowingFile(file, src.url, src.headers)
        try {
            decode(context, feed, (toMs - fromMs) * 1000, onHeard) { det ->
                // This pass's frames into the map, judged against its own loudness
                val sp = det.speech()
                val at = (fromMs / SpeechSync.FRAME_MS).toInt()
                for (x in sp.indices) { val y = at + x; if (y < map.size) map[y] = if (sp[x] > 0f) 1f else -1f }
                onChunk(sp.size.toLong() * SpeechSync.FRAME_MS)
            }
        } finally {
            feed.close()
            file.delete()
            withContext(NonCancellable) { runCatching { server.stopStream(session) } }
        }
    }

    const val UPDATE_EVERY_MIN = 2

    /**
     * The channel the dialogue is in: the front center, by the channel mask when the decoder gives one
     * (Android lists channels in mask-bit order), else by the usual 5.1/7.1 order. -1: mix them.
     */
    private fun dialogue(fmt: MediaFormat, channels: Int, mime: String): Int {
        if (channels < 3) return -1
        // Opus/Vorbis 5.1: the mask is no proof. Through Media3's extractor the decoder reports 0xfc (Android
        // order) yet still puts out Vorbis order (the LFE test found the center at 1, 2026-12-09)
        if (channels == 6 && (mime.contains("opus") || mime.contains("vorbis"))) return UNSURE
        val mask = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_MASK)) fmt.getInteger(MediaFormat.KEY_CHANNEL_MASK) else 0
        val fc = android.media.AudioFormat.CHANNEL_OUT_FRONT_CENTER
        if (mask != 0) return if (mask and fc != 0) Integer.bitCount(mask and (fc - 1)) else -1
        // No mask: Android's own order (FL FR FC LFE ...) for 5.1 and 7.1. Opus/Vorbis may come in their
        // own order (FL FC FR SL SR LFE) instead: [OrderProbe] tells them apart
        return when {
            channels < 6 -> -1
            channels == 6 && (mime.contains("opus") || mime.contains("vorbis")) -> UNSURE
            else -> 2
        }
    }

    /** [dialogue]: the order is not known yet; mix meanwhile. */
    private const val UNSURE = -2

    /**
     * 5.1 in an unknown order: the LFE channel carries almost nothing above 120Hz. It is channel 3 in
     * Android's order (center 2) and channel 5 in Vorbis order (center 1). Decides after 10s of sound.
     */
    private class OrderProbe(private val channels: Int) {
        private val low = DoubleArray(channels); private val high = DoubleArray(channels)
        private val last = IntArray(channels)
        private var loud = 0L

        /** The center channel once known, else -1. */
        fun feed(pcm: ShortArray, frames: Int): Int {
            for (k in 0 until frames) {
                var any = false
                for (ch in 0 until channels) {
                    val x = pcm[k * channels + ch].toInt()
                    val d = (x - last[ch]).toDouble(); last[ch] = x
                    low[ch] += x.toDouble() * x; high[ch] += d * d
                    if (x > 300 || x < -300) any = true
                }
                if (any) loud++
            }
            if (loud < 480_000) return -1 // ~10s at 48kHz
            // Share of change between samples: tiny for the LFE (bass only)
            fun ratio(ch: Int) = high[ch] / (low[ch] + 1.0)
            return if (ratio(5) < ratio(3)) 1 else 2
        }
    }

    private suspend fun decode(context: Context, feed: GrowingFile, limitUs: Long, onHeard: suspend (Long) -> Unit,
                               onChunk: suspend (SpeechSync.Detector) -> Unit) {
        // Android's MediaExtractor read none of the Matroska stream until it had all of it (the progress
        // stayed at 0% for minutes, 2026-12-09); Media3's starts on the first cluster
        val ex = androidx.media3.inspector.MediaExtractorCompat(context)
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(feed)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            } ?: throw NoAudio("no audio track")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            // Every channel, not a stereo mix: the dialogue is heard alone in the center
            fmt.setInteger("max-output-channel-count", 8)
            fmt.setInteger("aac-max-output-channel_count", 8)
            val c = try {
                MediaCodec.createDecoderByType(mime).also { it.configure(fmt, null, null, 0); it.start() }
            } catch (e: Exception) { throw NoAudio("$mime: $e") }
            codec = c
            var det: SpeechSync.Detector? = null
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pick = dialogue(fmt, channels, mime)
            var order: OrderProbe? = null
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var base = -1L // timestamp of the item's 0
            var fed = 0L // samples given to the detector
            var inputDone = false
            val info = MediaCodec.BufferInfo()
            var shorts = ShortArray(0)
            var nextCheck = UPDATE_EVERY_MIN
            var nextHeard = 0L // seconds of audio
            while (true) {
                currentCoroutineContext().ensureActive()
                // Fill every free input at once; only the output side may wait, and only briefly
                while (!inputDone) {
                    val i = c.dequeueInputBuffer(0)
                    if (i < 0) break
                    run {
                        val n = ex.readSampleData(c.getInputBuffer(i)!!, 0)
                        val t = ex.sampleTime
                        if (base < 0 && t >= 0) base = if (t >= TS_START_US) TS_START_US else 0L
                        if (n < 0 || t - base > limitUs) {
                            c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true
                        } else {
                            c.queueInputBuffer(i, 0, n, t, 0); ex.advance()
                        }
                    }
                }
                val o = c.dequeueOutputBuffer(info, if (inputDone) 10_000 else 1_000)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        channels = c.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        rate = c.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val out = c.outputFormat
                        pick = dialogue(out, channels, mime)
                        // Opus/Vorbis 5.1 with no mask: the order is told by where the LFE channel is
                        order = if (pick == UNSURE) OrderProbe(channels) else null
                        val mask = if (out.containsKey(MediaFormat.KEY_CHANNEL_MASK)) out.getInteger(MediaFormat.KEY_CHANNEL_MASK) else 0
                        Log.i(TAG, "$mime out: ${channels}ch ${rate}Hz mask=0x${Integer.toHexString(mask)}, listening to " +
                            if (pick == UNSURE) "a mix until the order is known" else if (pick < 0) "a mix" else "channel $pick")
                    }
                    o >= 0 -> {
                        if (info.size > 0) {
                            val d = det ?: SpeechSync.Detector(rate).also { det = it }
                            // Silence before the first sample, so frame k is the item's k*10ms
                            if (fed == 0L) {
                                val lead = ((info.presentationTimeUs - base).coerceAtLeast(0) * rate / 1_000_000).toInt()
                                if (lead > 0) { d.feed(ShortArray(lead)); fed += lead }
                            }
                            val buf = c.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                            val total = buf.remaining()
                            if (shorts.size < total) shorts = ShortArray(total)
                            buf.get(shorts, 0, total)
                            val n = total / channels
                            order?.let { p ->
                                val fc = p.feed(shorts, n)
                                if (fc >= 0) { pick = fc; order = null; Log.i(TAG, "channel order from the LFE: listening to channel $fc") }
                            }
                            if (channels > 1) {
                                if (pick >= 0 && order == null) for (k in 0 until n) shorts[k] = shorts[k * channels + pick]
                                // Stereo or unknown: the middle, where the dialogue sits
                                else for (k in 0 until n) { var sum = 0; for (ch in 0 until channels) sum += shorts[k * channels + ch]; shorts[k] = (sum / channels).toShort() }
                            }
                            d.feed(shorts, n); fed += n
                            val secs = fed / rate
                            // The speech map is checked every few minutes; the progress shown moves sooner
                            if (secs >= nextHeard) { nextHeard = secs + 10; onHeard(secs * 1000) }
                            val mins = (secs / 60).toInt()
                            if (mins >= nextCheck) { nextCheck = mins + UPDATE_EVERY_MIN; onChunk(d) }
                        }
                        c.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
            Log.i(TAG, "decoded ${fed / rate}s at ${rate}Hz x$channels")
            det?.let { onChunk(it) }
        } finally {
            runCatching { codec?.stop() }; codec?.release()
            ex.release()
        }
    }

    /**
     * The HTTP stream written to [file] by a background thread; reads wait until their bytes have
     * arrived, so the extractor can work while the server is still converting.
     */
    private class GrowingFile(private val file: File, url: String, headers: Map<String, String>) : MediaDataSource() {
        private val lock = Object()
        private var written = 0L
        private var done = false
        @Volatile private var closed = false
        private val reader = RandomAccessFile(file, "r")
        private val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            connectTimeout = 10_000; readTimeout = 30_000
        }
        private val pump = thread(name = "sync-download") {
            try {
                conn.inputStream.use { input ->
                    file.outputStream().use { out ->
                        val b = ByteArray(64 * 1024)
                        while (!closed) {
                            val n = input.read(b); if (n < 0) break
                            out.write(b, 0, n)
                            synchronized(lock) { written += n; lock.notifyAll() }
                        }
                    }
                }
            } catch (e: Exception) {
                if (!closed) Log.w(TAG, "download: $e")
            } finally {
                synchronized(lock) { done = true; lock.notifyAll() }
            }
        }

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            val have = synchronized(lock) {
                while (written <= position && !done && !closed) lock.wait(500)
                written
            }
            if (have <= position) return -1
            synchronized(reader) {
                reader.seek(position)
                return reader.read(buffer, offset, minOf(size.toLong(), have - position).toInt())
            }
        }

        override fun getSize() = -1L

        override fun close() {
            if (closed) return
            closed = true
            runCatching { conn.disconnect() }
            synchronized(lock) { lock.notifyAll() }
            pump.join(2000)
            runCatching { reader.close() }
        }
    }
}
