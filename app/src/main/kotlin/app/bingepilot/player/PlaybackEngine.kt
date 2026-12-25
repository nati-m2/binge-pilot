package app.bingepilot.player

import android.content.Context
import android.widget.FrameLayout
import app.bingepilot.core.StreamSource

/**
 * A video engine (Media3; the interface keeps the player independent of it). The player screen, remote keys, markers, episode switching
 * and server reporting are written once above this; an engine only plays a [StreamSource].
 * One engine plays one item: switching items releases it and creates a new one.
 * All calls on the main thread.
 */
interface PlaybackEngine {
    /** The engine's words for its last playback error (for reports), or null. */
    val lastError: String? get() = null
    /**
     * Starts loading [source] at [startMs]. Server-converted HLS has the whole item's timeline too.
     * [durationMs] is the server's length, for streams whose container has none (MPEG-TS over HTTP).
     */
    fun open(source: StreamSource, startMs: Long, durationMs: Long = 0)
    /**
     * After [EngineEvent.Lost]: loads the same item again from where it stopped, with the same tracks, playing if it was.
     * [source]: where the same file is now (null: where it was).
     */
    fun reopen(source: StreamSource?)
    fun play()
    fun pause()
    val isPlaying: Boolean
    /** Position in the item. */
    val timeMs: Long
    /** Length, or 0 when unknown. */
    val lengthMs: Long
    fun seek(ms: Long)
    /** Stops output; the engine can be opened again. */
    fun stop()

    /** Real tracks only (no "disable" entry), in stream order. */
    val audioTracks: List<EngineTrack>
    val subtitleTracks: List<EngineTrack>
    /** Selected ids; [NONE] when nothing. */
    val audioTrack: Int
    val subtitleTrack: Int
    fun selectAudio(id: Int)
    /** [NONE] turns subtitles off. */
    fun selectSubtitle(id: Int)
    /** Side-loaded subtitle; [codec] is the server's name for it (srt, ass, vtt...).
     *  [keep]: when given, earlier side-loaded files not in it are dropped (deleted on the server). */
    fun addSubtitle(url: String, select: Boolean, codec: String? = null, keep: Set<String>? = null)

    /**
     * The lines of side file [url] (added with [addSubtitle]) from memory, drawn in its place: a translation
     * shown while it is made, its buffer in RAM; each call replaces the last, without reloading the video.
     * Null: the file again (read anew). Times are the file's; delay and sync sections still apply.
     * False: this engine can't.
     */
    fun liveSubtitle(url: String, cues: List<app.bingepilot.core.SubText.Cue>?): Boolean = false

    /**
     * Shows [url] (a local file, or lines given next by [liveSubtitle]) without reloading the video, in a subtitle
     * slot the engine keeps for it; selected. False: this engine has none, [addSubtitle] it.
     */
    fun liveSlot(url: String): Boolean = false

    fun setSubtitleDelay(ms: Long)
    /** Raise subtitles by [fraction] of the height (above the OSD bar); 0 puts them back. */
    fun liftSubtitles(fraction: Float) {}
    /** Frame rate the engine found in the stream, when known (Media3 after prepare). */
    val videoFrameRate: Double? get() = null
    /** False hides the delay control. */
    val canDelaySubtitles: Boolean get() = true
    /** Can stretch subtitle times (frame-rate mismatch); only when the app draws the subtitle itself. */
    val canScaleSubtitles: Boolean get() = false
    /**
     * Per-section offsets from auto sync: (subtitle time from, offset) breakpoints, sorted; null clears.
     * On top of [setSubtitleDelay]. False: not supported (use one delay instead).
     */
    fun setSubtitleSections(breaks: List<Pair<Long, Long>>?): Boolean = false
    /** URL of the side-loaded subtitle on screen, when the engine knows it. */
    val selectedSubtitleUrl: String? get() = null
    /** The file behind subtitle track [id] (one added with [addSubtitle]); null: a track inside the video. */
    fun subtitleUrl(id: Int): String? = null
    /** Subtitle line at `start * ratio + delay`. Ignored when [canScaleSubtitles] is false. */
    fun setSubtitleScale(ratio: Double) {}

    /** Night mode (dynamic range compression) on decoded audio; false: not offered by this engine. */
    fun setNightMode(on: Boolean): Boolean = false

    /** Decoder numbers for the stats overlay, or null. */
    fun stats(): EngineStats?

    /** Detaches now; heavy teardown may continue on a worker thread. */
    fun release()

    companion object { const val NONE = -1 }
}

/** One engine track; [info] is what the engine knows about it, for matching to the server's tracks. */
data class EngineTrack(val id: Int, val name: String, val info: app.bingepilot.core.TrackInfo = app.bingepilot.core.TrackInfo())

data class EngineStats(val bitrateMbps: Float, val shownFrames: Int, val droppedFrames: Int,
                       /** What the engine decodes: decoder, dynamic range, fps (Media3). */
                       val video: String? = null,
                       /** Audio decoder (null: passthrough or not yet), format the engine reads, buffered ahead. */
                       val audioDecoder: String? = null, val audio: String? = null, val bufferMs: Long = 0,
                       /** Video format as the engine sees it: codec string and size. */
                       val videoFormat: String? = null)

sealed interface EngineEvent {
    data class Time(val ms: Long) : EngineEvent
    data class Length(val ms: Long) : EngineEvent
    /** Loading or seeking (true) / showing frames again (false). */
    data class Buffering(val on: Boolean) : EngineEvent
    data object Playing : EngineEvent
    data object Paused : EngineEvent
    data object Ended : EngineEvent
    data object Error : EngineEvent
    /** The connection to the server broke, which says nothing of the file: [PlaybackEngine.reopen] goes on. */
    data object Lost : EngineEvent
    /** A side-loaded subtitle file is gone (the server replaced it); [url] was dropped from the item. */
    data class SubtitleGone(val url: String) : EngineEvent
}

/** Settings an engine takes when it is created. */
data class EngineConfig(
    /** Send Dolby/DTS to the receiver as bitstream (also for server-made AC3). */
    val passthrough: Boolean,
    /** With [passthrough]: the only compressed formats allowed out (the audio policy's choice). */
    val bitstreams: Set<app.bingepilot.core.Bitstream> = emptySet(),
    /** Subtitle text size, percent. */
    val subScale: Int,
    val subStyle: SubStyle = SubStyle(),
    val verbose: Boolean,
    /**
     * The video will be decoded in software (FFmpeg): Media3 draws it with OpenGL from YUV, so the
     * colour conversion runs on the GPU. Through a Surface, FFmpeg converts every frame to RGBA on the
     * CPU, which dropped a third of the frames of 10-bit 1080p on the Shield.
     */
    val softwareVideo: Boolean = false,
)

/** Look of text subtitles; styled (ASS) tracks may override it. */
data class SubStyle(val font: SubFont = SubFont.Sans, val color: SubColor = SubColor.White,
                    val edge: SubEdge = SubEdge.Outline)

/** System font families (fonts.xml names), so Hebrew falls back to Noto. */
enum class SubFont(val family: String) { Sans("sans-serif"), Condensed("sans-serif-condensed"), Serif("serif") }
enum class SubColor(val rgb: Int) { White(0xFFFFFF), Yellow(0xFFE14D) }
enum class SubEdge { Outline, Shadow, Box }

object Engines {
    /** Creates an engine that draws into [host] and reports through [onEvent]. Media3 is the only one. */
    fun create(ctx: Context, host: FrameLayout, config: EngineConfig,
               onEvent: (EngineEvent) -> Unit): PlaybackEngine = Media3Engine(ctx, host, config, onEvent)
}
