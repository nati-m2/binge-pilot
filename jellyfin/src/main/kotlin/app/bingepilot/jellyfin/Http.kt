package app.bingepilot.jellyfin

import app.bingepilot.core.ServerError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class JellyfinException(code: Int, message: String) : ServerError(code, message)

internal val JfJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
}

internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }
        override fun onResponse(call: Call, response: Response) = cont.resume(response)
    })
}

internal suspend fun OkHttpClient.fetch(request: Request): String = withContext(Dispatchers.IO) {
    newCall(request).await().use { r ->
        val body = r.body?.string().orEmpty()
        if (!r.isSuccessful) throw JellyfinException(r.code, "HTTP ${r.code} ${request.url.encodedPath}")
        body
    }
}

/** This client as Jellyfin sees it: one device per [deviceId], shown on the server's dashboard. */
data class JellyfinClient(
    val deviceId: String,
    val client: String = "Binge Pilot",
    val version: String = "0.1",
    val device: String = "Android TV",
) {
    /** The `Authorization: MediaBrowser ...` value; [token] is null before sign-in. */
    fun authorization(token: String?): String {
        fun q(v: String) = "\"" + v.replace("\"", "'").replace(",", " ") + "\""
        return "MediaBrowser Client=${q(client)}, Device=${q(device)}, DeviceId=${q(deviceId)}, Version=${q(version)}" +
            (token?.let { ", Token=${q(it)}" } ?: "")
    }

    fun apply(b: Request.Builder, token: String?): Request.Builder = b
        .header("Accept", "application/json")
        .header("Authorization", authorization(token))
}
