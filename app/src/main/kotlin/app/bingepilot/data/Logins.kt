package app.bingepilot.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.Json

/**
 * One sign-in kept on this device: a Plex server (as the account's current Home profile) or a Jellyfin
 * server as one user. The profiles screen lists them all; picking one connects to its server.
 * Kept in [TokenStore] (encrypted on the TV), as JSON.
 */
data class Login(
    /** "plex" or "jellyfin" (as Prefs.serverKind). */
    val kind: String,
    val serverId: String,
    val serverName: String,
    val uri: String,
    /** Plex: the server's access token; Jellyfin: the user's token. */
    val token: String,
    /** Plex only: the plex.tv account token (Home profiles, Watchlist). */
    val accountToken: String? = null,
    /** Jellyfin only: the user's id. */
    val userId: String? = null,
    val userName: String? = null,
) {
    /** A Plex server is one entry (its Home profiles switch inside it); a Jellyfin server has one per user. */
    val key get() = "$kind:$serverId:${if (kind == "jellyfin") userId.orEmpty() else ""}"
}

object Logins {
    fun decode(text: String?): List<Login> {
        if (text.isNullOrEmpty()) return emptyList()
        return runCatching {
            Json.parseToJsonElement(text).jsonArray.mapNotNull { e ->
                val o = e.jsonObject
                fun s(k: String) = o[k]?.jsonPrimitive?.contentOrNull
                Login(s("kind") ?: return@mapNotNull null, s("serverId") ?: return@mapNotNull null, s("serverName").orEmpty(),
                    s("uri") ?: return@mapNotNull null, s("token") ?: return@mapNotNull null,
                    s("accountToken"), s("userId"), s("userName"))
            }
        }.getOrDefault(emptyList())
    }

    fun encode(list: List<Login>): String = JsonArray(list.map { l ->
        JsonObject(listOfNotNull(
            "kind" to l.kind, "serverId" to l.serverId, "serverName" to l.serverName, "uri" to l.uri, "token" to l.token,
            l.accountToken?.let { "accountToken" to it }, l.userId?.let { "userId" to it }, l.userName?.let { "userName" to it },
        ).associate { (k, v) -> k to JsonPrimitive(v) })
    }).toString()

    /** [list] with [login] in place of the entry with its key (same position), or added at the end. */
    fun upsert(list: List<Login>, login: Login): List<Login> {
        val i = list.indexOfFirst { it.key == login.key }
        return if (i < 0) list + login else list.toMutableList().also { it[i] = login }
    }
}
