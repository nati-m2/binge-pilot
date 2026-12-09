package app.bingepilot.core

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class TrackMatcherTest {
    private fun audio(id: String, lang: String?, codec: String, ch: Int) =
        Track(id, TrackType.Audio, codec = codec, languageCode = lang, channels = ch)
    private fun sub(id: String, lang: String?, codec: String, forced: Boolean = false) =
        Track(id, TrackType.Subtitle, codec = codec, languageCode = lang, forced = forced)

    @Test fun engineWithoutInfoMapsByOrder() {
        val server = listOf(audio("1", "eng", "ac3", 6), audio("2", "heb", "aac", 2))
        assertEquals(mapOf(0 to 0, 1 to 1), TrackMatcher.match(server, listOf(TrackInfo(), TrackInfo())))
    }

    @Test fun languageWinsOverOrder() {
        // Engine lists Hebrew first (order differs from the server's)
        val server = listOf(audio("1", "eng", "eac3", 6), audio("2", "heb", "aac", 2))
        val engine = listOf(TrackInfo("he", "audio/mp4a-latm", 2), TrackInfo("en", "audio/eac3", 6))
        assertEquals(mapOf(0 to 1, 1 to 0), TrackMatcher.match(server, engine))
    }

    @Test fun sameLanguageSplitByCodec() {
        val server = listOf(audio("1", "eng", "truehd", 8), audio("2", "eng", "ac3", 6))
        val engine = listOf(TrackInfo("eng", "audio/ac3", 6), TrackInfo("eng", "audio/true-hd", 8))
        assertEquals(mapOf(0 to 1, 1 to 0), TrackMatcher.match(server, engine))
    }

    @Test fun forcedSubtitleKeptApart() {
        val server = listOf(sub("1", "eng", "srt", forced = true), sub("2", "eng", "srt"))
        val engine = listOf(TrackInfo("en", "application/x-subrip", forced = false), TrackInfo("en", "application/x-subrip", forced = true))
        assertEquals(mapOf(0 to 1, 1 to 0), TrackMatcher.match(server, engine))
    }

    @Test fun missingTrackStaysUnmatched() {
        // Server knows a Hebrew track the engine doesn't list
        val server = listOf(sub("1", "heb", "srt"), sub("2", "eng", "pgs"))
        val engine = listOf(TrackInfo("en", "application/pgs"))
        assertEquals(mapOf(1 to 0), TrackMatcher.match(server, engine))
    }

    @Test fun languageCodes() {
        assertEquals("heb", TrackMatcher.language("iw"))
        assertEquals("heb", TrackMatcher.language("he"))
        assertEquals("heb", TrackMatcher.language("heb"))
        assertEquals("eng", TrackMatcher.language("en-US"))
        assertNull(TrackMatcher.language("und"))
        assertNull(TrackMatcher.language(null))
    }
}
