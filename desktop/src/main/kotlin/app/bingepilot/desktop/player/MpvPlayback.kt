package app.bingepilot.desktop.player

import android.content.Context
import android.widget.FrameLayout
import app.bingepilot.core.Bitstream
import app.bingepilot.core.RefSync
import app.bingepilot.core.StreamSource
import app.bingepilot.player.EngineConfig
import app.bingepilot.player.EngineEvent
import app.bingepilot.player.EngineStats
import app.bingepilot.player.EngineTrack
import app.bingepilot.player.PlaybackEngine
import app.bingepilot.player.SubColor
import app.bingepilot.player.SubEdge
import app.bingepilot.player.SubFont
import app.bingepilot.player.SubPilot
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import javax.swing.SwingUtilities
import kotlin.concurrent.thread

/**
 * mpv as the player's engine (the TV's is Media3Engine): one per item. Subtitle files are drawn from copies on this
 * computer, so auto sync can move each line, and Hebrew keeps its punctuation in place.
 */
class MpvPlayback(ctx: Context, host: FrameLayout, private val config: EngineConfig, private val onEvent: (EngineEvent) -> Unit) : PlaybackEngine {
    private val surface = host.surface
    private val temp = File(ctx.cacheDir, "subs").apply { mkdirs() }
    private var source: StreamSource? = null
    private var serverMs = 0L
    private var loaded = false
    private var paused = true
    private var released = false
    private var tracks: List<MpvTrack> = emptyList()
    private var audioId = PlaybackEngine.NONE
    private var subId = PlaybackEngine.NONE
    private var delayMs = 0L
    /** This item was open once: failing to read it now is the connection. */
    private var opened = false
    /** Loading again after a lost connection: the tracks chosen before are chosen again. */
    private var again = false
    /** Where it ended before its end last. */
    private var endedAt = -1L
    /** A subtitle mpv is still loading: turned on when it shows up in the track list, if it is still wanted then. */
    private var awaited: String? = null
    /** The copy on screen until [awaited] is selected: removed only then, so the lines do not blink. */
    private var retiring: String? = null

    /** A side-loaded file. Its id is ours: mpv's changes each time a new copy is drawn. */
    private class Side(val id: Int, val url: String, val ass: Boolean) {
        var text: String? = null
        var loading = false
        /** Unreadable here: mpv gets the address itself. */
        var direct = false
        var breaks: List<Pair<Long, Long>>? = null
        var drawn: String? = null
        /** Changed on the device while it was being read: read again. */
        var stale = false
        /** Lines given from memory (liveSubtitle): a read of the file still under way is older. */
        var memory = false
        /** The temp file mpv draws this side from: removed when another takes its place. */
        var tempFile: String? = null
    }
    private val sides = mutableListOf<Side>()
    private var nextSide = SIDE
    private val side get() = sides.firstOrNull { it.id == subId }

    private val listener: (MpvEvent) -> Unit = { on(it) }
    init { surface.listener = listener }

    private fun mpv(work: (MpvEngine) -> Unit) { if (!released) surface.use { if (!released) work(it) } }

    override var timeMs = 0L; private set
    override var lengthMs = 0L; private set
    override val isPlaying get() = !paused

    override fun open(source: StreamSource, startMs: Long, durationMs: Long) {
        opened = false; again = false; endedAt = -1
        load(source, startMs, durationMs)
    }

    override fun reopen(source: StreamSource?) {
        val s = source ?: this.source ?: return
        again = opened
        load(s, timeMs, serverMs)
    }

    private fun load(source: StreamSource, startMs: Long, durationMs: Long) {
        this.source = source
        loaded = false; timeMs = startMs
        tracks = emptyList(); awaited = null; retiring = null
        // A server conversion knows only the part it made so far
        lengthMs = if (source.converted) durationMs else 0
        serverMs = durationMs
        mpv { m ->
            look(m)
            m.set("audio-spdif", if (config.passthrough) config.bitstreams.mapNotNull { SPDIF[it] }.joinToString(",") else "")
            m.open(source, startMs, "Binge Pilot", paused)
            m.subtitleDelay(delayMs) // a retry opens again with the same engine
        }
    }

    /** Text size and place as on the TV: 5.33% of the height at 100, 8% above the bottom. */
    private fun look(m: MpvEngine) {
        val st = config.subStyle
        m.set("sub-scale", (config.subScale / 100.0).toString())
        m.set("sub-font-size", "44")
        m.set("sub-margin-y", "58")
        m.set("sub-font", when (st.font) { SubFont.Sans -> "Arial"; SubFont.Condensed -> "Arial Narrow"; SubFont.Serif -> "Times New Roman" })
        m.set("sub-color", when (st.color) { SubColor.White -> "#FFFFFF"; SubColor.Yellow -> "#FFE14D" })
        m.set("sub-border-style", if (st.edge == SubEdge.Box) "background-box" else "outline-and-shadow")
        m.set("sub-border-size", if (st.edge == SubEdge.Outline) "2" else "0")
        m.set("sub-shadow-offset", when (st.edge) { SubEdge.Shadow -> "3"; SubEdge.Box -> "4"; else -> "0" })
        m.set("sub-back-color", if (st.edge == SubEdge.Box) "#B3000000" else "#E6000000")
    }

    override fun play() { paused = false; mpv { it.pause(false) } }
    override fun pause() { paused = true; mpv { it.pause(true) } }
    override fun seek(ms: Long) { timeMs = ms; mpv { it.seek(ms) } }
    override fun stop() = mpv { it.stop() }

    private fun on(e: MpvEvent) {
        if (released) return
        when (e) {
            is MpvEvent.Time -> if (loaded) { timeMs = e.ms; onEvent(EngineEvent.Time(e.ms)) }
            is MpvEvent.Length -> if (e.ms > 0 && source?.converted == false) {
                // A container that doesn't say its length: mpv counts what it read so far
                val ms = if (e.ms < serverMs * 9 / 10) serverMs else e.ms
                if (ms != lengthMs) { lengthMs = ms; onEvent(EngineEvent.Length(ms)) }
            }
            is MpvEvent.Buffering -> if (loaded) onEvent(EngineEvent.Buffering(e.on))
            is MpvEvent.Paused -> if (loaded) { paused = e.on; onEvent(if (e.on) EngineEvent.Paused else EngineEvent.Playing) }
            is MpvEvent.Tracks -> {
                tracks = e.list
                // Copies drawn earlier
                val keep = sides.mapNotNull { it.drawn }.toSet() + listOfNotNull(retiring)
                mpv { m -> e.list.filter { it.url != null && it.url !in keep }.forEach { m.removeSubtitle(it.id) } }
                e.list.firstOrNull { it.url != null && it.url == awaited }?.let { t ->
                    awaited = null; mpv { it.subtitle(t.id) }
                    retiring?.let { retiring = null; drop(it) }
                }
            }
            MpvEvent.Loaded -> {
                loaded = true; opened = true
                if (!again) audioId = tracks.firstOrNull { it.type == "audio" && it.selected }?.id ?: PlaybackEngine.NONE
                else {
                    if (audioId != PlaybackEngine.NONE) mpv { it.audio(audioId) }
                    if (side == null && subId != PlaybackEngine.NONE) mpv { it.subtitle(subId) }
                }
                side?.let(::draw)
                onEvent(if (paused) EngineEvent.Buffering(false) else EngineEvent.Playing)
            }
            MpvEvent.Restarted -> {}
            MpvEvent.Ended -> {
                loaded = false
                onEvent(ended(timeMs, lengthMs, endedAt))
                endedAt = timeMs
            }
            is MpvEvent.Failed -> {
                loaded = false
                android.util.Log.w("BingePilot", "mpv: ${e.reason}")
                onEvent(if (e.unread && opened) EngineEvent.Lost else EngineEvent.Error)
            }
        }
    }

    // ---- Tracks ----

    private fun list(type: String) = tracks.filter { it.type == type && it.url == null }
        .map { EngineTrack(it.id, listOfNotNull(it.info.language, it.info.codec).joinToString(" ").ifEmpty { "#${it.id}" }, it.info) }

    override val audioTracks get() = list("audio")
    override val subtitleTracks get() = list("sub") + sides.map { EngineTrack(it.id, it.url.substringBefore('?').substringAfterLast('/')) }
    override val audioTrack get() = audioId
    override val subtitleTrack get() = subId
    override fun selectAudio(id: Int) { audioId = id; mpv { it.audio(id) } }

    override fun selectSubtitle(id: Int) {
        subId = id
        awaited = null
        retiring?.let { retiring = null; drop(it) }
        val s = side
        if (s != null) draw(s) else mpv { it.subtitle(id.takeIf { id != PlaybackEngine.NONE }) }
    }

    override fun addSubtitle(url: String, select: Boolean, codec: String?, keep: Set<String>?) {
        if (keep != null) sides.removeAll { it.url !in keep && it.url != url }
        val s = sides.firstOrNull { it.url == url } ?: Side(nextSide++, url, codec?.lowercase() in setOf("ass", "ssa")).also { sides += it }
        if (select) selectSubtitle(s.id)
        else if (side == null && subId >= SIDE) selectSubtitle(PlaybackEngine.NONE)
    }

    override fun liveSubtitle(url: String, cues: List<app.bingepilot.core.SubText.Cue>?): Boolean {
        val s = sides.firstOrNull { it.url == url } ?: return false
        if (s.direct) return false
        s.drawn = null
        s.memory = cues != null
        if (cues != null) {
            // From memory; mpv takes files only, so it is drawn as one (draw removes the one before it)
            s.text = app.bingepilot.core.SubText.toSrt(cues)
            if (side === s) draw(s)
            return true
        }
        // The file again: read anew (the lines drawn stay meanwhile)
        if (s.loading) { s.stale = true; return true }
        s.text = null
        if (side === s) load(s)
        return true
    }

    override val selectedSubtitleUrl get() = side?.url
    override fun subtitleUrl(id: Int) = sides.firstOrNull { it.id == id }?.url
    override fun setSubtitleDelay(ms: Long) { delayMs = ms; mpv { it.subtitleDelay(ms) } }
    override fun liftSubtitles(fraction: Float) = mpv { it.subtitlePosition(100 - (fraction * 100).toInt()) }

    override fun setSubtitleSections(breaks: List<Pair<Long, Long>>?): Boolean {
        val s = side ?: return false
        if (s.direct) return false
        if (s.breaks != breaks) { s.breaks = breaks; s.drawn = null; draw(s) }
        return true
    }

    private fun draw(s: Side) {
        if (!loaded) return // drawn once the film is open
        val text = s.text
        when {
            s.direct -> show(s, s.url)
            text == null -> load(s)
            s.drawn != null -> show(s, s.drawn!!)
            else -> {
                val moved = s.breaks?.let { shifted(text, it) } ?: text
                val ext = when { moved.trimStart('﻿', ' ', '\n', '\r').startsWith("WEBVTT") -> "vtt"; s.ass || "\nDialogue:" in moved -> "ass"; else -> "srt" }
                val f = File(temp, "sub-${System.nanoTime()}.$ext").apply { writeText(if (ext == "ass") moved else leftToRight(moved)); deleteOnExit() }
                show(s, f.absolutePath)
                s.tempFile?.let { old -> if (awaited == null) drop(old) else { retiring?.let(::drop); retiring = old } }
                s.tempFile = f.absolutePath
            }
        }
    }

    /** A drawn copy off mpv and the disk. */
    private fun drop(path: String) {
        tracks.firstOrNull { it.url == path }?.let { o -> mpv { it.removeSubtitle(o.id) } }
        File(path).delete()
    }

    private fun show(s: Side, path: String) {
        s.drawn = path
        val known = tracks.firstOrNull { it.url == path }
        awaited = if (known == null) path else null
        mpv { m -> if (known != null) m.subtitle(known.id) else m.addSubtitle(path) }
    }

    private fun load(s: Side) {
        if (s.loading) return
        s.loading = true
        thread(name = "subtitle") {
            val gone = !s.url.startsWith("file:") && runCatching {
                (URL(s.url).openConnection() as HttpURLConnection).run { connectTimeout = 10_000; readTimeout = 15_000; responseCode.also { disconnect() } }
            }.getOrNull() == 404
            val text = if (gone) null else SubPilot.readUrl(s.url)
            SwingUtilities.invokeLater {
                s.loading = false
                if (released || s !in sides) return@invokeLater
                if (s.memory) return@invokeLater
                if (s.stale) { s.stale = false; load(s); return@invokeLater }
                if (gone) { sides -= s; onEvent(EngineEvent.SubtitleGone(s.url)); return@invokeLater }
                if (text.isNullOrBlank()) s.direct = true else s.text = text
                if (side === s) draw(s)
            }
        }
    }

    // ---- Sound and numbers ----

    /** Loud parts down, quiet ones up. */
    override fun setNightMode(on: Boolean): Boolean {
        mpv { it.set("af", if (on) "lavfi=[dynaudnorm=f=250:g=7:p=0.6:m=12]" else "") }
        return true
    }

    override fun stats(): EngineStats {
        mpv { it.refreshStats() } // for the next look, a second from now
        val p = surface.stats
        fun n(k: String) = p[k]?.toDoubleOrNull()
        return EngineStats(
            bitrateMbps = ((n("video-bitrate") ?: 0.0) / 1e6).toFloat(),
            shownFrames = 0, droppedFrames = n("frame-drop-count")?.toInt() ?: 0,
            video = p["hwdec-current"]?.takeIf { it != "no" && it.isNotEmpty() }?.let { "graphics card ($it)" } ?: "processor (software)",
            audioDecoder = p["audio-codec-name"]?.takeIf { it.isNotEmpty() },
            audio = p["audio-params/hr-channels"]?.substringBefore('(')?.takeIf { it.isNotEmpty() },
            bufferMs = ((n("demuxer-cache-duration") ?: 0.0) * 1000).toLong())
    }

    override fun release() {
        if (released) return
        mpv { it.stop() }
        released = true
        if (surface.listener === listener) surface.listener = null
        sides.filter { !it.direct }.mapNotNull { it.drawn }.forEach { File(it).delete() }
    }

    companion object {
        private const val SIDE = 100_000
        private const val END_SLACK_MS = 10_000L

        /**
         * What it means that mpv stopped at [at] of [length]: a dropped connection also ends the file, so before the end
         * it is that. Not when it stopped there the last time too ([before]): there is no more in the file.
         */
        internal fun ended(at: Long, length: Long, before: Long) = when {
            length <= 0 || at >= length - END_SLACK_MS -> EngineEvent.Ended
            before < 0 || kotlin.math.abs(at - before) > 1_000 -> EngineEvent.Lost
            at < length * 9 / 10 -> EngineEvent.Error
            else -> EngineEvent.Ended
        }
        private val SPDIF = mapOf(Bitstream.AC3 to "ac3", Bitstream.EAC3 to "eac3", Bitstream.DTS to "dts", Bitstream.DTS_HD to "dts-hd", Bitstream.TRUEHD to "truehd")
        private val RTL = Regex("[֐-ࣿיִ-﷿ﹰ-ﻼ]")

        /** Auto sync's sections (line start, offset) put into the file's own times. */
        internal fun shifted(text: String, breaks: List<Pair<Long, Long>>): String {
            val cues = RefSync.cueTimes(text)
            return RefSync.shift(text, cues, LongArray(cues.size) { i -> (breaks.lastOrNull { it.first <= cues[i].first } ?: breaks.first()).second })
        }

        /**
         * Hebrew and Arabic files keep punctuation for players that lay lines out left to right, as the TV app
         * does ([app.bingepilot.core.SubText.ltrOrder]). mpv goes by the first letter, so each line starts with a left-to-right mark.
         */
        internal fun leftToRight(text: String) =
            text.lines().joinToString("\n") { if (RTL.containsMatchIn(it)) "‎$it" else it }
    }
}
