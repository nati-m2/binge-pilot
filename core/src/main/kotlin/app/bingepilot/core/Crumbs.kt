package app.bingepilot.core

import java.io.File

/**
 * What the app is doing right now ("play", "translate"...), kept in a small file so that after a crash
 * the next start can tell what was going on. Written only on rare events (start of playback, of a translation).
 */
object Crumbs {
    private val now = linkedMapOf<String, String>()
    @Volatile private var file: File? = null

    /** Reads what the previous process left, then starts a fresh file. Call once, early. */
    fun start(dir: File): String? {
        val f = File(dir, "crumbs.txt")
        val before = runCatching { f.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
        file = f
        synchronized(now) { now.clear(); write() }
        return before
    }

    /** [value] null drops [key]. */
    fun set(key: String, value: String?) = synchronized(now) {
        if (value == null) now.remove(key) else now[key] = value
        write()
    }

    /** Drops [key] only while it still holds [value] (another screen may have set it since). */
    fun clear(key: String, value: String?) = synchronized(now) {
        if (value != null && now[key] == value) { now.remove(key); write() }
    }

    /** The current state, as the report shows it. */
    fun text(): String = synchronized(now) { lines() }

    private fun lines() = now.entries.joinToString("\n") { "${it.key}: ${it.value}" }

    private fun write() {
        val f = file ?: return
        runCatching { f.writeText(lines()) }
    }

    /** One line about a file being played: container, video, audio. */
    fun describe(v: MediaVersion): String {
        val video = v.video
        val audio = v.audio.firstOrNull { it.selected } ?: v.audio.firstOrNull()
        return listOfNotNull(
            v.container,
            listOfNotNull(v.videoCodec, v.height?.let { "${it}p" }, video?.bitDepth?.let { "${it}bit" },
                video?.dolbyVisionProfile?.let { "DV$it" }, "HDR10".takeIf { video?.isHdr10 == true }).joinToString(" ").ifBlank { null },
            audio?.let { listOfNotNull(it.codec, it.channels?.let { c -> "${c}ch" }).joinToString(" ") },
            v.sizeBytes?.let { "${it shr 20} MB" },
        ).joinToString(" · ")
    }
}
