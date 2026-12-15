package app.bingepilot.jellyfin

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/** A Jellyfin server that answered on the local network. */
data class FoundServer(val id: String, val name: String, val address: String)

@Serializable
private data class Reply(
    @SerialName("Address") val address: String? = null,
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String? = null,
)

/** Jellyfin's LAN discovery: a UDP broadcast to port 7359, servers reply with JSON by unicast. */
object JellyfinDiscovery {
    private const val PORT = 7359
    private const val MESSAGE = "Who is JellyfinServer?"

    suspend fun discover(timeoutMs: Int = 1500): List<FoundServer> = withContext(Dispatchers.IO) {
        val found = linkedMapOf<String, FoundServer>()
        runCatching {
            DatagramSocket().use { s ->
                s.broadcast = true
                s.soTimeout = 250
                val msg = MESSAGE.toByteArray()
                runCatching { s.send(DatagramPacket(msg, msg.size, InetAddress.getByName("255.255.255.255"), PORT)) }
                val buf = ByteArray(4096)
                val end = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < end) {
                    val p = DatagramPacket(buf, buf.size)
                    try { s.receive(p) } catch (_: SocketTimeoutException) { continue }
                    parse(String(p.data, 0, p.length), p.address.hostAddress ?: continue)?.let { found.putIfAbsent(it.id, it) }
                }
            }
        }
        found.values.toList()
    }

    /**
     * One reply; null unless it names a server. [host] is the sender, used when the reply has no address,
     * or when the address is one only the server itself can reach (a Docker server on host network says
     * http://127.0.0.1:8096 or http://[::1]:8096 until a published URL is set).
     */
    fun parse(reply: String, host: String): FoundServer? {
        val r = runCatching { JfJson.decodeFromString(Reply.serializer(), reply) }.getOrNull() ?: return null
        val id = r.id?.takeIf { it.isNotBlank() } ?: return null
        val sender = if (':' in host) "[$host]" else host
        val given = r.address?.takeIf { it.startsWith("http") }?.trimEnd('/')
        val address = given?.let { withReachableHost(it, sender) } ?: "http://$sender:8096"
        return FoundServer(id, r.name ?: host, address)
    }

    /** [url] with its host swapped for [sender] when that host is loopback, unspecified or link-local. */
    private fun withReachableHost(url: String, sender: String): String {
        val u = runCatching { java.net.URI(url) }.getOrNull() ?: return url
        val h = u.host?.removeSurrounding("[", "]") ?: return url
        val local = h.equals("localhost", true) || (isIpLiteral(h) && runCatching {
            InetAddress.getByName(h).run { isLoopbackAddress || isAnyLocalAddress || isLinkLocalAddress }
        }.getOrDefault(false))
        if (!local) return url
        val port = if (u.port > 0) ":${u.port}" else ""
        return "${u.scheme}://$sender$port${u.rawPath.orEmpty()}".trimEnd('/')
    }

    // Literal only, so a host name is never looked up here.
    private fun isIpLiteral(h: String) = ':' in h || h.all { it.isDigit() || it == '.' }
}
