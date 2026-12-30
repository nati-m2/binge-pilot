package app.bingepilot.core

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import kotlin.random.Random

class TestersTest {
    @Test fun codes() {
        val codes = List(2000) { Testers.newCode(Random(it)) }
        assertTrue(codes.all { Regex("[2-9A-HJKMNP-TV-Z]{8}").matches(it) }); assertEquals(2000, codes.toSet().size)
        assertEquals("K7QF-2MXP", Testers.shown("K7QF2MXP"))
    }

    /** The script's answer comes after a redirect; anything but true or false says nothing of the list. */
    @Test fun asking() {
        var answer = "true"; var status = 200; val asked = mutableListOf<String>()
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/exec") { ex ->
                asked += "${ex.requestMethod} ${ex.requestURI.query}"
                ex.responseHeaders.add("Location", "/echo"); ex.sendResponseHeaders(302, -1); ex.close()
            }
            createContext("/echo") { ex -> val b = answer.toByteArray(); ex.sendResponseHeaders(status, b.size.toLong()); ex.responseBody.use { it.write(b) } }
            start()
        }
        val url = "http://127.0.0.1:${s.address.port}/exec"
        try {
            assertTrue(Testers.ask(url, "K7QF2MXP")); assertEquals(listOf("GET tester=K7QF2MXP"), asked)
            answer = "false\n"; assertFalse(Testers.ask(url, "K7QF2MXP"))
            answer = "<html><body>Script function not found: doGet</body></html>"; assertTrue(runCatching { Testers.ask(url, "K7QF2MXP") }.isFailure)
            answer = "true"; status = 500; assertTrue(runCatching { Testers.ask(url, "K7QF2MXP") }.isFailure)
        } finally { s.stop(0) }
        assertTrue("offline", runCatching { Testers.ask(url, "K7QF2MXP") }.isFailure)
        assertTrue("a build with no address", runCatching { Testers.ask("", "K7QF2MXP") }.isFailure)
    }
}
