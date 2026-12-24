package app.bingepilot.offline

import app.bingepilot.core.Item
import app.bingepilot.core.MediaServer
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Brings the files, one at a time: a download that stopped goes on from where it was. */
internal class Fetcher(private val off: Offline) {
    private val store get() = off.store
    private val http = off.app.http.newBuilder().readTimeout(30, TimeUnit.SECONDS).build()
    private val kicks = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var current: Pair<String, Job>? = null
    @Volatile var on = false; private set

    fun start() { off.work.launch { for (x in kicks) off.guarded { run() } } }
    fun kick() { kicks.trySend(Unit) }
    fun stop(id: String) { current?.takeIf { it.first == id }?.second?.cancel() }

    /** Another network, another choice about networks, or the player needs this one: what isn't allowed now stops. */
    fun networkChanged() { if (off.paused || off.streaming() || !off.mayLoad()) current?.second?.cancel(); kick() }

    /** The next to bring: offline mode's few first, then what was asked for by hand, a whole show after a film or an episode. */
    private fun next(): Saved? {
        val left = store.saved.value.filter { !it.done && it.error == null && off.mine(it.scope) }
        val many = left.groupingBy { it.item.showId }.eachCount()
        return left.minWithOrNull(compareBy({ it.byHand }, { if (it.item.showId == null) 1 else many[it.item.showId] }, { it.addedAt / 60_000 }, { it.item.parentIndex ?: 0 }, { it.item.index ?: 0 }))
    }

    private suspend fun run() {
        try {
            while (true) {
                val r = next() ?: run { off.halt.value = null; return }
                off.halt.value = when {
                    off.paused -> Halt.Paused
                    !off.hasNetwork() -> Halt.NoServer
                    !off.mayLoad() -> Halt.NoWifi
                    !off.online.value && !off.look() -> Halt.NoServer
                    store.freeBytes() < r.size - store.has(r) + RESERVE -> Halt.NoSpace
                    else -> null
                }
                if (off.halt.value != null || off.streaming()) return
                val s = off.server.live ?: return
                on = true; off.working()
                val job = off.work.launch(Dispatchers.IO) { off.guarded { bring(s, r) } }
                current = r.id to job
                job.join()
                current = null
                off.going.value = null
                // Stopped short, not refused: the loop above says why, or it goes on
                val after = store.find(r.scope, r.id)
                if (after != null && !after.done && after.error == null && off.online.value && !job.isCancelled) delay(3_000)
            }
        } finally { on = false; off.going.value = null; off.working() }
    }

    private suspend fun bring(s: MediaServer, was: Saved) {
        // The file as it is on the server now: it may have been replaced since
        var m: Item? = null
        var tries = 0
        while (true) {
            try { m = s.item(was.id); break } catch (e: IOException) {
                if (!e.isAnswer) { off.lost(); return }
                if (e.isGone) break
                // Starting, or busy: asked again for about a minute, and then when the app looks at its downloads again
                if (++tries > TRIES) { refuse(was, e.answer.toString()); return }
                delay(RETRY_MS shl (tries - 1))
            }
        }
        val v = m?.version
        if (m == null || v == null) { refuse(was, "404"); return }
        val old = was.item.version
        if (v.id != old?.id || v.sizeBytes != old.sizeBytes) store.partOf(was).delete()
        store.change(was.scope, was.id) { it.copy(item = m, size = v.sizeBytes ?: it.size) }
        off.pictures(s, m)
        val url = s.fileUrl(v) ?: run { refuse(was, "404"); return }
        val part = store.partOf(was)
        var failed = 0
        while (true) {
            val at = part.length()
            try { pull(url, part, was.id, v.sizeBytes ?: 0); break }
            catch (e: Refused) { refuse(was, e.code.toString()); return }
            catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (part.length() > at) failed = 0
                if (++failed > 3) { off.lost(); return }
                delay(2_000L * failed)
            }
        }
        store.change(was.scope, was.id) { r ->
            if (part.renameTo(store.fileOf(r))) r.copy(done = true, size = store.fileOf(r).length()) else r.copy(error = "rename")
        }
        // Removed while its last bytes came
        if (store.find(was.scope, was.id) == null) { part.delete(); store.fileOf(was).delete() }
        off.subsReady()
    }

    private fun refuse(r: Saved, why: String) = store.change(r.scope, r.id) { it.copy(error = why) }

    private class Refused(val code: Int) : Exception("HTTP $code")

    private suspend fun pull(url: String, part: File, id: String, expected: Long) = withContext(Dispatchers.IO) {
        val from = part.length()
        if (expected in 1..from) { if (from == expected) return@withContext else part.delete() }
        val start = part.length()
        val call = http.newCall(Request.Builder().url(url).apply { if (start > 0) header("Range", "bytes=$start-") }.build())
        coroutineScope {
            // A read that waits for the network ends at once when the download is stopped
            val watch = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
            try {
                call.execute().use { r ->
                    if (r.code == 416) { part.delete(); throw IOException("nothing from $start") }
                    if (r.code in 400..499 && r.code != 408 && r.code != 429) throw Refused(r.code)
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    val body = r.body ?: throw IOException("empty")
                    val on = r.code == 206
                    val size = if (on) r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: expected else body.contentLength()
                    var got = if (on) start else 0
                    FileOutputStream(part, on).use { out ->
                        val input = body.byteStream()
                        val buf = ByteArray(256 * 1024)
                        var told = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n); got += n
                            if (off.now() - told > 400) { told = off.now(); ensureActive(); off.going.value = Going(id, got, size) }
                        }
                    }
                    if (size > 0 && got != size) throw IOException("$got of $size")
                }
            } finally { watch.cancel() }
        }
    }

    companion object {
        /** Left free on the phone. */
        const val RESERVE = 700L shl 20
        private const val TRIES = 5
        /** The first wait after an error; each one after it is twice as long. */
        internal var RETRY_MS = 2_000L
    }
}
