package app.bingepilot.plex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlexGdmTest {
    @Test fun parsesServerReply() {
        val r = "HTTP/1.0 200 OK\r\nContent-Type: plex/media-server\r\nResource-Identifier: abc123\r\n" +
            "Name: vault\r\nPort: 32400\r\nVersion: 1.40\r\n\r\n"
        assertEquals(GdmServer("abc123", "vault", "192.168.0.7", 32400), PlexGdm.parse(r, "192.168.0.7"))
    }

    @Test fun ignoresPlayers() {
        val r = "HTTP/1.0 200 OK\r\nContent-Type: plex/media-player\r\nResource-Identifier: x\r\n\r\n"
        assertNull(PlexGdm.parse(r, "192.168.0.9"))
    }
}
