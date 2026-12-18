package app.bingepilot.diag

import android.content.Context
import android.view.Display
import app.bingepilot.core.Bitstream

/** What this PC can do. mpv decodes everything; a receiver gets Dolby or DTS only when the user asks for it. */
@Suppress("UNUSED_PARAMETER")
object Caps {
    fun bitstreams(ctx: Context, mode: String): Set<Bitstream> = when (mode) {
        "dolby" -> setOf(Bitstream.AC3, Bitstream.EAC3)
        "dolby_dts" -> setOf(Bitstream.AC3, Bitstream.EAC3, Bitstream.DTS)
        "ac3" -> setOf(Bitstream.AC3)
        else -> emptySet()
    }
    /** mpv maps it for any display. */
    fun displaysDolbyVision(ctx: Context) = true
    /** AV1 counts as software, so "convert AV1 on the server" does what it says when turned on. */
    fun hasHwDecoder(mime: String) = mime != "video/av01"
    /** Converted only when "convert AV1 on the server" is on; a PC's CPU plays it otherwise, so no warning. */
    fun av1TooHeavy(p: app.bingepilot.core.MediaVersion) = p.videoCodec == "av1" && p.aboveFullHd
    const val warnsHeavyAv1 = false
    fun decodes10Bit(codec: String?) = true

    fun audioReport(ctx: Context) = emptyList<String>()
    fun hdrReport(ctx: Context) = listOfNotNull(Display.current()?.mode?.let { "Display: ${it.physicalWidth}x${it.physicalHeight} @ ${it.refreshRate.toInt()} Hz" })
    fun videoReport() = listOf("Player: mpv (libmpv), hardware decoding when the graphics card has it")
}

object Mem {
    @Suppress("UNUSED_PARAMETER")
    fun report(ctx: Context): List<String> {
        val r = Runtime.getRuntime()
        fun mb(n: Long) = n / (1024 * 1024)
        return listOf("Java heap ${mb(r.totalMemory() - r.freeMemory())} MB of ${mb(r.maxMemory())} MB")
    }
}
