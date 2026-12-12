package app.bingepilot.desktop

import app.bingepilot.core.Marker
import app.bingepilot.core.MarkerType
import app.bingepilot.desktop.player.MpvEngine
import app.bingepilot.desktop.player.SkipLogic
import app.bingepilot.desktop.player.SkipPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerLogicTest {
    private val intro = Marker(MarkerType.Intro, 10_000, 70_000)

    @Test fun buttonModeNeverSkipsByItself() {
        val s = SkipLogic(listOf(intro), SkipPrefs())
        assertNull(s.update(9_000)); assertNull(s.button)
        assertNull(s.update(40_000)); assertNull(s.button!!.left)
        assertEquals(intro, s.press())
        assertNull(s.update(41_000)); assertNull(s.button)
    }

    @Test fun countdownStartsAtTheMarkerEvenWhenTheButtonIsEarly() {
        val s = SkipLogic(listOf(intro), SkipPrefs(intro = "auto", early = true))
        assertNull(s.update(8_500)); assertEquals(5, s.button!!.secs)
        assertNull(s.update(10_000)); assertEquals(1f, s.button!!.left!!, 0f)
        assertNull(s.update(14_900)); assertEquals(1, s.button!!.secs)
        assertEquals(intro, s.update(15_000)); assertNull(s.button)
    }

    @Test fun okCancelsTheCountdownThenSkips() {
        val s = SkipLogic(listOf(intro), SkipPrefs(intro = "auto"))
        s.update(10_000)
        assertNull(s.press())
        assertNull(s.update(30_000)); assertNotNull(s.button)
        assertEquals(intro, s.press())
    }

    @Test fun atOnceAndOff() {
        assertEquals(intro, SkipLogic(listOf(intro), SkipPrefs(intro = "auto", countdownSecs = 0)).update(10_000))
        val off = SkipLogic(listOf(intro), SkipPrefs(intro = "off"))
        assertNull(off.update(20_000)); assertNull(off.button)
    }

    @Test fun readsMpvTracks() {
        val t = MpvEngine.parseTracks("""[{"id":1,"type":"video","codec":"hevc"},
            {"id":1,"type":"audio","lang":"eng","codec":"eac3","demux-channel-count":6,"selected":true},
            {"id":2,"type":"sub","external":true,"external-filename":"http://x/s.srt","codec":"subrip"}]""")
        assertEquals(3, t.size)
        assertEquals(6, t[1].info.channels); assertEquals(true, t[1].selected); assertNull(t[1].url)
        assertEquals("http://x/s.srt", t[2].url)
        assertEquals(0, MpvEngine.parseTracks("junk").size)
    }

    @Test fun times() {
        assertEquals("2:03", formatTime(123_000)); assertEquals("1:02:03", formatTime(3_723_000))
        assertEquals("12.345", MpvEngine.seconds(12_345))
    }
}
