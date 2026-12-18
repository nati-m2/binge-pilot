package app.bingepilot.core

import java.io.File

/**
 * Files the device could not play as it should, kept until the next report is sent: what happened, the format
 * (container, codecs, profile, bit depth, HDR) and the engine's error. The report groups them by format.
 */
object PlaybackIssues {
    private const val KEEP = 50
    @Volatile private var file: File? = null

    fun start(dir: File) { file = File(dir, "playback-issues.tsv") }

    /**
     * One problem: [what] happened while playing a file of format [v]; [error] is the engine's own words.
     * No title or file name: the report says what kind of file failed, not which one.
     */
    fun record(what: String, v: MediaVersion, error: String?) = synchronized(this) {
        val f = file ?: return@synchronized
        val line = listOf(System.currentTimeMillis().toString(), what, format(v), error.orEmpty())
            .joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }
        runCatching {
            val old = if (f.exists()) f.readLines().takeLast(KEEP - 1) else emptyList()
            f.writeText((old + line).joinToString("\n") + "\n")
        }
    }

    fun clear() = synchronized(this) { file?.delete() }

    /**
     * The report's section: each format with how often and what happened to it, then the latest cases.
     * Null when nothing went wrong.
     */
    fun text(): String? = synchronized(this) {
        val rows = file?.takeIf { it.exists() }?.readLines()?.mapNotNull { l ->
            l.split('\t').takeIf { it.size >= 4 } // older files have the title in a 5th column: never shown
        }.orEmpty()
        if (rows.isEmpty()) return null
        buildString {
            appendLine("By format:")
            rows.groupBy { it[2] }.entries.sortedByDescending { it.value.size }.forEach { (fmt, rs) ->
                val what = rs.groupingBy { it[1] }.eachCount().entries.joinToString(", ") { "${it.key} ×${it.value}" }
                val errors = rs.map { it[3] }.filter { it.isNotBlank() }.distinct().take(3)
                appendLine("  ${rs.size}× $fmt")
                appendLine("     $what")
                errors.forEach { appendLine("     error: $it") }
            }
            appendLine()
            appendLine("Latest:")
            rows.takeLast(15).reversed().forEach { r ->
                val t = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.ROOT).format(java.util.Date(r[0].toLongOrNull() ?: 0))
                appendLine("  $t · ${r[2]} · ${r[1]}")
            }
        }.trimEnd()
    }

    /** Container · video (codec, profile, height, bit depth, HDR) · audio (codec, profile, channels). */
    fun format(v: MediaVersion): String {
        val video = v.video
        val audio = v.audio.firstOrNull { it.selected } ?: v.audio.firstOrNull()
        val ext = v.file?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.length in 2..4 }
        return listOfNotNull(
            v.container ?: ext,
            listOfNotNull(v.videoCodec ?: video?.codec, video?.profile, v.height?.let { "${it}p" }, video?.bitDepth?.let { "${it}bit" },
                video?.dolbyVisionProfile?.let { "DV$it" }, "HDR10".takeIf { video?.isHdr10 == true })
                .joinToString(" ").ifBlank { null },
            audio?.let { listOfNotNull(it.codec, it.profile, it.channels?.let { c -> "${c}ch" }).joinToString(" ").ifBlank { null } },
        ).joinToString(" · ")
    }
}
