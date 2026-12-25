package app.bingepilot.plex

import app.bingepilot.core.ServerError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class PlexException(code: Int, message: String) : ServerError(code, message)

internal val PlexJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
}

/** Cancellable suspend wrapper around OkHttp's async call. */
internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }
        override fun onResponse(call: Call, response: Response) = cont.resume(response)
    })
}

// Body read is blocking I/O: keep it off the caller's (main) thread.
internal suspend fun okhttp3.OkHttpClient.fetch(request: Request): String = withContext(Dispatchers.IO) {
    newCall(request).await().use { r ->
        val body = r.body?.string().orEmpty()
        if (!r.isSuccessful) throw PlexException(r.code, "HTTP ${r.code} ${request.url.encodedPath}")
        body
    }
}

internal suspend fun okhttp3.OkHttpClient.fetchBytes(request: Request): ByteArray = withContext(Dispatchers.IO) {
    newCall(request).await().use { r ->
        if (!r.isSuccessful) throw PlexException(r.code, "HTTP ${r.code} ${request.url.encodedPath}")
        r.body?.bytes() ?: ByteArray(0)
    }
}

/** Static identity of this client, sent as X-Plex-* headers. */
data class ClientInfo(
    val clientId: String,
    val product: String = "Binge Pilot",
    val version: String = "0.1",
    val platform: String = "Android",
    val platformVersion: String = "",
    val device: String = "Android TV",
    val deviceName: String = "Binge Pilot",
) {
    fun apply(b: Request.Builder, token: String?): Request.Builder = b
        .header("Accept", "application/json")
        .header("X-Plex-Product", product)
        .header("X-Plex-Version", version)
        .header("X-Plex-Client-Identifier", clientId)
        .header("X-Plex-Platform", platform)
        .header("X-Plex-Platform-Version", platformVersion)
        .header("X-Plex-Device", device)
        .header("X-Plex-Device-Name", deviceName)
        .apply { if (token != null) header("X-Plex-Token", token) }
}
