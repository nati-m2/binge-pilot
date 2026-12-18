package app.bingepilot.core

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files

class ReportPostTest {
    /** A stand-in for the Apps Script web app: keeps bodies, answers with [status]; its redirect shows [output]. */
    private fun server(status: Int, got: MutableList<String>, output: String = "ok"): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/exec") { ex ->
                got += ex.requestBody.readBytes().toString(Charsets.UTF_8)
                if (status in 300..399) ex.responseHeaders.add("Location", "/echo?id=1")
                ex.sendResponseHeaders(status, -1); ex.close()
            }
            createContext("/echo") { ex ->
                val b = output.toByteArray()
                ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
            }
            start()
        }

    @Test fun aFailedScriptIsNotSent() {
        val s = server(302, mutableListOf(), "<html><body><div>Exception: Service invoked too many times</div></body></html>")
        try {
            assertFalse(ReportPost.send("http://127.0.0.1:${s.address.port}/exec", "Binge Pilot report BP-X"))
            assertEquals("script answered: Exception: Service invoked too many times", ReportPost.lastError)
        } finally { s.stop(0) }
    }

    @Test fun aRedirectCountsAsSent() {
        val got = mutableListOf<String>()
        val s = server(302, got)
        try {
            assertTrue(ReportPost.send("http://127.0.0.1:${s.address.port}/exec", "Binge Pilot report BP-AAAA\nשלום"))
            assertEquals(listOf("Binge Pilot report BP-AAAA\nשלום"), got)
        } finally { s.stop(0) }
    }

    @Test fun anErrorIsNotSent() {
        val s = server(500, mutableListOf())
        try {
            assertFalse(ReportPost.send("http://127.0.0.1:${s.address.port}/exec", "x"))
            assertEquals("HTTP 500", ReportPost.lastError)
        } finally { s.stop(0) }
    }

    @Test fun dedupeFoldsRunsAndSmallGroups() {
        val log = """
            12-14 23:35:22.335 11382 11413 E libc    : a
            12-14 23:35:22.336 11382 11413 E libc    : a
            12-14 23:35:22.337 11382 11413 E libc    : a
            12-14 23:35:24.635 11382 11471 I X: one
            12-14 23:35:24.636 11382 11471 I X: two
            12-14 23:35:34.760 11382 11413 I X: one
            12-14 23:35:34.761 11382 11413 I X: two
            12-14 23:36:11.852 11382 11382 E AndroidRuntime: FATAL
        """.trimIndent()
        assertEquals("""
            12-14 23:35:22.335 11382 11413 E libc    : a [×3]
            12-14 23:35:24.635 11382 11471 I X: one [×2]
            12-14 23:35:24.636 11382 11471 I X: two [×2]
            12-14 23:36:11.852 11382 11382 E AndroidRuntime: FATAL
        """.trimIndent(), BugReport.dedupe(log))
    }

    @Test fun playbackIssuesGroupByFormat() {
        PlaybackIssues.start(Files.createTempDirectory("issues").toFile())
        assertNull(PlaybackIssues.text())
        val hevc = MediaVersion("1", container = "mkv", videoCodec = "hevc", height = 2160, tracks = listOf(
            Track("v", TrackType.Video, codec = "hevc", profile = "main 10", bitDepth = 10, colorTransfer = "smpte2084"),
            Track("a", TrackType.Audio, codec = "truehd", channels = 8, selected = true)))
        val ts = MediaVersion("2", container = "mpegts", videoCodec = "h264", height = 1080)
        PlaybackIssues.record("device failed, server converts", hevc, "ERROR_CODE_DECODING_FAILED")
        PlaybackIssues.record("could not play", hevc, null)
        PlaybackIssues.record("could not play", ts, "ERROR_CODE_PARSING_CONTAINER_MALFORMED")
        val t = PlaybackIssues.text()!!
        assertTrue(t, t.contains("2× mkv · hevc main 10 2160p 10bit HDR10 · truehd 8ch"))
        assertTrue(t, t.contains("device failed, server converts ×1, could not play ×1"))
        assertTrue(t, t.contains("1× mpegts · h264 1080p"))
        assertTrue(t, t.contains("error: ERROR_CODE_PARSING_CONTAINER_MALFORMED"))
        // Latest first, by format: no titles
        val latest = t.substringAfter("Latest:")
        assertTrue(t, latest.indexOf("mpegts · h264 1080p · could not play") < latest.indexOf("device failed, server converts"))
        PlaybackIssues.clear()
        assertNull(PlaybackIssues.text())
    }

    @Test fun crumbsSurviveToTheNextStart() {
        val dir = Files.createTempDirectory("crumbs").toFile()
        Crumbs.start(dir)
        Crumbs.set("play", "mkv · hevc 2160p")
        Crumbs.set("translate", "opus he")
        Crumbs.set("translate", null)
        assertEquals("play: mkv · hevc 2160p", Crumbs.start(dir))
        assertEquals("", Crumbs.text())
    }

    @Test fun oldCrumbsLoseWhatWasPlaying() {
        // Written by an older version: the play line had the title
        val dir = Files.createTempDirectory("crumbs").toFile()
        java.io.File(dir, "crumbs.txt").writeText("play: Some Show · Pilot · mkv · hevc\ntranslate: opus he, 400 lines")
        assertEquals("translate: opus he, 400 lines", Crumbs.start(dir))
    }

    @Test fun oldPlaybackIssuesHideTheirTitles() {
        val dir = Files.createTempDirectory("issues").toFile()
        java.io.File(dir, "playback-issues.tsv").writeText("1700000000000\tcould not play\tmkv · hevc\tERROR_X\tSome Show · Pilot\n")
        PlaybackIssues.start(dir)
        val t = PlaybackIssues.text()!!
        assertTrue(t, t.contains("mkv · hevc · could not play"))
        assertFalse(t, t.contains("Some Show")); assertFalse(t, t.contains("Pilot"))
        PlaybackIssues.clear()
    }
}
