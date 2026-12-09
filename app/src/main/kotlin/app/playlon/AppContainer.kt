package app.playlon

import android.content.Context
import android.os.Build
import app.playlon.data.Prefs
import app.playlon.media.ThemeMusic
import app.playlon.data.TokenStore
import app.playlon.core.Library
import app.playlon.core.LibraryType
import app.playlon.core.MediaServer
import app.playlon.plex.ClientInfo
import app.playlon.plex.ConnectionPicker
import app.playlon.plex.PlexAccount
import app.playlon.plex.PlexMediaServer
import app.playlon.plex.PlexServer
import app.playlon.plex.PlexWatchlist
import app.playlon.data.WatchlistRepo
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Manual DI: one of each, created once per process. */
class AppContainer(context: Context) {
    val prefs = Prefs(context)
    val tokens = TokenStore(context)

    val clientInfo = ClientInfo(
        clientId = prefs.clientId,
        version = BuildConfig.VERSION_NAME,
        platformVersion = Build.VERSION.RELEASE,
        device = Build.MODEL,
        deviceName = "Binge Pilot (${Build.MODEL})",
    )

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
        .build()

    val account = PlexAccount(http, clientInfo)
    val theme = ThemeMusic()
    val picker = ConnectionPicker(http, clientInfo)
    /** Personal list (Watchlist / favorites) of the connected server, cached for bookmark icons. */
    val watchlist = WatchlistRepo { server?.personalList }

    /** The one connected server; screens assume it's non-null past login. Only this file knows its type. */
    @Volatile var server: MediaServer? = null
        private set

    fun connect(uri: String, serverToken: String): MediaServer {
        val api = PlexServer(http, clientInfo, uri, serverToken)
        // The Watchlist lives on plex.tv and uses the account token, not the server's
        val wl = tokens.accountToken?.let { PlexWatchlist(http, clientInfo, it) }
        return PlexMediaServer(api, prefs.serverId ?: uri, prefs.serverName ?: "", wl).also {
            server = it
            watchlist.reset()
        }
    }

    /**
     * Connect to a server typed in by address (not listed by plex.tv, or found without it).
     * Uses the server's own token from the account when the account lists it, else the account token.
     */
    suspend fun connectByAddress(uri: String): Boolean {
        val account = tokens.accountToken ?: return false
        val root = runCatching { PlexServer(http, clientInfo, uri, account).root() }.getOrNull() ?: return false
        val id = root.machineIdentifier ?: uri
        val token = runCatching { this.account.servers(account) }.getOrNull()
            ?.firstOrNull { it.clientIdentifier == id }?.accessToken ?: account
        prefs.serverId = id
        prefs.serverName = root.friendlyName ?: uri
        prefs.serverUri = uri
        tokens.serverToken = token
        connect(uri, token)
        return true
    }

    /** Drop the connection (sign out); the next screen picks a server again. */
    fun disconnect() {
        server = null
        watchlist.reset()
    }

    fun requireServer(): MediaServer = server ?: error("No server selected")
}

/** The Watchlist counts as a library for order and visibility; this is its key in Prefs. */
const val WATCHLIST_KEY = "watchlist"

fun watchlistEntry(title: String) = Library(WATCHLIST_KEY, title, LibraryType.PersonalList)

/** Server libraries the user chose to show (all, until the wizard ran), in the user's order. */
fun AppContainer.visibleSections(all: List<Library>): List<Library> =
    visibleEntries(all).filter { it.id != WATCHLIST_KEY }

/** Home tiles: server libraries plus the Watchlist entry, ordered and filtered. */
fun AppContainer.visibleEntries(all: List<Library>): List<Library> {
    val keys = prefs.visibleSections(prefs.serverId)
    // Choices saved before the Watchlist joined the list never saw it: keep it shown
    val watchlistKnown = prefs.sectionOrder(prefs.serverId)?.contains(WATCHLIST_KEY) == true
    return orderedSections(all).filter {
        keys == null || it.id in keys || (it.id == WATCHLIST_KEY && !watchlistKnown)
    }
}

/** All libraries in the saved order; new ones go last in server order. */
fun AppContainer.orderedSections(all: List<Library>): List<Library> {
    val order = prefs.sectionOrder(prefs.serverId) ?: return all
    return all.sortedBy { d -> order.indexOf(d.id).let { if (it < 0) Int.MAX_VALUE else it } }
}

val Context.app: AppContainer get() = (applicationContext as PlaylonApp).container
