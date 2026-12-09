package app.bingepilot.plex

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/** A server that answered a GDM search on the local network. */
data class GdmServer(val id: String, val name: String, val host: String, val port: Int) {
    val uri get() = "http://$host:$port"
}

/** Plex "G'Day Mate" discovery: UDP M-SEARCH to port 32414, servers reply by unicast. */
object PlexGdm {
    private const val PORT = 32414
    private val TARGETS = listOf("239.0.0.250", "255.255.255.255")

    suspend fun discover(timeoutMs: Int = 1500): List<GdmServer> = withContext(Dispatchers.IO) {
        val found = linkedMapOf<String, GdmServer>()
        runCatching {
            DatagramSocket().use { s ->
                s.broadcast = true
                s.soTimeout = 250
                val msg = "M-SEARCH * HTTP/1.1\r\n\r\n".toByteArray()
                for (t in TARGETS) runCatching {
                    s.send(DatagramPacket(msg, msg.size, InetAddress.getByName(t), PORT))
                }
                val buf = ByteArray(4096)
                val end = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < end) {
                    val p = DatagramPacket(buf, buf.size)
                    try { s.receive(p) } catch (_: SocketTimeoutException) { continue }
                    parse(String(p.data, 0, p.length), p.address.hostAddress ?: continue)
                        ?.let { found.putIfAbsent(it.id, it) }
                }
            }
        }
        found.values.toList()
    }

    /** Parses one reply; null unless it is a media server. */
    fun parse(reply: String, host: String): GdmServer? {
        val lines = reply.lineSequence().map { it.trim() }.toList()
        if (lines.firstOrNull()?.contains("200") != true) return null
        val h = lines.drop(1).mapNotNull { l ->
            val i = l.indexOf(':')
            if (i <= 0) null else l.substring(0, i).trim().lowercase() to l.substring(i + 1).trim()
        }.toMap()
        if (h["content-type"]?.contains("plex/media-server") != true) return null
        val id = h["resource-identifier"] ?: return null
        val port = h["port"]?.toIntOrNull() ?: 32400
        return GdmServer(id, h["name"] ?: host, host, port)
    }
}
