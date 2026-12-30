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
        assertTrue(s.contains("X-Plex-Token=<token>&a=1"))
        assertFalse(s.contains("10.0.0.5")); assertTrue(s, s.contains("http://<ip>:32400/library"))
        val net = BugReport.scrub("ConnectException: failed to connect to /192.168.1.25 (port 32400) · Android 11 · v0.3.13 · 1.2.3")
        assertEquals("ConnectException: failed to connect to /<ip> (port 32400) · Android 11 · v0.3.13 · 1.2.3", net)
    }

    @Test fun plexDirectLosesTheWholeHost() {
        // The dashed address can be a public one: none of it stays
        val s = BugReport.scrub("https://203-0-113-9.0123456789abcdef0123456789abcdef.plex.direct:32400/identity " +
            "and 2001-db8--5.fedcba9876543210fedcba9876543210.plex.direct")
        assertEquals("https://<host>.plex.direct:32400/identity and <host>.plex.direct", s)
    }

    @Test fun hostNamesInUrlsAndErrors() {
        val jf = BugReport.scrub("""java.net.UnknownHostException: Unable to resolve host "jellyfin.example.com": No address associated with hostname""")
        assertEquals("""java.net.UnknownHostException: Unable to resolve host "<host>": No address associated with hostname""", jf)
        assertEquals("GET https://<host>:8096/Videos/abc/stream?static=true&api_key=<token>",
            BugReport.scrub("GET https://media.example.com:8096/Videos/abc/stream?static=true&api_key=0123456789abcdef"))
        assertEquals("java.net.UnknownHostException: <host>: Name or service not known",
            BugReport.scrub("java.net.UnknownHostException: nas.lan: Name or service not known"))
        assertEquals("failed to connect to <host>/<ip> (port 8096) from /<ip> (port 41234) after 10000ms",
            BugReport.scrub("failed to connect to media.example.com/203.0.113.9 (port 8096) from /192.168.0.20 (port 41234) after 10000ms"))
        assertEquals("javax.net.ssl.SSLPeerUnverifiedException: Hostname <host> not verified",
            BugReport.scrub("javax.net.ssl.SSLPeerUnverifiedException: Hostname media.example.com not verified"))
        assertEquals("http://<user>@<host>/x", BugReport.scrub("http://bob:secret@nas.lan/x"))
        // The app's own public services stay: they say which part failed
        val pub = "https://plex.tv/api/v2/user https://api.github.com/repos/x/releases/latest https://api.opensubtitles.com/api/v1/login http://127.0.0.1:41000/x"
        assertEquals(pub, BugReport.scrub(pub))
    }

    @Test fun ipv6() {
        assertEquals("http://<ip>:8096/System/Info", BugReport.scrub("http://[2001:db8::1]:8096/System/Info"))
        assertEquals("failed to connect to /<ip> (port 32400)", BugReport.scrub("failed to connect to /fe80::1c2b:3ff:fe4a:61%wlan0 (port 32400)"))
        assertEquals("from <ip> and <ip>.", BugReport.scrub("from 2001:0db8:0000:0000:0000:ff00:0042:8329 and ::ffff:192.168.0.7."))
    }

    @Test fun savedNamesAndHostsGoWhereverTheyAppear() {
        val known = listOf("http://media.example.com:8096", "Living Room Server", "Dana", "דנה", "nas", "abcdef0123456789")
        val s = BugReport.scrub("""connected to Living Room Server at media.example.com, profile Dana (DANA), דנה צופה
            |media.example.com:8096 timeout; dir \\nas\share; server id abcdef0123456789""".trimMargin(), known)
        assertEquals("""connected to <name> at <host>, profile <name> (<name>), <name> צופה
            |<host>:8096 timeout; dir \\<name>\share; server id <name>""".trimMargin(), s)
        // Too short or plain numbers: not taken out (they would cut versions and code)
        assertEquals("v1.2.3 at 12:34:56", BugReport.scrub("v1.2.3 at 12:34:56", listOf("12", "1.2", "TV")))
    }

    @Test fun savedAddressesKeepTheirKind() {
        val known = listOf("https://203-0-113-140.0123456789abcdef0123456789abcdef.plex.direct:32400", "http://[2001:db8::7]:8096", "Dana", "name", "host")
        val s = BugReport.scrub("at 203-0-113-140.0123456789abcdef0123456789abcdef.plex.direct:32400, 2001:db8::7, Dana, name and host", known)
        assertEquals("at <host>.plex.direct:32400, <ip>, <name>, <name> and <name>", s)
    }

    @Test fun timesWithoutZoneNames() {
        // A crash file from an older version: java.util.Date's text names the zone
        assertEquals("Fri Dec 18 21:04:20 2026 · 0.4.5 · thread main", BugReport.scrub("Fri Dec 18 21:04:20 IST 2026 · 0.4.5 · thread main"))
        assertEquals("Fri Dec 18 21:04:20 2026", BugReport.scrub("Fri Dec 18 21:04:20 GMT+02:00 2026"))
        val t = BugReport.time(1_766_084_660_000)
        assertTrue(t, Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d(:\d\d)?([+-]\d\d:\d\d|Z)""").matches(t))
        assertEquals(t, BugReport.scrub(t))
    }

    @Test fun userFoldersInPaths() {
        assertEquals("""C:\Users\<user>\AppData\Roaming\BingePilot\settings.properties""",
            BugReport.scrub("""C:\Users\Jane Doe\AppData\Roaming\BingePilot\settings.properties"""))
        assertEquals("/home/<user>/.config/x and C:/Users/Public/x", BugReport.scrub("/home/jane/.config/x and C:/Users/Public/x"))
    }

    @Test fun whatMustNotChange() {
        val keep = """Binge Pilot 0.4.5 (4051234) · Android 11 (API 30) · 1.2.3 · 10.0.19045
            |12-18 01:24:20.123  4321  4400 W Media3Engine: playback error ERROR_CODE_DECODING_FAILED
            |	at app.bingepilot.player.Media3Engine.open(Media3Engine.kt:212)
            |	at kotlinx.coroutines.DispatchedTask.run(DispatchedTask.kt:108)
            |java.lang.IllegalStateException: no track · String::class · 00:01:30.500 · 12:34:56
            |mkv · hevc main 10 2160p 10bit HDR10 · truehd 8ch · 2400 MB · DV7
            |file:///data/user/0/app.bingepilot/files/store/123.srt · java.io.FileNotFoundException: /data/user/0/app.bingepilot/files/x
            |Failed to connect to the server · host lookup took 20ms""".trimMargin()
        assertEquals(keep, BugReport.scrub(keep, listOf("Dana", "media.example.com")))
    }

    @Test fun settingsFromAnAllowlist() {
        val all = mapOf<String, Any?>(
            "lang" to "he", "speakers" to 2, "autoNext" to true, "subLangs" to "he,en",
            "serverId" to "abc", "serverName" to "Home", "serverUri" to "http://10.0.0.5:32400", "clientId" to "uuid",
            "jellyfinUser" to "dana", "profileName" to "Dana", "filter_7" to "unwatched", "sort_abc:7" to "added",
            "sections_abc/def" to setOf("1", "2"), "order_abc" to "1,2", "somethingNew" to "x",
            "subsOff" to setOf("abc:1", "abc:2"), "mtOff" to "abc:9", // the PC keeps a set as "a,b"
        )
        assertEquals("autoNext=true, lang=he, speakers=2, subLangs=he,en, mtOff=<1 item>, subsOff=<2 items>", ReportPrivacy.settings(all))
    }

    @Test fun buildTakesOutKnownNames() {
        val r = BugReport.build("BP-AAAA", listOf("App" to "0.4.5"), null, null, "W BingePilot: player call failed: Living Room timeout",
            listOf("Before the last start, the app was" to "play: mkv · hevc"), private = listOf("Living Room"))
        assertTrue(r, r.contains("player call failed: <name> timeout")); assertFalse(r.contains("Living Room"))
        assertTrue(r.contains("play: mkv · hevc"))
    }

    @Test fun code() {
        val c = BugReport.code(java.util.Random(1))
        assertTrue(Regex("BP-[2-9A-HJ-NP-Z]{4}").matches(c))
    }

    @Test fun theDeviceCodeStays() {
        // The developer reads it in the mail, which shows the start of the report
        val shown = Testers.shown("K7QF2MXP")
        val r = BugReport.build("BP-AAAA", listOf("Device code" to shown, "App" to "0.9.1"), null, null, "x", private = listOf("Living Room"))
        assertEquals("Device code: K7QF-2MXP", r.lines()[1])
    }

    @Test fun build() {
        val r = BugReport.build("BP-AAAA", listOf("App" to "0.3.6"), " it froze ", null, "x".repeat(BugReport.MAX_LOG + 10))
        assertTrue(r.startsWith("Binge Pilot report BP-AAAA\nApp: 0.3.6\n\n== What happened ==\nit froze\n"))
        assertEquals(BugReport.MAX_LOG, r.substringAfter("== Log ==\n…").trimEnd().length)
    }
}
