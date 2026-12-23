package app.bingepilot.plex

import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Home network only: tries the server's local, non-relay connections in
 * parallel and returns the first one that answers /identity.
 */
class ConnectionPicker(http: OkHttpClient, private val info: ClientInfo) {
    private val probe = http.newBuilder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()
    private val farProbe = http.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    fun candidates(server: Resource): List<String> {
        val local = server.connections.filter { it.local && !it.relay && !it.ipv6 }
        // Plain http to the LAN address works even when the router blocks plex.direct DNS
        val plain = local.filter { it.address.isNotEmpty() }.map { "http://${it.address}:${it.port}" }
        return (local.map { it.uri } + plain).distinct()
    }

    suspend fun pick(server: Resource, timeoutMs: Long = 5000): String? {
        val uris = candidates(server)
        if (uris.isEmpty()) return null
        return coroutineScope {
            val results = Channel<String?>(uris.size)
            val jobs = uris.map { uri -> async { results.send(if (isAt(uri, server.clientIdentifier)) uri else null) } }
            val winner = withTimeoutOrNull(timeoutMs) {
                repeat(uris.size) { results.receive()?.let { return@withTimeoutOrNull it } }
                null
            }
            jobs.forEach { it.cancel() }
            winner
        }
    }

    /**
     * Whether server [id] is the one answering at [uri]. Asked without a token: on another network the same
     * address may be someone else's server. [far]: more time, for an address outside the home network.
     */
    suspend fun isAt(uri: String, id: String, far: Boolean = false): Boolean {
        val there = identity(uri, far) ?: return false
        return there == id || "://" in id // a server saved by its address, which gave no id
    }

    /** The id of the Plex server at [uri]; null when none answers there. */
    suspend fun identity(uri: String, far: Boolean = true): String? = runCatching {
        val req = info.apply(Request.Builder(), null).url("$uri/identity").get().build()
        MACHINE.find((if (far) farProbe else probe).fetch(req))?.groupValues?.get(1)
    }.getOrNull()

    private companion object {
        val MACHINE = Regex("machineIdentifier\"?\\s*[:=]\\s*\"([^\"]+)\"")
    }
}
