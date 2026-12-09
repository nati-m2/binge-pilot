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

    fun candidates(server: Resource): List<String> {
        val local = server.connections.filter { it.local && !it.relay && !it.ipv6 }
        // Plain http to the LAN address works even when the router blocks plex.direct DNS
        val plain = local.filter { it.address.isNotEmpty() }.map { "http://${it.address}:${it.port}" }
        return (local.map { it.uri } + plain).distinct()
    }

    suspend fun pick(server: Resource, timeoutMs: Long = 5000): String? {
        val uris = candidates(server)
        if (uris.isEmpty()) return null
        val token = server.accessToken
        return coroutineScope {
            val results = Channel<String?>(uris.size)
            val jobs = uris.map { uri -> async { results.send(if (ping(uri, token)) uri else null) } }
            val winner = withTimeoutOrNull(timeoutMs) {
                repeat(uris.size) { results.receive()?.let { return@withTimeoutOrNull it } }
                null
            }
            jobs.forEach { it.cancel() }
            winner
        }
    }

    suspend fun ping(uri: String, token: String?): Boolean = runCatching {
        val req = info.apply(Request.Builder(), token).url("$uri/identity").get().build()
        probe.newCall(req).await().use { it.isSuccessful }
    }.getOrDefault(false)
}
