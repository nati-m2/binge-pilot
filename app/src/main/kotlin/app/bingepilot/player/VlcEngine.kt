package app.bingepilot.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout
import app.bingepilot.BuildConfig
import app.bingepilot.core.StreamSource
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import kotlin.math.abs

/**
 * libVLC behind [PlaybackEngine]. LibVLC lives only as long as this engine:
 * created per item, fully released on exit so browsing memory stays low.
 */
class VlcEngine(
    ctx: Context,
    private val host: FrameLayout,
    config: EngineConfig,
    private val onEvent: (EngineEvent) -> Unit,
) : PlaybackEngine {
    private var lib: LibVLC? = LibVLC(ctx, arrayListOf(
        "--network-caching=1500",
        "--audio-time-stretch",
        if (config.passthrough) "--spdif" else "--no-spdif",
        "--sub-text-scale=${config.subScale}",
        if (config.verbose) "-vv" else "-v",
    ) + subOptions(config.subStyle))
    private var mp: MediaPlayer? = MediaPlayer(lib)
    private val layout = VLCVideoLayout(ctx)
    private val main = Handler(Looper.getMainLooper())
    // Some demuxers refuse time seeks (MPEG-TS over HTTP: "SET_TIME failed"); then seek by position.
    private var timeSeek = true
    private var pendingStart = 0L
    private var knownLength = 0L
    private var check: Runnable? = null
    // Position seek in flight: where we want to be and the time we asked the position for.
    private class Probe(val target: Long, val aim: Long, val tries: Int, val at: Long, val from: Long, val prev: Pair<Long, Long>?)
    private var probe: Probe? = null
    // Learned time->position skew of this file (TS bytes are not linear in time).
    private var skew = 1.0

    init {
        host.addView(layout, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // SurfaceView (not texture) keeps the HDR path. Views first, so AWindow follows the surface
        // through an HDMI mode switch; attaching after it left play() waiting forever.
        mp?.attachViews(layout, null, true, false)
        mp?.setEventListener { e ->
            val p = mp ?: return@setEventListener
            when (e.type) {
                MediaPlayer.Event.TimeChanged -> {
                    probe?.let { landed(it, p) }
                    if (probe == null) onEvent(EngineEvent.Time(p.time)) // hide in-between landings
                }
                MediaPlayer.Event.Buffering -> if (probe == null) onEvent(EngineEvent.Buffering(e.buffering < 100f))
                MediaPlayer.Event.LengthChanged -> onEvent(EngineEvent.Length(p.length))
                MediaPlayer.Event.Playing -> { onEvent(EngineEvent.Playing); checkStart() }
                MediaPlayer.Event.Paused -> onEvent(EngineEvent.Paused)
                MediaPlayer.Event.EndReached -> onEvent(EngineEvent.Ended)
                MediaPlayer.Event.EncounteredError -> onEvent(EngineEvent.Error)
            }
        }
    }

    override fun open(source: StreamSource, startMs: Long, durationMs: Long) {
        knownLength = durationMs
        val p = mp ?: return
        val media = Media(lib, Uri.parse(source.url))
        media.setHWDecoderEnabled(true, false)
        source.headers.forEach { (k, v) -> media.addOption(":http-$k=$v") }
        pendingStart = if (startMs > 0) startMs else 0L
        if (pendingStart > 0) media.addOption(":start-time=${startMs / 1000.0}")
        p.media = media
        media.release()
    }

    override fun play() { mp?.play() }
    override fun pause() { mp?.pause() }
    override val isPlaying get() = mp?.isPlaying == true
    override val timeMs get() = mp?.time ?: 0L
    override val lengthMs get() = mp?.length?.takeIf { it > 0 } ?: knownLength
    override fun seek(ms: Long) {
        val p = mp ?: return
        probe = null
        if (!timeSeek) return seekByPosition(ms)
        p.setTime(ms)
        later(TIME_CHECK_MS) { q ->
            // Still far from the target: the demuxer ignored it. Switch to position seeks for this item.
            if (abs(q.time - ms) > MISS_MS + TIME_CHECK_MS + 1_000) { timeSeek = false; seekByPosition(ms) }
        }
    }

    /**
     * Position seek (bytes for TS). The first time report after it tells where we landed; the next aim
     * interpolates between the last two landings. Stops when close, or when keyframes allow no better.
     */
    private fun seekByPosition(target: Long, aim: Long = (target * skew).toLong(), tries: Int = 0, prev: Pair<Long, Long>? = null) {
        val p = mp ?: return
        val len = p.length.takeIf { it > 0 } ?: knownLength.takeIf { it > 0 } ?: return
        if (BuildConfig.DEBUG) Log.d(TAG, "position seek target=$target aim=$aim try=$tries")
        p.position = (aim.toFloat() / len).coerceIn(0f, 0.999f)
        onEvent(EngineEvent.Buffering(true)) // corrections run under the spinner
        probe = Probe(target, aim, tries, SystemClock.uptimeMillis(), p.time, prev)
        later(PROBE_TIMEOUT_MS) { probe = null; onEvent(EngineEvent.Buffering(false)) }
    }

    private fun landed(pr: Probe, p: MediaPlayer) {
        if (SystemClock.uptimeMillis() - pr.at < PROBE_SETTLE_MS) return
        if (abs(p.time - pr.from) < MISS_MS && abs(pr.target - pr.from) > MISS_MS) return // stale, pre-seek
        probe = null
        val t = p.time.takeIf { it > 0 } ?: return
        skew = pr.aim.toDouble() / t
        val err = pr.target - t
        val prevErr = pr.prev?.let { abs(pr.target - it.second) }
        if (BuildConfig.DEBUG) Log.d(TAG, "position landed=$t err=$err skew=$skew")
        // Close enough, out of tries, or no better than last time (keyframe spacing): stay here.
        if (abs(err) <= MISS_MS || pr.tries >= MAX_TRIES || (prevErr != null && abs(err) >= prevErr - 500)) {
            onEvent(EngineEvent.Buffering(false))
            return
        }
        val slope = pr.prev?.let { (a0, t0) -> if (t != t0) (pr.aim - a0).toDouble() / (t - t0) else null }
            ?.takeIf { it in 0.5..2.0 } ?: skew
        seekByPosition(pr.target, (pr.aim + err * slope).toLong(), pr.tries + 1, pr.aim to t)
    }

    /** `:start-time` fails the same way as time seeks; fall back once playback starts. */
    private fun checkStart() {
        val start = pendingStart.takeIf { it > 0 } ?: return
        pendingStart = 0L
        later(TIME_CHECK_MS) { q ->
            if (q.time < start - MISS_MS) { timeSeek = false; seekByPosition(start) }
        }
    }

    private fun later(delay: Long, block: (MediaPlayer) -> Unit) {
        check?.let(main::removeCallbacks)
        check = Runnable { mp?.let(block) }.also { main.postDelayed(it, delay) }
    }
    override fun stop() { mp?.stop() }

    override val audioTracks get() = mp?.audioTracks?.filter { it.id >= 0 }?.map { EngineTrack(it.id, it.name, infoOf(it.name)) }.orEmpty()
    override val subtitleTracks get() = mp?.spuTracks?.filter { it.id >= 0 }?.map { EngineTrack(it.id, it.name, infoOf(it.name)) }.orEmpty()

    /** libVLC 3 gives names only, like "Track 2 - [English]": the bracket is the language's English name. */
    private fun infoOf(name: String?): app.bingepilot.core.TrackInfo {
        val lang = name?.let { Regex("""\[([^\]]+)]\s*$""").find(it)?.groupValues?.get(1) }?.let { languageCodes[it.lowercase()] }
        return app.bingepilot.core.TrackInfo(language = lang)
    }

    private val languageCodes by lazy {
        java.util.Locale.getAvailableLocales().associate { it.getDisplayLanguage(java.util.Locale.ENGLISH).lowercase() to it.language }
    }
    override val audioTrack get() = mp?.audioTrack ?: PlaybackEngine.NONE
    override val subtitleTrack get() = mp?.spuTrack ?: PlaybackEngine.NONE
    override fun selectAudio(id: Int) { mp?.setAudioTrack(id) }
    override fun selectSubtitle(id: Int) { mp?.setSpuTrack(id) } // -1 is VLC's "disable" too
    override fun addSubtitle(url: String, select: Boolean, codec: String?, keep: Set<String>?) { mp?.addSlave(IMedia.Slave.Type.Subtitle, Uri.parse(url), select) }
    override fun setSubtitleDelay(ms: Long) { mp?.setSpuDelay(ms * 1000) } // microseconds

    override fun stats(): EngineStats? {
        val m = mp?.media ?: return null
        val s = m.stats
        m.release()
        return s?.let { EngineStats(it.inputBitrate * 8000f / 1000f, it.displayedPictures, it.lostPictures) }
    }

    /** Detach now, stop/release on a worker: stop() can block on the vout. */
    override fun release() {
        val p = mp; val l = lib
        mp = null; lib = null
        check?.let(main::removeCallbacks)
        if (p != null) {
            p.setEventListener(null)
            p.detachViews()
        }
        host.removeView(layout)
        if (p != null || l != null) Thread({
            runCatching { p?.stop() }
            runCatching { p?.release() }
            runCatching { l?.release() }
        }, "vlc-release").start()
    }

    private companion object {
        const val TAG = "VlcEngine"
        const val TIME_CHECK_MS = 1_500L
        const val PROBE_SETTLE_MS = 200L
        const val PROBE_TIMEOUT_MS = 4_000L
        const val MAX_TRIES = 4
        const val MISS_MS = 2_500L
    }
}

/** freetype options for the subtitle look (family names resolve through Android's fonts.xml). */
private fun subOptions(s: SubStyle): List<String> = listOf(
    "--freetype-font=${s.font.family}",
    "--freetype-color=${s.color.rgb}",
) + when (s.edge) {
    SubEdge.Outline -> listOf("--freetype-outline-thickness=4", "--freetype-shadow-opacity=0")
    SubEdge.Shadow -> listOf("--freetype-outline-thickness=0", "--freetype-shadow-opacity=200")
    SubEdge.Box -> listOf("--freetype-outline-thickness=0", "--freetype-shadow-opacity=0",
        "--freetype-background-opacity=176", "--freetype-background-color=0")
}
