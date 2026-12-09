package app.bingepilot.diag

import android.app.ActivityManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Debug
import android.view.Display
import android.hardware.display.DisplayManager
import app.bingepilot.core.Bitstream

/** What the HDMI/ARC sink and the display can do. */
object Caps {
    private val encodings = mapOf(
        AudioFormat.ENCODING_AC3 to Bitstream.AC3,
        AudioFormat.ENCODING_E_AC3 to Bitstream.EAC3,
        AudioFormat.ENCODING_E_AC3_JOC to Bitstream.EAC3,
        AudioFormat.ENCODING_DTS to Bitstream.DTS,
        AudioFormat.ENCODING_DTS_HD to Bitstream.DTS_HD,
        AudioFormat.ENCODING_DOLBY_TRUEHD to Bitstream.TRUEHD,
    )

    private fun hdmiOutputs(ctx: Context): List<AudioDeviceInfo> {
        val am = ctx.getSystemService(AudioManager::class.java)
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter {
            it.type == AudioDeviceInfo.TYPE_HDMI || it.type == AudioDeviceInfo.TYPE_HDMI_ARC ||
                it.type == 29 // TYPE_HDMI_EARC (API 31)
        }
    }

    /** Formats reported by HDMI devices plus a direct-playback probe. */
    fun reportedBitstreams(ctx: Context): Set<Bitstream> {
        val fromDevices = hdmiOutputs(ctx).flatMap { d -> d.encodings.toList().mapNotNull { encodings[it] } }
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
        val probed = encodings.filter { (enc, _) ->
            runCatching {
                AudioTrack.isDirectPlaybackSupported(
                    AudioFormat.Builder().setEncoding(enc).setSampleRate(48000)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1).build(), attrs)
            }.getOrDefault(false)
        }.values
        return (fromDevices + probed).toSet()
    }

    /** User setting wins over what the sink reports. */
    fun bitstreams(ctx: Context, mode: String): Set<Bitstream> = when (mode) {
        "dolby" -> setOf(Bitstream.AC3, Bitstream.EAC3)
        "dolby_dts" -> setOf(Bitstream.AC3, Bitstream.EAC3, Bitstream.DTS)
        "ac3" -> setOf(Bitstream.AC3)
        "pcm" -> emptySet()
        // Auto: Dolby only. The TV reports DTS too, but over ARC to the Amp it isn't carried:
        // DTS passthrough crashed the audio server (2026-12-09). DTS stays an explicit choice.
        else -> reportedBitstreams(ctx).filter { it == Bitstream.AC3 || it == Bitstream.EAC3 }.toSet()
    }

    fun audioReport(ctx: Context): List<String> = hdmiOutputs(ctx).map { d ->
        val enc = d.encodings.toList().mapNotNull { encodings[it]?.name }.distinct()
        "${d.productName} (type ${d.type}): ${enc.ifEmpty { listOf("PCM only") }.joinToString()} · max ch ${d.channelCounts.maxOrNull() ?: "?"}"
    }.ifEmpty { listOf("No HDMI output found") } +
        "Direct playback probe: ${reportedBitstreams(ctx).joinToString().ifEmpty { "none" }}"

    /** The display (through HDMI) takes Dolby Vision. The LG UK6700 here: HDR10 only. */
    fun displaysDolbyVision(ctx: Context): Boolean =
        ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            ?.hdrCapabilities?.supportedHdrTypes?.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) == true

    fun hdrReport(ctx: Context): List<String> {
        val d = ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val names = mapOf(1 to "Dolby Vision", 2 to "HDR10", 3 to "HLG", 4 to "HDR10+")
        val hdr = d.hdrCapabilities?.supportedHdrTypes?.map { names[it] ?: "type $it" }.orEmpty()
        val mode = d.mode
        return listOf(
            "Display: ${mode.physicalWidth}x${mode.physicalHeight} @ ${"%.2f".format(mode.refreshRate)}Hz",
            "HDR: ${hdr.ifEmpty { listOf("none") }.joinToString()}",
            "Modes: " + d.supportedModes.map { "${it.physicalWidth}x${it.physicalHeight}@${it.refreshRate.toInt()}" }.distinct().joinToString(),
        )
    }

    private val hwVideo by lazy {
        android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder && it.isHardwareAccelerated }
            .flatMap { it.supportedTypes.toList() }.map { it.lowercase() }.filter { it.startsWith("video/") }.toSet()
    }

    /** e.g. "video/av01", "video/hevc", "video/avc". */
    fun hasHwDecoder(mime: String) = mime.lowercase() in hwVideo

    /**
     * Whether a decoder here (hardware or software) takes 10-bit video of this codec ("av1", "h264").
     * The Shield has none: its AV1 decoder is software and 8-bit only, and no Android device decodes
     * 10-bit H.264 (Hi10P). Other codecs: assumed yes.
     */
    fun decodes10Bit(codec: String?): Boolean {
        val (mime, profiles) = when (codec?.lowercase()) {
            "av1" -> "video/av01" to setOf(android.media.MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10,
                android.media.MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10)
            "h264" -> "video/avc" to setOf(android.media.MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10)
            else -> return true
        }
        return android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals(mime, true) } && runCatching {
                info.getCapabilitiesForType(mime).profileLevels.any { it.profile in profiles }
            }.getOrDefault(false)
        }
    }

    private val audioDecoders by lazy {
        android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder }.flatMap { it.supportedTypes.toList() }.map { it.lowercase() }.toSet()
    }

    /** Whether Android itself (so Media3) can decode this server audio codec; null = unknown codec, assume yes. */
    fun canDecodeAudio(codec: String?): Boolean {
        val mimes = when (codec?.lowercase()) {
            "dca", "dts", "dca-ma", "dts-hd" -> listOf("audio/vnd.dts", "audio/vnd.dts.hd")
            "truehd" -> listOf("audio/true-hd")
            "ac3" -> listOf("audio/ac3")
            "eac3" -> listOf("audio/eac3")
            else -> return true
        }
        return mimes.any { it in audioDecoders }
    }

    fun videoReport(): List<String> = listOf("HW video decoders: " + hwVideo.map { it.removePrefix("video/") }.sorted().joinToString())
}

object Mem {
    /** Total PSS of this process in MB (what Android uses to judge us). */
    fun pssMb(): Int {
        val mi = Debug.MemoryInfo()
        Debug.getMemoryInfo(mi)
        return mi.totalPss / 1024
    }

    fun report(ctx: Context): List<String> {
        val mi = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        val am = ctx.getSystemService(ActivityManager::class.java)
        val sys = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        fun s(k: String) = mi.getMemoryStat(k)?.toIntOrNull()?.div(1024) ?: 0
        return listOf(
            "PSS total: ${mi.totalPss / 1024} MB",
            "Java ${s("summary.java-heap")} · Native ${s("summary.native-heap")} · Graphics ${s("summary.graphics")} · Code ${s("summary.code")} MB",
            "Device: ${sys.availMem / 1048576} MB free of ${sys.totalMem / 1048576} MB${if (sys.lowMemory) " (LOW)" else ""}",
            "Heap limit: ${am.memoryClass} MB",
        )
    }
}
