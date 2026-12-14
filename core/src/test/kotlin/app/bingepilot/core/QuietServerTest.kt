package app.bingepilot.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Proxy

class QuietServerTest {
    @Test fun holdsBackPositionsAndWatchedOnly() = runBlocking {
        val calls = mutableListOf<String>()
        // Any call that reaches the real server is recorded
        val real = Proxy.newProxyInstance(MediaServer::class.java.classLoader, arrayOf(MediaServer::class.java)) { _, m, _ ->
            calls += m.name; when (m.returnType) { String::class.java -> "x"; else -> null }
        } as MediaServer
        val held = mutableListOf<String>()
        val q = QuietServer(real) { held += it }
        val item = Item(id = "7", type = ItemType.Movie, title = "t")
        q.report(item, PlayState.Playing, 1000, 2000)
        q.setWatched("7", true)
        assertEquals(emptyList<String>(), calls)
        assertEquals(listOf("report Playing 7", "watched 7 true"), held)
        q.name // everything else goes through
        assertEquals(listOf("getName"), calls)
    }
}
