package app.bingepilot.core

import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class MediaVersionTest {
    private fun v(w: Int?, h: Int?) = MediaVersion("1", width = w, height = h)

    @Test fun fullHdAndOddRowsAreNotAbove() {
        assertFalse(v(1920, 1080).aboveFullHd)
        assertFalse(v(1920, 1082).aboveFullHd)
        assertFalse(v(1920, 1088).aboveFullHd)
        assertFalse(v(1440, 1080).aboveFullHd)
        assertFalse(v(null, null).aboveFullHd)
    }

    @Test fun twoKAndUpAreAbove() {
        assertTrue(v(3840, 2160).aboveFullHd)
        assertTrue(v(3840, 1600).aboveFullHd)
        assertTrue(v(2560, 1440).aboveFullHd)
        assertTrue(v(null, 2160).aboveFullHd)
    }
}
