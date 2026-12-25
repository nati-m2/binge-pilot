package app.bingepilot.desktop.player

import app.bingepilot.core.StreamSource
import app.bingepilot.core.TrackInfo
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import javax.swing.SwingUtilities

/** The part of libmpv's client API the player uses (client.h, API 2.x). */
@Suppress("FunctionName")
internal interface LibMpv : Library {
    fun mpv_create(): Pointer?
    fun mpv_initialize(h: Pointer): Int
    fun mpv_terminate_destroy(h: Pointer)
    fun mpv_set_option_string(h: Pointer, name: String, value: String): Int
    fun mpv_set_property_string(h: Pointer, name: String, value: String): Int
    fun mpv_command_async(h: Pointer, reply: Long, args: Array<String>): Int
    fun mpv_observe_property(h: Pointer, reply: Long, name: String, format: Int): Int
    fun mpv_get_property_async(h: Pointer, reply: Long, name: String, format: Int): Int
    fun mpv_wait_event(h: Pointer, timeout: Double): Pointer
    fun mpv_error_string(code: Int): String

    companion object {
        /** libmpv-2.dll (mpv-2.dll in older builds): -Dbp.mpvDir, the app's own resources, then the system path. */
        val instance: LibMpv by lazy {
            val dirs = listOfNotNull(System.getProperty("bp.mpvDir"), System.getProperty("compose.application.resources.dir"))
            val names = listOf("libmpv-2.dll", "mpv-2.dll")
            val file = dirs.flatMap { d -> names.map { File(d, it) } }.firstOrNull { it.isFile }?.absolutePath
            vulkan(dirs)
            val opts = mapOf(Library.OPTION_STRING_ENCODING to "UTF-8")
            if (file != null) Native.load(file, LibMpv::class.java, opts)
            else runCatching { Native.load("libmpv-2", LibMpv::class.java, opts) }
                .recoverCatching { Native.load("mpv-2", LibMpv::class.java, opts) }
                // Elsewhere (the tests on Linux): libmpv.so
                .recoverCatching { Native.load("mpv", LibMpv::class.java, opts) }
                .getOrElse { throw IllegalStateException("libmpv-2.dll is missing. Run scripts\\get-mpv.ps1", it) }
        }

        /** libmpv doesn't load without vulkan-1.dll, though it can draw without Vulkan. The graphics driver brings it; where it didn't, ours (vulkan/). */
        private fun vulkan(dirs: List<String>) {
            if (runCatching { NativeLibrary.getInstance("vulkan-1") }.isSuccess) return
            dirs.map { File(it, "vulkan/vulkan-1.dll") }.firstOrNull { it.isFile }?.let { System.load(it.absolutePath) }
        }
    }
}

/** One of mpv's tracks; [url] is set for a side-loaded subtitle. */
data class MpvTrack(val id: Int, val type: String, val selected: Boolean, val url: String?, val info: TrackInfo)

sealed interface MpvEvent {
    data class Time(val ms: Long) : MpvEvent
    data class Length(val ms: Long) : MpvEvent
    data class Paused(val on: Boolean) : MpvEvent
    /** Loading or seeking. */
    data class Buffering(val on: Boolean) : MpvEvent
    data class Tracks(val list: List<MpvTrack>) : MpvEvent
    data object Loaded : MpvEvent
    /** The first picture after a load or a seek. */
    data object Restarted : MpvEvent
    data object Ended : MpvEvent
    /** [unread]: the address could not be read (a file mpv can't play fails otherwise). */
    data class Failed(val reason: String, val unread: Boolean = false) : MpvEvent
}

/**
 * mpv drawing into a native window ([hwnd]; null: sound only, or pictures for seek previews). One instance plays several items, one after the other.
 * Commands are async, so the UI thread never waits for the network; [onEvent] is called on the UI thread.
 */
class MpvEngine(hwnd: Long?, extra: Map<String, String> = emptyMap(), private val onEvent: (MpvEvent) -> Unit) {
    private val lib = LibMpv.instance
    private val h = lib.mpv_create() ?: error("mpv could not start")
    /** Files asked for, and mpv's number for the one playing: events of an earlier file are dropped. */
    @Volatile private var asked = 0L
    private var started = 0L
    @Volatile private var stopped = false
    @Volatile private var closed = false
    private var lastTime = -1L
    private var cacheWait = false
    private var seeking = false
    /** Numbers for the stats panel, as mpv last reported them. */
    val stats = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val loop: Thread

    init {
        val options = (if (hwnd != null) mapOf("wid" to hwnd.toString(), "vo" to "gpu-next,gpu", "hwdec" to "auto-safe")
            else mapOf("vo" to "null", "vid" to "no")) + mapOf(
            "config" to "no", "terminal" to "no", "ytdl" to "no", "idle" to "yes",
            "osc" to "no", "osd-level" to "0",
            "input-default-bindings" to "no", "input-vo-keyboard" to "no", "input-cursor" to "no",
            "sub-auto" to "no", "audio-file-auto" to "no", "sid" to "no",
            "hr-seek" to "yes", "demuxer-max-bytes" to "150MiB", "demuxer-max-back-bytes" to "50MiB",
            "audio-client-name" to "Binge Pilot", "title" to "Binge Pilot",
        ) + extra
        options.forEach { (k, v) -> lib.mpv_set_option_string(h, k, v) }
        val rc = lib.mpv_initialize(h)
        if (rc < 0) { lib.mpv_terminate_destroy(h); error("mpv: ${lib.mpv_error_string(rc)}") }
        lib.mpv_observe_property(h, 0, "time-pos", DOUBLE)
        lib.mpv_observe_property(h, 0, "duration", DOUBLE)
        lib.mpv_observe_property(h, 0, "pause", FLAG)
        lib.mpv_observe_property(h, 0, "paused-for-cache", FLAG)
        lib.mpv_observe_property(h, 0, "seeking", FLAG)
        lib.mpv_observe_property(h, 0, "track-list", STRING)
        STATS.forEach { lib.mpv_observe_property(h, 0, it, STRING) }
        loop = Thread(::events, "mpv-events").apply { isDaemon = true; start() }
    }

    fun open(source: StreamSource, startMs: Long, title: String, paused: Boolean = false, sound: Boolean = true) {
        asked++; stopped = false
        set("start", seconds(startMs))
        set("force-media-title", title) // the URL holds the token: keep it out of what mpv shows
        set("http-header-fields", source.headers.entries.joinToString(",") { "${it.key}: ${it.value}" })
        set("aid", if (sound) "auto" else "no"); set("sid", "no"); set("sub-delay", "0"); set("pause", if (paused) "yes" else "no")
        command("loadfile", source.url, "replace")
    }

    fun pause(on: Boolean) = set("pause", if (on) "yes" else "no")
    fun seek(ms: Long) = command("seek", seconds(ms), "absolute")
    fun audio(id: Int) = set("aid", id.toString())
    /** Null turns subtitles off. */
    fun subtitle(id: Int?) = set("sid", id?.toString() ?: "no")
    /** Only loads it: choosing it here would undo a choice made while it loads. [subtitle] turns it on. */
    fun addSubtitle(url: String) = command("sub-add", url, "auto")
    fun removeSubtitle(id: Int) = command("sub-remove", id.toString())
    fun subtitleDelay(ms: Long) = set("sub-delay", seconds(ms))
    /** Percent of the height where text subtitles end; less than 100 lifts them above the controls. */
    fun subtitlePosition(percent: Int) = set("sub-pos", percent.toString())
    fun volume(percent: Int) = set("volume", percent.toString())

    /** Ends this file; [open] plays another one. */
    fun stop() { stopped = true; command("stop") }

    /** Ends playback and waits shortly, so mpv lets go of its window before that closes. */
    fun release(wait: Boolean = true) {
        if (closed) return
        command("quit")
        closed = true
        if (wait) loop.join(2000)
    }

    fun set(name: String, value: String) { if (!closed) lib.mpv_set_property_string(h, name, value) }
    fun command(vararg args: String) { if (!closed) lib.mpv_command_async(h, 0, arrayOf(*args)) }
    /** Asks for [stats] again: mpv doesn't announce every change of these. */
    fun refreshStats() { if (!closed) STATS.forEach { lib.mpv_get_property_async(h, 0, it, STRING) } }
    private fun emit(e: MpvEvent) {
        val file = started
        if (file == asked) SwingUtilities.invokeLater { if (!closed && !stopped && file == asked) onEvent(e) }
    }

    private fun events() {
        while (true) {
            // struct mpv_event { int id; int error; uint64 reply; void *data; }
            val e = lib.mpv_wait_event(h, -1.0)
            when (e.getInt(0)) {
                SHUTDOWN -> { closed = true; lib.mpv_terminate_destroy(h); return }
                // Each loadfile makes the next playlist entry: 1, 2, 3...
                START_FILE -> { started = e.getPointer(16).getLong(0); lastTime = -1 }
                FILE_LOADED -> emit(MpvEvent.Loaded)
                PLAYBACK_RESTART -> emit(MpvEvent.Restarted)
                // struct mpv_event_end_file { int reason; int error; ... }
                END_FILE -> e.getPointer(16)?.let { d ->
                    when (d.getInt(0)) {
                        0 -> emit(MpvEvent.Ended)
                        4 -> emit(MpvEvent.Failed(lib.mpv_error_string(d.getInt(4)), unread = d.getInt(4) == LOADING_FAILED))
                    }
                }
                // struct mpv_event_property { char *name; int format; void *data; }
                PROPERTY_CHANGE, PROPERTY_REPLY -> if (e.getInt(4) >= 0) e.getPointer(16)?.let { d ->
                    if (d.getInt(8) != NONE) property(d.getPointer(0).getString(0), d.getPointer(16))
                }
            }
        }
    }

    private fun property(name: String, v: Pointer) {
        when (name) {
            "time-pos" -> {
                val t = (v.getDouble(0) * 1000).toLong().coerceAtLeast(0)
                // Reported every frame: five times a second is enough for the screen and the markers
                if (lastTime < 0 || kotlin.math.abs(t - lastTime) >= 200) { lastTime = t; emit(MpvEvent.Time(t)) }
            }
            "duration" -> emit(MpvEvent.Length((v.getDouble(0) * 1000).toLong()))
            "pause" -> emit(MpvEvent.Paused(v.getInt(0) != 0))
            "paused-for-cache" -> { cacheWait = v.getInt(0) != 0; emit(MpvEvent.Buffering(cacheWait || seeking)) }
            "seeking" -> { seeking = v.getInt(0) != 0; emit(MpvEvent.Buffering(cacheWait || seeking)) }
            "track-list" -> emit(MpvEvent.Tracks(parseTracks(v.getPointer(0).getString(0, "UTF-8"))))
            else -> v.getPointer(0)?.let { stats[name] = it.getString(0, "UTF-8") }
        }
    }

    companion object {
        private const val SHUTDOWN = 1
        private const val PROPERTY_REPLY = 3
        private const val START_FILE = 6
        private const val END_FILE = 7
        private const val FILE_LOADED = 8
        private const val PLAYBACK_RESTART = 21
        private const val PROPERTY_CHANGE = 22
        private const val LOADING_FAILED = -13
        private const val NONE = 0
        private const val STRING = 1
        private const val FLAG = 3
        private const val DOUBLE = 5
        private val STATS = listOf("hwdec-current", "video-codec", "video-params/w", "video-params/h", "video-params/pixelformat",
            "video-params/gamma", "container-fps", "audio-codec-name", "audio-params/format", "audio-params/hr-channels",
            "demuxer-cache-duration", "video-bitrate", "frame-drop-count", "aid", "sid", "sub-delay")

        internal fun seconds(ms: Long): String = String.format(java.util.Locale.ROOT, "%.3f", ms / 1000.0)

        /** mpv's "track-list" property as JSON. */
        internal fun parseTracks(json: String): List<MpvTrack> =
            runCatching { Json.parseToJsonElement(json).jsonArray }.getOrNull().orEmpty().mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                fun text(k: String) = o[k]?.jsonPrimitive?.contentOrNull
                fun flag(k: String) = o[k]?.jsonPrimitive?.booleanOrNull ?: false
                MpvTrack(
                    id = o["id"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null,
                    type = text("type") ?: return@mapNotNull null,
                    selected = flag("selected"),
                    url = if (flag("external")) text("external-filename") else null,
                    info = TrackInfo(text("lang"), text("codec"),
                        o["demux-channel-count"]?.jsonPrimitive?.intOrNull, flag("forced")),
                )
            }
    }
}
