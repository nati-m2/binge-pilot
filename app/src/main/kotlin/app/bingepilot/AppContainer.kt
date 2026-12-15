package app.bingepilot

import android.content.Context
import android.os.Build
import app.bingepilot.data.Prefs
import app.bingepilot.media.ThemeMusic
import app.bingepilot.data.TokenStore
import app.bingepilot.core.QuietServer
import app.bingepilot.core.Library
import app.bingepilot.core.LibraryType
import app.bingepilot.core.MediaServer
import app.bingepilot.core.SubtitleIndex
import app.bingepilot.jellyfin.AuthResult
import app.bingepilot.jellyfin.JellyfinApi
import app.bingepilot.jellyfin.JellyfinClient
import app.bingepilot.jellyfin.JellyfinMediaServer
import app.bingepilot.plex.ClientInfo
import app.bingepilot.plex.ConnectionPicker
import app.bingepilot.plex.PlexAccount
import app.bingepilot.plex.PlexMediaServer
import app.bingepilot.plex.PlexServer
import app.bingepilot.plex.PlexWatchlist
import app.bingepilot.data.WatchlistRepo
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Manual DI: one of each, created once per process. */
class AppContainer(context: Context) {
    val prefs = Prefs(context)
    val store = app.bingepilot.data.LocalStore(context.filesDir, context.cacheDir) { prefs.storeLimitMb }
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

    val translator = app.bingepilot.data.MachineTranslator(
        app.bingepilot.data.OpusMt(java.io.File(context.noBackupFilesDir, "opus"), http, context.getExternalFilesDir("opus")))

    /** This device as Jellyfin sees it (same device id as for Plex). */
    val jellyfinClient = JellyfinClient(clientInfo.clientId, version = clientInfo.version, device = clientInfo.deviceName)

    val account = PlexAccount(http, clientInfo)
    val theme = ThemeMusic()
    val picker = ConnectionPicker(http, clientInfo)
    /** Personal list (Watchlist / favorites) of the connected server, cached for bookmark icons. */
    val watchlist = WatchlistRepo { server?.personalList }

    /** OpenSubtitles' list by IMDb id: which subtitle results belong to the title (off without the app's key). */
    private val subtitleIndex = SubtitleIndex(BuildConfig.OS_API_KEY, "BingePilot v${BuildConfig.VERSION_NAME}").takeIf { it.enabled }

    /** The one connected server; screens assume it's non-null past login. Only this file knows its type. */
    @Volatile var server: MediaServer? = null
        private set

    val isJellyfin get() = prefs.serverKind == "jellyfin"

    fun connect(uri: String, serverToken: String): MediaServer {
        val api = PlexServer(http, clientInfo, uri, serverToken)
        // The Watchlist lives on plex.tv and uses the account token, not the server's
        val wl = tokens.accountToken?.let { PlexWatchlist(http, clientInfo, it) }
        return use(PlexMediaServer(api, prefs.serverId ?: uri, prefs.serverName ?: "", wl, subtitleIndex))
    }

    private fun use(real: MediaServer): MediaServer {
        // Debug tests on the user's own server: their positions and watched marks stay as they are
        val s = if (BuildConfig.DEBUG && prefs.testQuiet) QuietServer(real) { android.util.Log.i("BingePilot", "quiet: $it") } else real
        return s.also {
            server = it
            watchlist.reset()
        }
    }

    /**
     * Connects to the saved Jellyfin server as the saved user. Also checks the token (/Users/Me):
     * false when the server is not there or the sign-in no longer holds.
     */
    suspend fun connectJellyfin(): Boolean {
        val uri = prefs.serverUri ?: return false
        val token = tokens.serverToken ?: return false
        val user = prefs.jellyfinUser ?: return false
        val api = JellyfinApi(http, jellyfinClient, uri, token, user)
        val me = runCatching { api.me() }.getOrNull() ?: return false
        val p = me.policy
        use(JellyfinMediaServer(api, prefs.serverId ?: uri, prefs.serverName ?: "",
            admin = p?.isAdministrator == true, canDelete = p?.isAdministrator == true || p?.enableContentDeletion == true))
        return true
    }

    /** Saves a Jellyfin sign-in (from [app.bingepilot.ui.screens.JellyfinScreen]) and connects with it. */
    suspend fun signedInJellyfin(uri: String, serverId: String, serverName: String, auth: AuthResult): Boolean {
        tokens.accountToken = null
        tokens.serverToken = auth.accessToken
        prefs.serverKind = "jellyfin"
        prefs.serverId = serverId
        prefs.serverName = serverName
        prefs.serverUri = uri
        prefs.jellyfinUser = auth.user?.id
        prefs.profileName = auth.user?.name
        return connectJellyfin()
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
        prefs.serverKind = "plex"
        prefs.serverId = id
        prefs.serverName = root.friendlyName ?: uri
        prefs.serverUri = uri
        tokens.serverToken = token
        connect(uri, token)
        return true
    }

    /** Plex Home profiles; one entry (or none) means there is nothing to switch to. */
    suspend fun profiles(): List<Profile> {
        val token = tokens.accountToken ?: return emptyList()
        val me = runCatching { account.user(token).id }.getOrNull()
        return account.homeUsers(token).map { Profile(it.uuid, it.title, it.thumb, it.protected, it.id == me) }
    }

    /**
     * Becomes [profile] on the same server: its own token, Continue watching, watched state and Watchlist.
     * False when the PIN is wrong ([WrongPin]) or this profile has no access to the server.
     */
    suspend fun switchProfile(profile: Profile, pin: String?): Boolean {
        val token = tokens.accountToken ?: return false
        val next = try { account.switchUser(token, profile.id, pin) }
            catch (e: app.bingepilot.plex.PlexException) { if (e.code == 401 || e.code == 403) throw WrongPin() else throw e }
        val id = prefs.serverId ?: return false
        val res = account.servers(next).firstOrNull { it.clientIdentifier == id } ?: return false
        val uri = picker.pick(res) ?: return false
        val serverToken = res.accessToken ?: next
        tokens.accountToken = next
        tokens.serverToken = serverToken
        prefs.serverUri = uri
        prefs.profileName = profile.name
        connect(uri, serverToken)
        return true
    }

    class WrongPin : Exception()

    /** Drop the connection (sign out); the next screen picks a server again. */
    fun disconnect() {
        server = null
        watchlist.reset()
    }

    fun requireServer(): MediaServer = server ?: error("No server selected")
}

/** A Plex Home member; [id] is what [AppContainer.switchProfile] takes. */
data class Profile(val id: String, val name: String, val thumb: String?, val hasPin: Boolean, val current: Boolean)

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

val Context.app: AppContainer get() = (applicationContext as BingePilotApp).container
