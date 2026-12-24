package app.bingepilot.plex

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class PlexAccountTest {
    private val asked = mutableListOf<String>()

    /** Runs the wait against a server that answers by [answer] (path, number of the request). */
    private fun wait(pins: List<Pin>, answer: (String, Int) -> MockResponse): String? = MockWebServer().use { server ->
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = synchronized(asked) {
                val id = request.path!!.substringAfterLast('/')
                asked += id
                answer(id, asked.size)
            }
        }
        server.start()
        val account = PlexAccount(OkHttpClient(), ClientInfo(clientId = "test-client"), server.url("").toString().trimEnd('/'))
        runBlocking { account.awaitLink(pins, every = 1, pause = 1) }
    }

    private fun open(id: String) = MockResponse().setBody("""{"id":$id,"code":"ABCD","authToken":null}""")
    private fun linked(id: String) = MockResponse().setBody("""{"id":$id,"code":"ABCD","authToken":"tok$id"}""")

    @Test fun pinsAreAskedInTurn() {
        assertEquals("tok2", wait(listOf(Pin(1, "ABCD"), Pin(2, "long"))) { id, n -> if (n == 4) linked(id) else open(id) })
        assertEquals(listOf("1", "2", "1", "2"), asked)
    }

    @Test fun limitAndServerErrorsDontEndTheSignIn() {
        assertEquals("tok1", wait(listOf(Pin(1, "ABCD"))) { id, n ->
            when (n) { 1 -> open(id); 2, 3 -> MockResponse().setResponseCode(429); 4 -> MockResponse().setResponseCode(500); else -> linked(id) }
        })
    }

    @Test fun expiredPinsEndIt() {
        assertNull(wait(listOf(Pin(1, "ABCD"), Pin(2, "long"))) { _, _ -> MockResponse().setResponseCode(404) })
        assertEquals(listOf("1", "2"), asked)
        assertNull(wait(listOf(Pin(1, "ABCD", expiresIn = 0))) { id, _ -> open(id) })
    }
}
