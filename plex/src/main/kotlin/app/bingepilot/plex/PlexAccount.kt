package app.bingepilot.plex

import kotlinx.serialization.builtins.ListSerializer
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** plex.tv: PIN login and server discovery. */
class PlexAccount(
    private val http: OkHttpClient,
    private val info: ClientInfo,
    private val baseUrl: String = "https://plex.tv",
) {
    /**
     * Short 4-char code for plex.tv/link; [strong] makes the long code that the
     * sign-in page ([authUrl]) takes, used by the QR code.
     */
    suspend fun createPin(strong: Boolean = false): Pin {
        val req = info.apply(Request.Builder(), null)
            .url("$baseUrl/api/v2/pins" + if (strong) "?strong=true" else "")
            .post(FormBody.Builder().build())
            .build()
        return PlexJson.decodeFromString(Pin.serializer(), http.fetch(req))
    }

    /** Plex sign-in page for a strong pin: email, Google, Apple... then the pin is linked. */
    fun authUrl(pin: Pin): String {
        fun enc(v: String) = java.net.URLEncoder.encode(v, "UTF-8").replace("+", "%20")
        // Kept short (~100 chars) so the QR code has big cells: readable from the couch.
        // The page names the app from the pin itself.
        return "https://app.plex.tv/auth#?clientID=${enc(info.clientId)}&code=${enc(pin.code)}"
    }

    /** Returns the pin; authToken is set once the user linked it. */
    suspend fun checkPin(id: Long): Pin {
        val req = info.apply(Request.Builder(), null).url("$baseUrl/api/v2/pins/$id").get().build()
        return PlexJson.decodeFromString(Pin.serializer(), http.fetch(req))
    }

    suspend fun user(token: String): PlexUser {
        val req = info.apply(Request.Builder(), token).url("$baseUrl/api/v2/user").get().build()
        return PlexJson.decodeFromString(PlexUser.serializer(), http.fetch(req))
    }

    /** Plex Home members; a lone account lists just itself. */
    suspend fun homeUsers(token: String): List<HomeUser> {
        val req = info.apply(Request.Builder(), token).url("$baseUrl/api/v2/home/users").get().build()
        return PlexJson.decodeFromString(HomeUsers.serializer(), http.fetch(req)).users
    }

    /** Switches to a Home member and returns that profile's account token; a wrong [pin] fails (HTTP 401/403). */
    suspend fun switchUser(token: String, uuid: String, pin: String?): String {
        val url = "$baseUrl/api/v2/home/users/$uuid/switch".toHttpUrl().newBuilder()
            .apply { if (pin != null) addQueryParameter("pin", pin) }.build()
        val req = info.apply(Request.Builder(), token).url(url).post(FormBody.Builder().build()).build()
        return PlexJson.decodeFromString(SwitchedUser.serializer(), http.fetch(req)).authToken
            ?: throw IllegalStateException("no token for this profile")
    }

    suspend fun servers(token: String): List<Resource> {
        val url = "$baseUrl/api/v2/resources".toHttpUrl().newBuilder()
            .addQueryParameter("includeHttps", "1")
            .addQueryParameter("includeRelay", "0")
            .build()
        val req = info.apply(Request.Builder(), token).url(url).get().build()
        return PlexJson.decodeFromString(ListSerializer(Resource.serializer()), http.fetch(req))
            .filter { it.isServer }
    }
}
