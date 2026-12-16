package app.bingepilot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BugReportTest {
    @Test fun scrub() {
        val s = BugReport.scrub("""GET http://10.0.0.5:32400/library/x?X-Plex-Token=AbCdEf1234567890xyz&a=1
            |{"authToken":"zzzzzzzzzzzzzzzzzz"} Authorization: Bearer abc.def
            |https://192-168-0-7.0123456789abcdef0123456789abcdef.plex.direct:32400 mail me@example.com""".trimMargin())
        assertFalse(s.contains("AbCdEf1234567890xyz")); assertFalse(s.contains("zzzzzzzz")); assertFalse(s.contains("abc.def"))
        assertFalse(s.contains("0123456789abcdef0123456789abcdef")); assertFalse(s.contains("me@example.com"))
        assertTrue(s.contains("X-Plex-Token=<token>&a=1")); assertTrue(s.contains("192-168-0-7.<id>.plex.direct"))
        assertFalse(s.contains("10.0.0.5")); assertTrue(s.contains("http://<ip>:32400/library"))
        val net = BugReport.scrub("ConnectException: failed to connect to /192.168.1.25 (port 32400) · Android 11 · v0.3.13 · 1.2.3")
        assertEquals("ConnectException: failed to connect to /<ip> (port 32400) · Android 11 · v0.3.13 · 1.2.3", net)
    }

    @Test fun code() {
        val c = BugReport.code(java.util.Random(1))
        assertTrue(Regex("BP-[2-9A-HJ-NP-Z]{4}").matches(c))
    }

    @Test fun build() {
        val r = BugReport.build("BP-AAAA", listOf("App" to "0.3.6"), " it froze ", null, "x".repeat(BugReport.MAX_LOG + 10))
        assertTrue(r.startsWith("Binge Pilot report BP-AAAA\nApp: 0.3.6\n\n== What happened ==\nit froze\n"))
        assertEquals(BugReport.MAX_LOG, r.substringAfter("== Log ==\n…").trimEnd().length)
    }
}
