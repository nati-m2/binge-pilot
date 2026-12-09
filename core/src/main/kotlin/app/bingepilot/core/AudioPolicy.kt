package app.bingepilot.core

/** Compressed formats the audio output can take as bitstream. */
enum class Bitstream { AC3, EAC3, DTS, DTS_HD, TRUEHD }

sealed interface AudioRoute {
    /** Send the compressed stream to the receiver untouched. */
    data class Passthrough(val format: Bitstream) : AudioRoute
    /** Decode on the device to PCM (fine for stereo). */
    data object DecodePcm : AudioRoute
    /** Server converts audio only to AC3 5.1, video stays direct. */
    data object TranscodeAc3 : AudioRoute
}

object AudioPolicy {
    fun bitstreamOf(codec: String?): Bitstream? = when (codec?.lowercase()) {
        "ac3" -> Bitstream.AC3
        "eac3" -> Bitstream.EAC3
        "dca", "dts" -> Bitstream.DTS
        "dca-ma", "dts-hd" -> Bitstream.DTS_HD
        "truehd" -> Bitstream.TRUEHD
        else -> null
    }

    /**
     * @param supported formats the HDMI/ARC sink reported (or the user forced)
     * @param pcmChannels max PCM channels the sink takes (ARC is usually 2)
     * @param allowServer false = never ask the server to convert (stereo speakers, or surround decoded on device)
     */
    fun route(stream: Track?, supported: Set<Bitstream>, pcmChannels: Int = 2, allowServer: Boolean = true): AudioRoute {
        if (stream == null) return AudioRoute.DecodePcm
        val bs = bitstreamOf(stream.codec)
        val profile = stream.profile?.lowercase().orEmpty()
        // DTS-HD MA carries a DTS core the sink may accept
        val effective = if (bs == Bitstream.DTS && profile.contains("ma")) Bitstream.DTS_HD else bs
        if (effective != null && effective in supported) return AudioRoute.Passthrough(effective)
        if (effective == Bitstream.DTS_HD && Bitstream.DTS in supported) return AudioRoute.Passthrough(Bitstream.DTS)
        val channels = stream.channels ?: 2
        return if (channels <= pcmChannels || !allowServer) AudioRoute.DecodePcm
        else if (Bitstream.AC3 in supported) AudioRoute.TranscodeAc3
        else AudioRoute.DecodePcm // nothing better: downmix locally
    }
}
