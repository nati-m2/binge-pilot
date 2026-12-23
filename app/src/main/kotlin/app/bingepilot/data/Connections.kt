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
 * A connection to a server kept on this device: a Plex server (signed in with a plex.tv account) or a Jellyfin
 * server as one user. Connections are where profiles come from: the user picks a profile, never a server
 * (see [app.bingepilot.AppContainer.profiles]). Kept in [TokenStore] (encrypted on the TV), as JSON.
 */
data class Connection(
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
    /** The profile last used on it: Plex Home member or Jellyfin user. */
    val userName: String? = null,
    val userThumb: String? = null,
    /** Plex only: that profile's plex.tv uuid (Jellyfin's is [userId]). */
    val profileId: String? = null,
    /** The address the user typed for this server, tried besides [uri] (the one found); null: found by itself. */
    val address: String? = null,
) {
    /** A Plex server is one entry (its Home profiles switch inside it); a Jellyfin server has one per user. */
    val key get() = "$kind:$serverId:${if (kind == "jellyfin") userId.orEmpty() else ""}"
}

object Connections {
    fun decode(text: String?): List<Connection> {
        if (text.isNullOrEmpty()) return emptyList()
        return runCatching {
            Json.parseToJsonElement(text).jsonArray.mapNotNull { e ->
                val o = e.jsonObject
                fun s(k: String) = o[k]?.jsonPrimitive?.contentOrNull
                Connection(s("kind") ?: return@mapNotNull null, s("serverId") ?: return@mapNotNull null, s("serverName").orEmpty(),
                    s("uri") ?: return@mapNotNull null, s("token") ?: return@mapNotNull null,
                    s("accountToken"), s("userId"), s("userName"), s("userThumb"), s("profileId"), s("address"))
            }
        }.getOrDefault(emptyList())
    }

    fun encode(list: List<Connection>): String = JsonArray(list.map { l ->
        JsonObject(listOfNotNull(
            "kind" to l.kind, "serverId" to l.serverId, "serverName" to l.serverName, "uri" to l.uri, "token" to l.token,
            l.accountToken?.let { "accountToken" to it }, l.userId?.let { "userId" to it }, l.userName?.let { "userName" to it }, l.userThumb?.let { "userThumb" to it }, l.profileId?.let { "profileId" to it },
            l.address?.let { "address" to it },
        ).associate { (k, v) -> k to JsonPrimitive(v) })
    }).toString()

    /**
     * What a diagnostics report must not say, from what this device keeps: each saved server's name, address and
     * id, the users and profiles on it, and the sign-ins (core/ReportPrivacy.privateWords turns it into words).
     */
    fun privateValues(prefs: Prefs, tokens: TokenStore): List<String?> {
        val saved = decode(tokens.connections)
        return listOf(prefs.serverName, prefs.serverUri, prefs.serverAddress, prefs.serverId, prefs.jellyfinUser, prefs.profileName, prefs.profileId,
            prefs.clientId, tokens.accountToken, tokens.serverToken, tokens.osUser, tokens.osPassword, tokens.osToken) +
            saved.flatMap { listOf(it.serverName, it.uri, it.address, it.serverId, it.userName, it.userId, it.profileId, it.token, it.accountToken) }
    }

    /** [list] with [c] in place of the entry with its key (same position), or added at the end. */
    fun upsert(list: List<Connection>, c: Connection): List<Connection> {
        val i = list.indexOfFirst { it.key == c.key }
        return if (i < 0) list + c else list.toMutableList().also { it[i] = c }
    }
}
