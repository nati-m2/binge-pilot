package app.bingepilot.player

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.bingepilot.core.StreamSource
import app.bingepilot.desktop.player.MpvEngine
import app.bingepilot.desktop.player.MpvEvent
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Seek previews made on this computer, for files the server has no preview images for: a second mpv with no
 * window, paused, which jumps to the nearest keyframe and writes one small picture at a time.
 */
class DeviceFrames(private val url: String, private val headers: Map<String, String>) {
    private var mpv: MpvEngine? = null
    private val ready = Channel<Unit>(Channel.CONFLATED)
    private val lock = Mutex()
    private var closed = false
    private val dir: File by lazy { Files.createTempDirectory("bingepilot-frames").toFile() }
    private var n = 0

    /** Frame near [ms], or null (network error, closed). */
    suspend fun frame(ms: Long): ImageBitmap? = lock.withLock {
        if (closed) return null
        while (ready.tryReceive().isSuccess) Unit
        val m = mpv
        if (m == null) {
            val started = runCatching {
                MpvEngine(null, mapOf("vid" to "auto", "hwdec" to "no", "hr-seek" to "no", "vf" to "scale=$W:-2",
                    "demuxer-max-bytes" to "8MiB", "demuxer-max-back-bytes" to "1MiB", "screenshot-format" to "jpg")) {
                    if (it == MpvEvent.Restarted) ready.trySend(Unit)
                }
            }.getOrNull() ?: return null
            mpv = started
            started.open(StreamSource(url, headers = headers), ms, "Binge Pilot", paused = true, sound = false)
        } else m.command("seek", MpvEngine.seconds(ms), "absolute+keyframes")
        withTimeoutOrNull(4000) { ready.receive() } ?: return null
        val f = File(dir, "${++n}.jpg")
        mpv?.command("screenshot-to-file", f.path, "video") ?: return null
        withContext(Dispatchers.IO) {
            withTimeoutOrNull(1500) {
                var img: ImageBitmap? = null
                while (img == null) {
                    delay(15)
                    // Half-written files don't decode: another look
                    if (f.length() > 0) img = runCatching { org.jetbrains.skia.Image.makeFromEncoded(f.readBytes()).toComposeImageBitmap() }.getOrNull()
                }
                img
            }.also { f.delete() }
        }
    }

    fun release() {
        closed = true
        mpv?.release(wait = false); mpv = null
        if (n > 0) runCatching { dir.deleteRecursively() }
    }

    private companion object { const val W = 320 }
}
