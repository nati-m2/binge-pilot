package app.bingepilot.core

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioPolicyTest {
    // Sonos Amp over ARC: Dolby only
    private val sonos = setOf(Bitstream.AC3, Bitstream.EAC3)
    private fun s(codec: String, ch: Int, profile: String? = null) =
        Track(id = "1", type = TrackType.Audio, codec = codec, channels = ch, profile = profile)

    @Test fun dolbyPassesThrough() {
        assertEquals(AudioRoute.Passthrough(Bitstream.AC3), AudioPolicy.route(s("ac3", 6), sonos))
        assertEquals(AudioRoute.Passthrough(Bitstream.EAC3), AudioPolicy.route(s("eac3", 8), sonos))
    }

    @Test fun surroundOtherCodecsGoAc3() {
        assertEquals(AudioRoute.TranscodeAc3, AudioPolicy.route(s("truehd", 8), sonos))
        assertEquals(AudioRoute.TranscodeAc3, AudioPolicy.route(s("dca", 6, "ma"), sonos))
        assertEquals(AudioRoute.TranscodeAc3, AudioPolicy.route(s("aac", 6), sonos))
    }

    @Test fun stereoDecodesLocally() {
        assertEquals(AudioRoute.DecodePcm, AudioPolicy.route(s("aac", 2), sonos))
        assertEquals(AudioRoute.DecodePcm, AudioPolicy.route(s("opus", 2), sonos))
    }

    @Test fun noServerDecodesSurroundLocally() {
        assertEquals(AudioRoute.DecodePcm, AudioPolicy.route(s("aac", 6), sonos, allowServer = false))
        assertEquals(AudioRoute.DecodePcm, AudioPolicy.route(s("truehd", 8), sonos, allowServer = false))
        // Dolby still goes out as bitstream
        assertEquals(AudioRoute.Passthrough(Bitstream.AC3), AudioPolicy.route(s("ac3", 6), sonos, allowServer = false))
    }

    @Test fun dtsCoreWhenSupported() {
        val dts = sonos + Bitstream.DTS
        assertEquals(AudioRoute.Passthrough(Bitstream.DTS), AudioPolicy.route(s("dca", 8, "ma"), dts))
    }
}
