package app.bingepilot.desktop

import app.bingepilot.core.MediaServer
import app.bingepilot.plex.ClientInfo
import app.bingepilot.plex.ConnectionPicker
import app.bingepilot.plex.PlexAccount
import app.bingepilot.plex.PlexMediaServer
import app.bingepilot.plex.PlexServer
import app.bingepilot.plex.PlexWatchlist
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Manual DI, like the TV app's AppContainer: the only desktop file that knows Plex. */
class Container(val config: Config = Config()) {
    val clientInfo = ClientInfo(
        clientId = config.clientId,
        version = System.getProperty("bp.version") ?: "0.1.0",
        platform = "Windows",
        platformVersion = System.getProperty("os.version") ?: "",
        device = "PC",
        deviceName = "Binge Pilot (${hostName()})",
    )
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    val account = PlexAccount(http, clientInfo)
    val picker = ConnectionPicker(http, clientInfo)

    @Volatile var server: MediaServer? = null
        private set

    fun connect(uri: String, token: String): MediaServer {
        val api = PlexServer(http, clientInfo, uri, token)
        val wl = config.accountToken?.let { PlexWatchlist(http, clientInfo, it) }
        return PlexMediaServer(api, config.serverId ?: uri, config.serverName ?: "", wl).also { server = it }
    }

    /** First owned server that answers on the home network (local connections only, like the TV app). */
    suspend fun connectFirst(): Boolean {
        val token = config.accountToken ?: return false
        val list = account.servers(token).sortedByDescending { it.owned }
        for (res in list) {
            val uri = picker.pick(res) ?: continue
            config.serverId = res.clientIdentifier
            config.serverName = res.name
            config.serverUri = uri
            config.serverToken = res.accessToken ?: token
            connect(uri, config.serverToken!!)
            return true
        }
        return false
    }

    fun signOut() {
        server = null
        listOf("accountToken", "serverToken", "serverId", "serverName", "serverUri").forEach { config[it] = null }
    }

    private fun hostName() = runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrDefault("PC")
}
