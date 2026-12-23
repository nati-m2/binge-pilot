package app.bingepilot.player

import android.media.MediaMetadataRetriever
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Seek previews made on the device, for files the server has no preview images for.
 * One small frame at a time (nearest keyframe), straight from the file on the server.
 * A second decoder runs beside playback, so the player only uses this up to 1080p.
 */
class DeviceFrames(private val url: String, private val headers: Map<String, String>) {
    private var mmr: MediaMetadataRetriever? = null
    private val lock = Mutex()
    @Volatile private var closed = false

    /** Frame near [ms], or null (no keyframe there, network error, closed). */
    suspend fun frame(ms: Long): ImageBitmap? = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                if (closed) return@withContext null
                val r = mmr ?: MediaMetadataRetriever().also {
                    // A file on the device is opened by its path
                    if (url.startsWith("file:")) it.setDataSource(android.net.Uri.parse(url).path) else it.setDataSource(url, headers)
                    mmr = it
                }
                r.getScaledFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, W, H)?.asImageBitmap()
            } catch (_: Exception) {
                null
            } finally {
                if (closed) drop()
            }
        }
    }

    /** Frees the retriever now, or right after the frame being made. */
    fun release() {
        closed = true
        if (lock.tryLock()) {
            try { drop() } finally { lock.unlock() }
        }
    }

    private fun drop() {
        val r = mmr ?: return
        mmr = null
        Thread({ runCatching { r.release() } }, "frames-release").start()
    }

    private companion object {
        const val W = 320
        const val H = 180
    }
}
