package app.bingepilot.desktop.player

import app.bingepilot.core.StreamSource
import app.bingepilot.core.TrackInfo
import com.sun.jna.Library
import com.sun.jna.Native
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
    fun mpv_wait_event(h: Pointer, timeout: Double): Pointer
    fun mpv_error_string(code: Int): String

    companion object {
        /** libmpv-2.dll (mpv-2.dll in older builds): -Dbp.mpvDir, the app's own resources, then the system path. */
        val instance: LibMpv by lazy {
            val dirs = listOfNotNull(System.getProperty("bp.mpvDir"), System.getProperty("compose.application.resources.dir"))
            val names = listOf("libmpv-2.dll", "mpv-2.dll")
            val file = dirs.flatMap { d -> names.map { File(d, it) } }.firstOrNull { it.isFile }?.absolutePath
            val opts = mapOf(Library.OPTION_STRING_ENCODING to "UTF-8")
            if (file != null) Native.load(file, LibMpv::class.java, opts)
            else runCatching { Native.load("libmpv-2", LibMpv::class.java, opts) }
                .recoverCatching { Native.load("mpv-2", LibMpv::class.java, opts) }
                .getOrElse { throw IllegalStateException("libmpv-2.dll is missing. Run scripts\\get-mpv.ps1", it) }
        }
    }
}

/** One of mpv's tracks; [url] is set for a side-loaded subtitle. */
data class MpvTrack(val id: Int, val type: String, val selected: Boolean, val url: String?, val info: TrackInfo)

sealed interface MpvEvent {
    data class Time(val ms: Long) : MpvEvent
    data class Length(val ms: Long) : MpvEvent
    data class Paused(val on: Boolean) : MpvEvent
    data class Buffering(val on: Boolean) : MpvEvent
    data class Tracks(val list: List<MpvTrack>) : MpvEvent
    data object Loaded : MpvEvent
    data object Ended : MpvEvent
    data class Failed(val reason: String) : MpvEvent
}

/**
 * mpv drawing into a native window ([hwnd]). One instance plays several items, one after the other.
 * Commands are async, so the UI thread never waits for the network; [onEvent] is called on the UI thread.
 */
class MpvEngine(hwnd: Long, private val onEvent: (MpvEvent) -> Unit) {
    private val lib = LibMpv.instance
    private val h = lib.mpv_create() ?: error("mpv could not start")
    /** Files asked for, and files mpv started: events of an earlier file are dropped. */
    @Volatile private var asked = 0
    private var started = 0
    @Volatile private var closed = false
    private var lastTime = -1L
    private val loop: Thread

    init {
        val options = mapOf(
            "wid" to hwnd.toString(),
            "config" to "no", "terminal" to "no", "ytdl" to "no", "idle" to "yes",
            "osc" to "no", "osd-level" to "0",
            "input-default-bindings" to "no", "input-vo-keyboard" to "no", "input-cursor" to "no",
            "vo" to "gpu-next,gpu", "hwdec" to "auto-safe",
            "sub-auto" to "no", "audio-file-auto" to "no", "sid" to "no",
            "hr-seek" to "yes", "demuxer-max-bytes" to "150MiB", "demuxer-max-back-bytes" to "50MiB",
            "audio-client-name" to "Binge Pilot", "title" to "Binge Pilot",
        )
        options.forEach { (k, v) -> lib.mpv_set_option_string(h, k, v) }
        val rc = lib.mpv_initialize(h)
        if (rc < 0) { lib.mpv_terminate_destroy(h); error("mpv: ${lib.mpv_error_string(rc)}") }
        lib.mpv_observe_property(h, 0, "time-pos", DOUBLE)
        lib.mpv_observe_property(h, 0, "duration", DOUBLE)
        lib.mpv_observe_property(h, 0, "pause", FLAG)
        lib.mpv_observe_property(h, 0, "paused-for-cache", FLAG)
        lib.mpv_observe_property(h, 0, "track-list", STRING)
        loop = Thread(::events, "mpv-events").apply { isDaemon = true; start() }
    }

    fun open(source: StreamSource, startMs: Long, title: String) {
        asked++
        set("start", seconds(startMs))
        set("force-media-title", title) // the URL holds the token: keep it out of what mpv shows
        set("http-header-fields", source.headers.entries.joinToString(",") { "${it.key}: ${it.value}" })
        set("aid", "auto"); set("sid", "no"); set("sub-delay", "0"); set("pause", "no")
        command("loadfile", source.url, "replace")
    }

    fun pause(on: Boolean) = set("pause", if (on) "yes" else "no")
    fun seek(ms: Long) = command("seek", seconds(ms), "absolute")
    fun audio(id: Int) = set("aid", id.toString())
    /** Null turns subtitles off. */
    fun subtitle(id: Int?) = set("sid", id?.toString() ?: "no")
    fun addSubtitle(url: String) = command("sub-add", url, "select")
    fun subtitleDelay(ms: Long) = set("sub-delay", seconds(ms))
    fun volume(percent: Int) = set("volume", percent.toString())
    fun toggleStats() = command("script-binding", "stats/display-stats-toggle")

    /** Ends playback and waits shortly, so mpv lets go of its window before that closes. */
    fun release() {
        if (closed) return
        command("quit")
        closed = true
        loop.join(2000)
    }

    private fun set(name: String, value: String) { if (!closed) lib.mpv_set_property_string(h, name, value) }
    private fun command(vararg args: String) { if (!closed) lib.mpv_command_async(h, 0, arrayOf(*args)) }
    private fun emit(e: MpvEvent) {
        val file = started
        if (file == asked) SwingUtilities.invokeLater { if (!closed && file == asked) onEvent(e) }
    }

    private fun events() {
        while (true) {
            // struct mpv_event { int id; int error; uint64 reply; void *data; }
            val e = lib.mpv_wait_event(h, -1.0)
            when (e.getInt(0)) {
                SHUTDOWN -> { closed = true; lib.mpv_terminate_destroy(h); return }
                START_FILE -> { started++; lastTime = -1 }
                FILE_LOADED -> emit(MpvEvent.Loaded)
                // struct mpv_event_end_file { int reason; int error; ... }
                END_FILE -> e.getPointer(16)?.let { d ->
                    when (d.getInt(0)) {
                        0 -> emit(MpvEvent.Ended)
                        4 -> emit(MpvEvent.Failed(lib.mpv_error_string(d.getInt(4))))
                    }
                }
                // struct mpv_event_property { char *name; int format; void *data; }
                PROPERTY_CHANGE -> e.getPointer(16)?.let { d ->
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
            "paused-for-cache" -> emit(MpvEvent.Buffering(v.getInt(0) != 0))
            "track-list" -> emit(MpvEvent.Tracks(parseTracks(v.getPointer(0).getString(0, "UTF-8"))))
        }
    }

    companion object {
        private const val SHUTDOWN = 1
        private const val START_FILE = 6
        private const val END_FILE = 7
        private const val FILE_LOADED = 8
        private const val PROPERTY_CHANGE = 22
        private const val NONE = 0
        private const val STRING = 1
        private const val FLAG = 3
        private const val DOUBLE = 5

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
