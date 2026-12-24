package app.bingepilot.mobile

import app.bingepilot.AppContainer
import app.bingepilot.app
import app.bingepilot.data.Connections
import app.bingepilot.offline.Offline
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A server reached at an address typed by hand, besides the one found at home. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AddressTest {
    private lateinit var app: AppContainer
    private val servers = mutableListOf<MockWebServer>()

    @Before fun start() {
        java.security.Security.addProvider(MemoryKeys())
        app = RuntimeEnvironment.getApplication().app
        app.prefs.serverId = "mine"; app.prefs.serverName = "Home"; app.prefs.serverUri = "http://127.0.0.1:1"
        app.tokens.serverToken = "secret"
    }
    @After fun stop() = servers.forEach { it.shutdown() }

    private fun plex(id: String) = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setBody("""{"MediaContainer":{"machineIdentifier":"$id"}}""")
        }
        start(); servers += this
    }
    private fun MockWebServer.at() = url("/").toString().trimEnd('/')
    private fun MockWebServer.sawToken() = generateSequence { takeRequest(50, java.util.concurrent.TimeUnit.MILLISECONDS) }.any { "secret" in it.headers.toString() + it.path }

    @Test fun meanings() {
        assertEquals(listOf("http://100.64.0.7:32400"), addressesOf(" 100.64.0.7 ", 32400))
        assertEquals(listOf("http://100.64.0.7:8096"), addressesOf("100.64.0.7", 8096))
        assertEquals(listOf("http://box.example.ts.net:1234"), addressesOf("box.example.ts.net:1234/", 32400))
        assertEquals(listOf("https://plex.example.com", "https://plex.example.com:32400"), addressesOf("https://plex.example.com", 32400))
        assertTrue(addressesOf("  ", 32400).isEmpty())
        // Kept though nothing answers now: a site's own address as typed, else the server's port
        assertEquals("https://plex.example.com", likeliest(addressesOf("https://plex.example.com", 32400)))
        assertEquals("http://100.64.0.7:32400", likeliest(addressesOf("http://100.64.0.7", 32400)))
        assertEquals("http://100.64.0.7:32400", likeliest(addressesOf("100.64.0.7", 32400)))
    }

    @Test fun connects() = runBlocking {
        assertFalse(app.connectSaved())
        val vpn = plex("mine")
        app.setAddress(app.activeConnection()!!, vpn.at())
        assertTrue(app.connectSaved()); assertEquals(vpn.at(), app.serverAt)
        // The address found at home is kept for when it is there again
        assertEquals("http://127.0.0.1:1", app.prefs.serverUri)
        val kept = Connections.decode(app.tokens.connections!!).single { it.serverId == "mine" }
        assertEquals(vpn.at(), kept.address); assertEquals("http://127.0.0.1:1", kept.uri)

        // At home both may answer: the typed one was asked for
        val home = plex("mine"); app.prefs.serverUri = home.at()
        assertTrue(app.connectSaved()); assertEquals(vpn.at(), app.serverAt)
        // The typed one is silent here: the one at home
        vpn.shutdown()
        assertTrue(app.connectSaved()); assertEquals(home.at(), app.serverAt)
        // Back to automatic
        app.setAddress(app.activeConnection()!!, null); assertNull(app.activeConnection()!!.address)
    }

    /** Another network may have someone else's server at the same address: it never sees the token. */
    @Test fun strangers() = runBlocking {
        val stranger = plex("other")
        app.prefs.serverUri = stranger.at(); app.setAddress(app.activeConnection()!!, stranger.at())
        assertFalse(app.connectSaved()); assertNull(app.server)
        assertFalse(app.answers(app.activeConnection()!!, stranger.at())); assertFalse(stranger.sawToken())
        val mine = plex("mine")
        assertTrue(app.answers(app.activeConnection()!!, mine.at())); assertFalse(mine.sawToken())
    }

    /** The downloads go around every server that connects, and stay the same one through a reconnection. */
    @Test fun around() = runBlocking {
        val off = Offline.of(app.let { RuntimeEnvironment.getApplication() })
        val s = plex("mine"); app.prefs.serverUri = s.at()
        assertTrue(app.connectSaved()); assertSame(off.server, app.server); assertTrue(off.online.value); assertNotNull(off.server.live)
        val first = off.server.live
        assertTrue(app.connectSaved()); assertSame(off.server, app.server); assertNotSame(first, off.server.live)
    }
}
