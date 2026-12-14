package app.bingepilot.core

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files

class ReportQueueTest {
    /** A stand-in for the Apps Script web app: keeps bodies, answers with [status]. */
    private fun server(status: Int, got: MutableList<String>): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/exec") { ex ->
                got += ex.requestBody.readBytes().toString(Charsets.UTF_8)
                if (status in 300..399) ex.responseHeaders.add("Location", "http://127.0.0.1/echo")
                ex.sendResponseHeaders(status, -1); ex.close()
            }
            start()
        }

    private fun tmp(): File = Files.createTempDirectory("reports").toFile()

    @Test fun sentReportsLeaveTheQueue_aRedirectCountsAsSent() {
        val got = mutableListOf<String>()
        val s = server(302, got)
        try {
            val dir = tmp()
            val q = ReportQueue(dir, "http://127.0.0.1:${s.address.port}/exec")
            q.add("BP-AAAA", "Binge Pilot report BP-AAAA\nשלום")
            q.add("BP-BBBB", "Binge Pilot report BP-BBBB")
            assertEquals(2, q.flush())
            assertEquals(listOf("Binge Pilot report BP-AAAA\nשלום", "Binge Pilot report BP-BBBB"), got.sorted())
            assertTrue(dir.listFiles()!!.isEmpty())
        } finally { s.stop(0) }
    }

    @Test fun aFailedSendKeepsTheReport() {
        val s = server(500, mutableListOf())
        try {
            val dir = tmp()
            val q = ReportQueue(dir, "http://127.0.0.1:${s.address.port}/exec")
            q.add("BP-CCCC", "Binge Pilot report BP-CCCC")
            assertEquals(0, q.flush())
            assertEquals(1, dir.listFiles()!!.size)
        } finally { s.stop(0) }
    }

    @Test fun keepsOnlyTheNewestFew() {
        val dir = tmp()
        val q = ReportQueue(dir, "")
        repeat(8) { q.add("BP-$it", "r$it"); File(dir, "BP-$it.txt").setLastModified(1_000_000L + it * 1000) }
        assertEquals(5, dir.listFiles()!!.size)
        assertEquals(0, q.flush()) // no address: nothing sent, nothing lost
    }

    @Test fun crumbsSurviveToTheNextStart() {
        val dir = tmp()
        Crumbs.start(dir)
        Crumbs.set("play", "Sintel")
        Crumbs.set("translate", "opus he")
        Crumbs.set("translate", null)
        assertEquals("play: Sintel", Crumbs.start(dir))
        assertEquals("", Crumbs.text())
    }
}
