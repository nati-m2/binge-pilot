package app.bingepilot.plex

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class ConnectionPickerTest {
    private val info = ClientInfo(clientId = "c")
    private val picker = ConnectionPicker(OkHttpClient(), info)

    @Test fun skipsRemoteAndRelay() {
        val r = Resource(name = "S", clientIdentifier = "x", provides = "server", connections = listOf(
            Connection(address = "192.168.0.10", port = 32400, uri = "https://192-168-0-10.abc.plex.direct:32400", local = true),
            Connection(address = "8.8.8.8", uri = "https://remote", local = false),
            Connection(address = "1.1.1.1", uri = "https://relay", local = true, relay = true),
        ))
        assertEquals(listOf("https://192-168-0-10.abc.plex.direct:32400", "http://192.168.0.10:32400"),
            picker.candidates(r))
    }

    @Test fun picksTheOneThatAnswers() = runBlocking {
        val good = MockWebServer().apply { enqueue(MockResponse().setBody("{}")); start() }
        val dead = "http://127.0.0.1:1"
        val goodUri = good.url("/").toString().trimEnd('/')
        val r = Resource(name = "S", clientIdentifier = "x", provides = "server", accessToken = "t", connections = listOf(
            Connection(uri = dead, local = true), Connection(uri = goodUri, local = true)))
        assertEquals(goodUri, picker.pick(r))
        good.shutdown()
    }

    @Test fun noneAnswers() = runBlocking {
        val r = Resource(name = "S", clientIdentifier = "x", provides = "server",
            connections = listOf(Connection(uri = "http://127.0.0.1:1", local = true)))
        assertNull(picker.pick(r))
    }
}
