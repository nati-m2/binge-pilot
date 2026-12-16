package app.bingepilot

import android.content.Context
import android.os.Build
import app.bingepilot.data.Prefs
import app.bingepilot.media.ThemeMusic
import app.bingepilot.data.TokenStore
import app.bingepilot.core.DeviceSubtitles
import app.bingepilot.core.OpenSubtitles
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
import app.bingepilot.data.Connection
import app.bingepilot.data.Connections
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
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
        app.bingepilot.data.OpusMt(java.io.File(context.noBackupFilesDir, "opus"), http, context.getExternalFilesDir("opus"))
            // Hebrew by the version chosen in Settings (version 2 on trial)
            .apply { route = { c -> if (c == "he") prefs.mtHebrewModel else c } })

    /** This device as Jellyfin sees it (same device id as for Plex). */
    val jellyfinClient = JellyfinClient(clientInfo.clientId, version = clientInfo.version, device = clientInfo.deviceName)

    val account = PlexAccount(http, clientInfo)
    val theme = ThemeMusic()
    val picker = ConnectionPicker(http, clientInfo)
    /** Personal list (Watchlist / favorites) of the connected server, cached for bookmark icons. */
    val watchlist = WatchlistRepo { server?.personalList }

    /** OpenSubtitles' list by IMDb id: which subtitle results belong to the title (off without the app's key). */
    private val subtitleIndex = SubtitleIndex(BuildConfig.OS_API_KEY, "BingePilot v${BuildConfig.VERSION_NAME}").takeIf { it.enabled }

    /** The user's own OpenSubtitles account on this device: when signed in, subtitles come from it before the server. */
    val openSubtitles = OpenSubtitles(BuildConfig.OS_API_KEY, "BingePilot v${BuildConfig.VERSION_NAME}", tokens)
    private val ownSubs = java.io.File(context.noBackupFilesDir, "subs")

    /** The server as connected, before [DeviceSubtitles] and [QuietServer] go around it. */
    @Volatile private var base: MediaServer? = null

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
        base = real
        return wrap(real).also {
            server = it
            watchlist.reset()
            rememberActive()
        }
    }

    private fun wrap(real: MediaServer): MediaServer {
        // Signed in to OpenSubtitles on this device: its downloads come first, on any server
        val subs = if (openSubtitles.signedIn) DeviceSubtitles(real, openSubtitles, ownSubs) else real
        // Debug tests on the user's own server: their positions and watched marks stay as they are
        return if (BuildConfig.DEBUG && prefs.testQuiet) QuietServer(subs) { android.util.Log.i("BingePilot", "quiet: $it") } else subs
    }

    /** After signing in or out of OpenSubtitles: the same server, with or without the account's subtitles. */
    fun subtitleAccountChanged() {
        base?.let { server = wrap(it) }
    }

    // Profiles and the connections they come from. The user picks a profile, never a server: a Plex Home member
    // or a Jellyfin user, on whichever server connection holds it. The active connection lives in the old single
    // fields (prefs.server*, tokens.*), which the rest of the app reads; every connection that comes up is also
    // kept in [connections], so switching profiles needs no new sign-in.

    /** A plex.tv account token just linked on the sign-in screen, until a server is chosen with it. */
    @Volatile var pendingAccount: String? = null

    /** The account to list Plex servers with: one just linked, else the active one. */
    fun plexAccount(): String? = pendingAccount ?: tokens.accountToken

    /** Every server connection kept on this device, in the order they were added. */
    fun connections(): List<Connection> = Connections.decode(tokens.connections)

    /** The connection of the profile watching now, or null when there is none. */
    fun activeConnection(): Connection? {
        val id = prefs.serverId ?: return null
        val uri = prefs.serverUri ?: return null
        val token = tokens.serverToken ?: return null
        val kind = prefs.serverKind
        return Connection(kind, id, prefs.serverName ?: uri, uri, token,
            accountToken = if (kind == "plex") tokens.accountToken else null,
            userId = if (kind == "jellyfin") prefs.jellyfinUser else null,
            userName = prefs.profileName, userThumb = prefs.profileThumb,
            profileId = if (kind == "plex") prefs.profileId else null)
    }

    private fun rememberActive() {
        val a = activeConnection() ?: return
        tokens.connections = Connections.encode(Connections.upsert(connections(), a))
    }

    private fun setActive(c: Connection?) {
        prefs.serverKind = c?.kind ?: "plex"
        prefs.serverId = c?.serverId
        prefs.serverName = c?.serverName
        prefs.serverUri = c?.uri
        prefs.jellyfinUser = c?.userId
        prefs.profileName = c?.userName
        prefs.profileThumb = c?.userThumb
        prefs.profileId = c?.profileId
        tokens.serverToken = c?.token
        tokens.accountToken = c?.accountToken
    }

    /** Connects with the saved active fields (start-up, or after [setActive]). */
    suspend fun connectSaved(): Boolean = if (isJellyfin) connectJellyfin() else connectPlexSaved()

    /** Plex: the last address first, else the server looked up again on plex.tv (its address may have changed). */
    private suspend fun connectPlexSaved(): Boolean {
        val serverToken = tokens.serverToken
        val saved = prefs.serverUri
        if (saved != null && serverToken != null && picker.ping(saved, serverToken)) {
            connect(saved, serverToken)
            return true
        }
        val token = tokens.accountToken ?: return false
        val id = prefs.serverId ?: return false
        val res = runCatching { account.servers(token) }.getOrNull()?.firstOrNull { it.clientIdentifier == id } ?: return false
        val uri = picker.pick(res) ?: return false
        val t = res.accessToken ?: token
        prefs.serverUri = uri
        tokens.serverToken = t
        connect(uri, t)
        return true
    }

    /**
     * Everyone who can watch on this device, connection by connection in the order they were added: the Home
     * profiles of each Plex connection (live from plex.tv; just the connection's own profile when plex.tv doesn't
     * answer) and the user of each Jellyfin connection. One entry (or none) means there is nothing to switch to.
     */
    suspend fun profiles(): List<Profile> = coroutineScope {
        // Not connected (the last server didn't answer at start-up): nobody is current, every tile connects
        val active = if (server != null) activeConnection()?.key else null
        connections().map { c ->
            async {
                val current = c.key == active
                if (c.kind == "jellyfin") listOf(Profile("jf:${c.key}", c.userName ?: "?",
                    c.userId?.let { "${c.uri.trimEnd('/')}/Users/$it/Images/Primary?fillWidth=300&fillHeight=300&quality=80" },
                    false, current, c))
                else plexProfiles(c, current)
            }
        }.awaitAll().flatten()
    }

    private suspend fun plexProfiles(c: Connection, active: Boolean): List<Profile> {
        val self = listOf(Profile("plex:${c.key}", c.userName ?: c.serverName, c.userThumb, false, active, c))
        val token = c.accountToken ?: return self
        val found = withTimeoutOrNull(5000) {
            runCatching {
                coroutineScope {
                    val me = async { account.user(token).id }
                    account.homeUsers(token) to me.await()
                }
            }.getOrNull()
        } ?: return self
        val (users, me) = found
        // The member the token belongs to needs no PIN to stay; the others ask for theirs
        return users.map { Profile(it.uuid, it.title, it.thumb, it.protected && it.id != me, active && it.id == me, c, own = it.id == me) }
            .ifEmpty { self }
    }

    /**
     * Becomes [p], the one way to change who is watching: connects to its connection's server when that is not
     * the active one and, for a Plex Home member, switches to that member. Nothing changes when it fails
     * (false, or [WrongPin]).
     */
    suspend fun switchTo(p: Profile, pin: String?): Boolean {
        val c = p.connection ?: return false
        val before = activeConnection()
        if (p.own && c.key == before?.key && server != null) return true
        setActive(c)
        val ok = try {
            if (p.own) connectSaved() else switchHomeMember(p, pin)
        } catch (e: Throwable) {
            setActive(before)
            throw e
        }
        if (!ok) { setActive(before); return false }
        prefs.profileName = p.name
        prefs.profileThumb = p.thumb
        // Plex Home members are known by uuid; "plex:" is the connection's own profile when plex.tv didn't answer
        if (c.kind == "plex" && !p.id.startsWith("plex:")) prefs.profileId = p.id
        rememberActive()
        return true
    }

    /**
     * Names the profile watching now when the connection doesn't yet (a Plex connection made before any profile
     * switch is its account's own profile): from plex.tv, then saved with the connection. Null when unknown.
     */
    suspend fun ensureProfile(): Pair<String, String?>? {
        val known = prefs.profileName?.let { it to prefs.profileThumb }
        if (isJellyfin || (known != null && prefs.profileId != null)) return known
        val token = tokens.accountToken ?: return known
        // Short: start-up and the libraries pane wait on it, and plex.tv may be down while the server answers
        val me = withTimeoutOrNull(3000) { runCatching { account.user(token) }.getOrNull() } ?: return known
        val name = me.title.ifEmpty { me.username }.ifEmpty { return known }
        if (me.uuid.isNotEmpty() && prefs.profileId == null) {
            prefs.profileId = me.uuid
            // Choices saved while the profile was unknown went under the server's key: they are this profile's
            if (prefs.visibleSections(libraryScope()) == null) prefs.visibleSections(prefs.serverId)?.let { shown ->
                saveLibraries(prefs.sectionOrder(prefs.serverId) ?: emptyList(), shown)
            }
        }
        if (known == null) { prefs.profileName = name; prefs.profileThumb = me.thumb }
        rememberActive()
        return prefs.profileName!! to prefs.profileThumb
    }

    /** Removes a connection that is not the active one, with its profiles (the active one: [removeActiveConnection]). */
    fun removeConnection(c: Connection) {
        if (c.key == activeConnection()?.key) return
        tokens.connections = Connections.encode(connections().filter { it.key != c.key })
    }

    /** Signs out of the active connection only: the others, and their profiles, stay. */
    fun removeActiveConnection() {
        activeConnection()?.let { a -> tokens.connections = Connections.encode(connections().filter { it.key != a.key }) }
        setActive(null)
        pendingAccount = null
        disconnect()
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
        val admin = p?.isAdministrator == true
        // Subtitle downloads exist only with a server plugin: asked once per connection, not per episode
        val providers = runCatching { api.subtitleProviders() }.getOrDefault(emptyList())
        use(JellyfinMediaServer(api, prefs.serverId ?: uri, prefs.serverName ?: "",
            admin = admin, canDelete = admin || p?.enableContentDeletion == true,
            subtitleProviders = providers, canManageSubtitles = admin || p?.enableSubtitleManagement == true))
        return true
    }

    /** A new Jellyfin connection (from [app.bingepilot.ui.screens.JellyfinScreen]): its user becomes the profile. */
    suspend fun signedInJellyfin(uri: String, serverId: String, serverName: String, auth: AuthResult): Boolean {
        val before = activeConnection()
        val thumb = auth.user?.id?.let { "${uri.trimEnd('/')}/Users/$it/Images/Primary?fillWidth=300&fillHeight=300&quality=80" }
            ?.takeIf { auth.user?.primaryImageTag != null }
        setActive(Connection("jellyfin", serverId, serverName, uri, auth.accessToken,
            userId = auth.user?.id, userName = auth.user?.name, userThumb = thumb))
        return connectJellyfin().also { if (!it) setActive(before) }
    }

    /** A new Plex connection: a server chosen on the servers screen, with the account linked there (or the active one). */
    fun choosePlex(serverId: String, serverName: String, uri: String, serverToken: String) {
        setActive(Connection("plex", serverId, serverName, uri, serverToken, accountToken = plexAccount()))
        pendingAccount = null
        connect(uri, serverToken)
    }

    /**
     * Connect to a server typed in by address (not listed by plex.tv, or found without it).
     * Uses the server's own token from the account when the account lists it, else the account token.
     */
    suspend fun connectByAddress(uri: String): Boolean {
        val account = plexAccount() ?: return false
        val root = runCatching { PlexServer(http, clientInfo, uri, account).root() }.getOrNull() ?: return false
        val id = root.machineIdentifier ?: uri
        val token = runCatching { this.account.servers(account) }.getOrNull()
            ?.firstOrNull { it.clientIdentifier == id }?.accessToken ?: account
        choosePlex(id, root.friendlyName ?: uri, uri, token)
        return true
    }

    /**
     * Plex Home: becomes member [profile] on the active connection's server: its own token, Continue watching,
     * watched state and Watchlist. False when this member has no access to the server; [WrongPin] for a wrong PIN.
     */
    private suspend fun switchHomeMember(profile: Profile, pin: String?): Boolean {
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
        connect(uri, serverToken)
        return true
    }

    class WrongPin : Exception()

    /** Drop the connection (sign out); the next screen picks a server again. */
    fun disconnect() {
        server = null; base = null
        watchlist.reset()
    }

    fun requireServer(): MediaServer = server ?: error("No server selected")
}

/**
 * Someone to watch as, the unit the user switches between: a Plex Home member ([id] is its plex.tv uuid) or a
 * Jellyfin user. [connection] is the server connection it comes from; [own]: the profile that connection is
 * signed in as (no Home switch needed).
 */
data class Profile(val id: String, val name: String, val thumb: String?, val hasPin: Boolean, val current: Boolean,
                   val connection: Connection? = null, val own: Boolean = true)

/** The Watchlist counts as a library for order and visibility; this is its key in Prefs. */
const val WATCHLIST_KEY = "watchlist"

fun watchlistEntry(title: String) = Library(WATCHLIST_KEY, title, LibraryType.PersonalList)

/**
 * Library choices belong to the profile watching, not to the server: "<server id>/<profile id>" (Plex uuid,
 * Jellyfin user id). A profile that never chose starts from what was chosen on its server before profiles had their own.
 */
fun AppContainer.libraryScope(): String? {
    val server = prefs.serverId ?: return null
    val profile = if (isJellyfin) prefs.jellyfinUser else prefs.profileId
    return if (profile != null) "$server/$profile" else server
}

/** Library keys this profile shows; null = not chosen yet (shows the wizard). */
fun AppContainer.chosenLibraries(): Set<String>? =
    prefs.visibleSections(libraryScope()) ?: prefs.visibleSections(prefs.serverId)

/** Library keys in this profile's order; null = server order. */
fun AppContainer.libraryOrder(): List<String>? =
    prefs.sectionOrder(libraryScope()) ?: prefs.sectionOrder(prefs.serverId)

fun AppContainer.saveLibraries(order: List<String>, shown: Set<String>) {
    val scope = libraryScope()
    prefs.setSectionOrder(scope, order)
    prefs.setVisibleSections(scope, shown)
}

/** Server libraries the user chose to show (all, until the wizard ran), in the user's order. */
fun AppContainer.visibleSections(all: List<Library>): List<Library> =
    visibleEntries(all).filter { it.id != WATCHLIST_KEY }

/** Home tiles: server libraries plus the Watchlist entry, ordered and filtered. */
fun AppContainer.visibleEntries(all: List<Library>): List<Library> {
    // Another profile's choice (the server's, from before profiles) that hides every library this profile has:
    // not this profile's, show all (a Plex Home member shared only "My Movies" saw an empty home)
    val keys = chosenLibraries()?.takeIf { k ->
        prefs.visibleSections(libraryScope()) != null || all.none { it.id != WATCHLIST_KEY } ||
            all.any { it.id != WATCHLIST_KEY && it.id in k }
    }
    // Choices saved before the Watchlist joined the list never saw it: keep it shown
    val watchlistKnown = libraryOrder()?.contains(WATCHLIST_KEY) == true
    return orderedSections(all).filter {
        keys == null || it.id in keys || (it.id == WATCHLIST_KEY && !watchlistKnown)
    }
}

/** All libraries in the saved order; new ones go last in server order. */
fun AppContainer.orderedSections(all: List<Library>): List<Library> {
    val order = libraryOrder() ?: return all
    return all.sortedBy { d -> order.indexOf(d.id).let { if (it < 0) Int.MAX_VALUE else it } }
}

val Context.app: AppContainer get() = (applicationContext as BingePilotApp).container
