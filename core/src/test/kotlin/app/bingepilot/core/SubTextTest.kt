package app.bingepilot.core

import org.junit.Test
import org.junit.Assert.assertEquals

class SubTextTest {
    @Test fun srt() {
        val c = SubText.parse("1\r\n00:00:08,470 --> 00:00:11,940\r\n<i>\"A mystical potion</i>\r\nthat cures all.\"\r\n\r\n2\r\n00:01:02,5 --> 00:01:04,000\r\nHi\r\n")
        assertEquals(2, c.size)
        assertEquals(8470L, c[0].startMs); assertEquals("\"A mystical potion\nthat cures all.\"", c[0].text)
        assertEquals(62500L, c[1].startMs)
    }

    @Test fun vttAndAss() {
        assertEquals(4856L, SubText.parse("WEBVTT\n\n00:04.856 --> 00:06.000 line:90%\nHello\n").single().startMs)
        val a = SubText.parse("[Events]\nDialogue: 0,0:00:04.85,0:00:08.29,Default,,0,0,0,,{\\i1}Up\\Nthere, ok\n")
        assertEquals("Up\nthere, ok", a.single().text); assertEquals(4850L, a.single().startMs)
    }

    @Test fun roundTrip() {
        val c = listOf(SubText.Cue(3_723_004, 3_725_000, "שלום"))
        assertEquals("1\n01:02:03,004 --> 01:02:05,000\nשלום\n", SubText.toSrt(c))
        assertEquals(c, SubText.parse(SubText.toSrt(c)))
    }

    @Test fun ltrOrder() {
        assertEquals("?מי אתה", SubText.ltrOrder("מי אתה?"))
        assertEquals("!ליין-", SubText.ltrOrder("-ליין!"))
        assertEquals(".\"שיקוי מיסטי\"", SubText.ltrOrder("\"שיקוי מיסטי\"."))
        assertEquals("...בפרקים הקודמים", SubText.ltrOrder("בפרקים הקודמים..."))
        assertEquals("D-Rank שער", SubText.ltrOrder("D-Rank שער"))
    }

    @Test fun tidyAndWrap() {
        assertEquals("הו, כן!", SubText.tidy("ללא שם: הו, כן!"))
        assertEquals("go back to that castle", SubText.flat("go back to\n that castle"))
        assertEquals("אבל לחזור לטירה\nהזאת כפי שאני עכשיו", SubText.wrap("אבל לחזור לטירה הזאת כפי שאני עכשיו", 30))
    }
}
