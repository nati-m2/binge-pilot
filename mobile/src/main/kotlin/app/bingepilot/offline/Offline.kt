package app.bingepilot.offline

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.bingepilot.AppContainer
import app.bingepilot.app
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.MediaServer
import app.bingepilot.core.PlayState
import app.bingepilot.core.TrackType
import app.bingepilot.data.Connection
import app.bingepilot.libraryScope
import app.bingepilot.mobile.PhoneMemo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Why nothing is coming down although something is waiting. */
enum class Halt { NoServer, NoWifi, NoSpace, Paused }

/** The file coming down now. */
data class Going(val id: String, val got: Long, val size: Long)

/**
 * Downloads, and watching without the server. It knows whether the server is reachable ([online]), keeps each show's
 * window of episodes ([keep]), and tells the server what was watched without it. The work is in three lines, each with
 * one thing at a time: planning, files ([Fetcher]) and subtitles ([SubsPrep]). [kick] sets them off: when the app opens,
 * the network or the server is back, the player closes, or the user changed something.
 */
class Offline private constructor(internal val ctx: Context, val app: AppContainer) {
    val store by lazy { Store(File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "offline")) }
    val server = OfflineServer(this)
    val memo = PhoneMemo(ctx)
    internal val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val reach = MutableStateFlow(false)
    /** The server answered last time. */
    val online: StateFlow<Boolean> = reach
    val halt = MutableStateFlow<Halt?>(null)
    val going = MutableStateFlow<Going?>(null)
    /** A file is coming down, or subtitles are being prepared. */
    val busy = MutableStateFlow(false)
    /** The title whose subtitles are being prepared. */
    val preparing: StateFlow<String?> get() = subs.on

    /** How many of the app's windows are on screen: the pages, the player. */
    @Volatile private var windows = 0
    val visible get() = windows > 0
    /** A window came on screen or left it. With the first one the server is looked for, and the shows' windows move. */
    fun shown(on: Boolean) {
        windows = (windows + if (on) 1 else -1).coerceAtLeast(0)
        if (on && windows == 1) work.launch { if (!reach.value) look(force = true); kick() }
    }

    /** What the player has open. */
    @Volatile var playing: String? = null
        set(v) { val was = field; field = v
            if (v != null) { subs.stop(); fetcher.networkChanged() } else if (was != null) work.launch { delay(2_000); kick() } } // its last report gets there first

    /** The player has a film that isn't here: the connection is its own, and the downloads wait. */
    internal fun streaming() = playing?.let { saved(it)?.done != true } == true

    private val fetcher = Fetcher(this)
    private val subs = SubsPrep(this)
    private val plans = Channel<Unit>(Channel.CONFLATED)

    init {
        app.around = { real -> server.live = real; reach.value = true; kick(); server }
        work.launch { for (x in plans) guarded { plan() } }
        fetcher.start(); subs.start()
        watchNetwork()
    }

    internal suspend fun guarded(run: suspend () -> Unit) = try { run() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { android.util.Log.w("BingePilot", "downloads: $e") }

    fun kick() { plans.trySend(Unit) }
    internal fun subsReady() = subs.kick()
    /** One of the lines began or ended something. */
    internal fun working() {
        val now = fetcher.on || subs.on.value != null
        val began = now && !busy.value
        busy.value = now
        if (began) DownloadJob.start(this)
    }

    // ---- Whose downloads ----

    /** The profile's own, as [app.bingepilot.libraryScope]. */
    val scope get() = app.libraryScope().orEmpty()

    /** Belongs to the profile watching now, or to [now] (one of the two may not know its profile yet). */
    fun mine(s: String, now: String = scope) =
        s == now || s.substringBefore('/') == now.substringBefore('/') && ('/' !in s || '/' !in now)

    fun saved(id: String?) = store.saved.value.firstOrNull { it.id == id && mine(it.scope) }
    fun show(id: String?) = store.shows.value.firstOrNull { it.id == id && mine(it.scope) }
    /** Something is still to come, and the user didn't stop it. */
    internal fun waiting() = !paused && store.saved.value.any { !it.done && it.error == null && mine(it.scope) }
    /** Something here can be watched now. */
    fun hasAny() = store.saved.value.any { it.done && mine(it.scope) }

    // ---- The server: there or not ----

    private val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    fun hasNetwork() = cm.activeNetwork != null
    /** Downloads may use the network the phone is on. */
    fun mayLoad() = memo.mobileData || cm.getNetworkCapabilities(cm.activeNetwork)?.let { free(it) } == true
    /** Android counts the network the phone is on as one with a data limit. */
    internal fun metered() = cm.isActiveNetworkMetered
    /** Wi-Fi without a data limit. A VPN may call itself metered on any network: what is under it counts. */
    private fun free(c: NetworkCapabilities) = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
        c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)

    private var looking: Deferred<Boolean>? = null
    @Volatile private var failedAt = 0L

    /** Looks for the server; one search at a time, shared. Not again right after one that failed, unless [force]. */
    suspend fun look(force: Boolean = false): Boolean {
        val job = synchronized(this) {
            looking?.takeIf { it.isActive } ?: run {
                if (app.activeConnection() == null) return false
                if (!hasNetwork()) { reach.value = false; return false }
                if (!force && now() - failedAt < 8_000) return false
                work.async {
                    val ok = runCatching { app.connectSaved() || app.connectNearby() }.getOrDefault(false)
                    if (!ok) { reach.value = false; failedAt = now() }
                    else if (app.prefs.profileId == null) app.ensureProfile()
                    ok
                }.also { looking = it }
            }
        }
        return job.await()
    }

    /** A search in the background, when something was answered from the phone. */
    fun nudge() { if (now() - failedAt > 20_000) work.launch { look() } }
    /** Asked for by hand: the next search doesn't wait. */
    fun again() { failedAt = 0 }

    /** The server stopped answering. It may be a moment's thing: looked for again a few times. */
    fun lost() {
        if (!reach.compareAndSet(true, false)) return
        work.launch { for (wait in listOf(1_500L, 6_000L, 15_000L, 40_000L)) { delay(wait); if (reach.value || look(force = true)) break } }
    }

    private fun watchNetwork() {
        val seen = object : ConnectivityManager.NetworkCallback() {
            private var last: Network? = null
            private var free: Boolean? = null
            override fun onAvailable(network: Network) {
                val first = last == null; last = network
                // A moment for it to settle. The first one is told at once, while the app looks for the server by itself
                work.launch { delay(1_200); if ((visible || busy.value) && (!first || !reach.value)) { look(force = true); kick() } }
            }
            override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) {
                val f = free(c)
                if (f == free) return
                free = f
                fetcher.networkChanged(); if (f) kick()
            }
            override fun onLost(network: Network) { reach.value = false; free = null; fetcher.networkChanged() }
        }
        runCatching { cm.registerDefaultNetworkCallback(seen) }
    }

    // ---- What was watched ----

    /** How far [id] was watched, from the player. */
    fun watched(id: String, posMs: Long, durMs: Long) = each({ it.id == id }) { it.copy(item = watchedTo(it.item, posMs, durMs)) }

    /** A film, an episode, a season or a show, marked by hand. */
    fun mark(id: String, watched: Boolean) = each({ it.id == id || it.item.parentId == id || it.item.showId == id }) { it.copy(item = marked(it.item, watched)) }

    private fun each(which: (Saved) -> Boolean, with: (Saved) -> Saved) =
        store.saved.value.filter { mine(it.scope) && which(it) }.forEach { store.change(it.scope, it.id, with) }

    /** The item as it plays without the server: only the subtitles that are here, the one prepared for it chosen. */
    fun asPlayed(r: Saved): Item {
        val v = r.item.version ?: return r.item
        val all = v.tracks.filter { it.type != TrackType.Subtitle || !it.external } + r.subs.map { it.track }
        val on = r.subPick ?: r.subs.firstOrNull { it.own }?.track?.id ?: all.firstOrNull { it.type == TrackType.Subtitle && it.selected }?.id
        return r.item.copy(versions = listOf(v.copy(tracks = all.map { if (it.type == TrackType.Subtitle) it.copy(selected = it.id == on) else it }, hasPreviews = false)))
    }

    // ---- The user's choices ----

    /** Downloads [m], a film or an episode. False: the server gave no file for it. */
    suspend fun add(m: Item): Boolean = withContext(Dispatchers.IO) {
        saved(m.id)?.let { r -> store.change(r.scope, r.id) { it.copy(byHand = true, error = null) }; fetcher.kick(); return@withContext true }
        val s = server.live ?: return@withContext false
        val full = runCatching { server.item(m.id) }.getOrNull() ?: return@withContext false
        val r = record(full, byHand = true) ?: return@withContext false
        store.put(r)
        fetcher.kick()
        full.showId?.takeIf { show(it) == null }?.let { id -> orNull { read(s, id, 0) }?.let { store.put(it) } }
        pictures(s, full)
        true
    }

    /** Downloads all of [eps], episodes of [show]; those already here are the user's own from now on. False: the server has no file for any. */
    suspend fun addAll(show: Item, eps: List<Item>): Boolean = withContext(Dispatchers.IO) {
        val s = server.live ?: return@withContext false
        val at = scope
        val new = eps.mapNotNull { e ->
            val r = saved(e.id)
            if (r != null) store.change(r.scope, r.id) { it.copy(byHand = true, error = null) }
            // The rest of what is known about it comes with its file
            if (r != null) null else record(e, byHand = true, at) ?: runCatching { s.item(e.id) }.getOrNull()?.let { record(it, byHand = true, at) }
        }
        store.putAll(new)
        fetcher.kick()
        if (this@Offline.show(show.id) == null) orNull { read(s, show.id, 0) }?.let { store.put(it); pictures(s, it.show) }
        new.isNotEmpty() || eps.any { saved(it.id) != null }
    }

    /** Offline mode of [show], or of one [season] of it: a number of the next unwatched episodes, [Kept.BY_SETTING], or 0 for off; then those that are here stay. */
    suspend fun keep(show: Item, n: Int, season: String? = null): Boolean = choosing.withLock { withContext(Dispatchers.IO) {
        val old = show(show.id)
        val k = (old ?: server.live?.let { s -> orNull { read(s, show.id, n) } })?.copy(keep = n, season = season) ?: return@withContext false
        store.put(k)
        if (n == 0) store.saved.value.filter { it.item.showId == show.id && mine(it.scope) && !it.byHand && !it.done }.forEach { drop(it) }
        tidy()
        kick()
        true
    } }
    private val choosing = Mutex() // one choice after the other, as they were made

    /** How many episodes [k] keeps. */
    fun count(k: Kept) = if (k.keep == Kept.BY_SETTING) keepCount else k.keep
    /** The setting, for every show without a number of its own. */
    var keepCount: Int
        get() = memo.keepCount
        set(v) { memo.keepCount = v; kick() }

    fun remove(id: String) { saved(id)?.let { drop(it) }; tidy(); fetcher.kick() }

    /** The show's rule and everything of it. */
    fun removeShow(id: String) {
        show(id)?.let { store.put(it.copy(keep = 0)) }
        store.saved.value.filter { it.item.showId == id && mine(it.scope) }.forEach { drop(it) }
        tidy(); fetcher.kick()
    }

    fun removeAll() { store.shows.value.filter { mine(it.scope) }.forEach { removeShow(it.id) }; store.saved.value.filter { mine(it.scope) }.forEach { drop(it) } }

    /** Tries one again that couldn't be downloaded. */
    fun retry(id: String) { saved(id)?.let { r -> store.change(r.scope, id) { it.copy(error = null) } }; fetcher.kick() }

    var paused: Boolean
        get() = memo.downloadsPaused
        set(v) { memo.downloadsPaused = v; fetcher.networkChanged() }
    var mobileData: Boolean
        get() = memo.mobileData
        set(v) { memo.mobileData = v; fetcher.networkChanged() }

    /** Deleted on the server. */
    fun gone(id: String) { store.saved.value.filter { mine(it.scope) && (it.id == id || it.item.parentId == id || it.item.showId == id) }.forEach { drop(it) }; tidy() }

    private fun of(c: Connection, s: String) = if (c.kind == "jellyfin") s == "${c.serverId}/${c.userId}" else s.substringBefore('/') == c.serverId
    /** How many downloads came through [c]. */
    fun count(c: Connection) = store.saved.value.count { of(c, it.scope) }
    /** Signed out of [c]: its downloads go too. */
    fun signedOut(c: Connection, active: Boolean) {
        store.shows.value.filter { of(c, it.scope) }.forEach { store.put(it.copy(keep = 0)) }
        store.saved.value.filter { of(c, it.scope) }.forEach { drop(it) }
        store.shows.value.filter { of(c, it.scope) }.forEach { store.erase(it) }
        if (active) { reach.value = false; server.live = null }
    }

    private fun drop(r: Saved) { fetcher.stop(r.id); store.erase(r) }

    /** Shows that nothing is left of. */
    private fun tidy() = store.shows.value.filter { k -> !k.on && store.saved.value.none { it.scope == k.scope && it.item.showId == k.id } }.forEach { store.erase(it) }

    // ---- Planning ----

    private suspend fun plan() = withContext(Dispatchers.IO) {
        if (store.saved.value.none { mine(it.scope) } && store.shows.value.none { mine(it.scope) } && store.owed.none { mine(it.scope) }) return@withContext
        if (!reach.value && !look()) { fetcher.kick(); return@withContext }
        // The server and whose it is, together: another profile may be chosen while this goes on
        val (s, whose) = server.linked ?: return@withContext
        val at = whose.takeIf { '/' in it } ?: scope
        try {
            tell(s, at)
            forgive(at)
            store.shows.value.filter { mine(it.scope, at) }.forEach { follow(s, it) }
            store.saved.value.filter { mine(it.scope, at) && it.item.type != ItemType.Episode && it.id != playing }.forEach { r ->
                attempt { s.item(r.id) }?.let { seen(r, it) }
            }
            tidy()
        } catch (e: IOException) { lost() }
        fetcher.kick(); subs.kick()
    }

    /** What the server couldn't give then (it was starting, or busy) is asked for again; what it doesn't have is not. */
    private fun forgive(at: String) = store.saved.value.filter { mine(it.scope, at) && it.error?.toIntOrNull()?.let { c -> c !in listOf(400, 404, 410) } == true }
        .forEach { r -> store.change(r.scope, r.id) { it.copy(error = null) } }

    /** One show: what was watched meanwhile, on any device, and the window after it. */
    private suspend fun follow(s: MediaServer, k: Kept) {
        val fresh = attempt { read(s, k.id, k.keep) } ?: return
        if (fresh.order.isEmpty()) return
        // Its rule may have been changed while the server was asked
        val now = store.show(k.scope, k.id) ?: return
        val keep = count(now)
        val rule = fresh.copy(scope = k.scope, keep = now.keep, season = now.season)
        store.put(rule)
        val byId = fresh.order.associateBy { it.id }
        fun here() = store.saved.value.filter { it.scope == k.scope && it.item.showId == k.id }
        here().filter { it.id != playing }.forEach { r -> byId[r.id]?.let { seen(r, it) } }
        val todo = steps(fresh.order, here(), keep, playing, rule.follows)
        // The window moves only where the next ones may come down: a watched episode is better than none
        if (mayLoad()) todo.drop.forEach { drop(it) }
        for (e in todo.fetch) {
            val full = attempt { s.item(e.id) } ?: continue
            val r = record(full, byHand = false, scope = k.scope) ?: continue
            if (store.show(k.scope, k.id)?.let { count(it) != keep || it.season != rule.season } != false) return
            store.put(r)
            pictures(s, full)
        }
        pictures(s, fresh.show)
    }

    private fun seen(r: Saved, m: Item) = store.change(r.scope, r.id) { it.copy(item = it.item.copy(playCount = m.playCount, resumeMs = m.resumeMs)) }

    private suspend fun read(s: MediaServer, showId: String, keep: Int): Kept? {
        val show = s.item(showId) ?: return null
        return Kept(scope, show.copy(cast = show.cast.take(12)), s.children(showId), s.episodes(showId).map {
            it.copy(summary = null, versions = emptyList(), cast = emptyList(), directors = emptyList(), writers = emptyList(), markers = emptyList(), chapters = emptyList()) }, keep)
    }

    private fun record(m: Item, byHand: Boolean, scope: String = this.scope): Saved? {
        val v = m.version ?: return null
        val ext = v.file?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.length in 2..4 && it.all(Char::isLetterOrDigit) } ?: "mkv"
        return Saved(scope, m, byHand, System.currentTimeMillis(), store.nameFor(scope, m.id, ext), v.sizeBytes ?: 0)
    }

    /** Tells the server what was watched without it. */
    private suspend fun tell(s: MediaServer, at: String) {
        for (o in store.owed.filter { mine(it.scope, at) }) {
            try {
                o.mark?.let { s.setWatched(o.id, it) }
                if (o.over) s.setWatched(o.id, true)
                else if (o.posMs > 0) s.item(o.id)?.let { m ->
                    // Watched further on another device meanwhile: that stays
                    if (!m.isWatched && o.posMs > (m.resumeMs ?: 0)) { s.report(m, PlayState.Playing, o.posMs, o.durMs); s.report(m, PlayState.Stopped, o.posMs, o.durMs) }
                }
            } catch (e: IOException) {
                if (!e.isAnswer) throw e
                if (!e.isGone) continue // it may do next time; a title that is gone never will
            }
            store.owe(o.scope, o.id) { now -> now.takeIf { it != o } }
        }
    }

    /** Null when the server answered with an error; a lost connection goes on up. */
    private suspend fun <T> attempt(run: suspend () -> T?): T? = try { run() } catch (e: IOException) { if (e.isAnswer) null else throw e }

    /** The same for a choice by hand, which has nothing to go on up to. */
    private suspend fun <T> orNull(run: suspend () -> T?): T? = try { run() } catch (e: IOException) { null }

    internal fun pictures(s: MediaServer, m: Item) {
        for ((ref, size) in Store.picturesOf(m)) if (!store.picture(ref).isFile) {
            val url = s.imageUrl(ref, size.first, size.second) ?: continue
            runCatching { store.savePicture(ref, bytes(url)) }
        }
    }

    internal fun bytes(url: String): ByteArray =
        if (url.startsWith("file:")) File(android.net.Uri.parse(url).path!!).readBytes()
        else app.http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r -> if (!r.isSuccessful) throw IOException("HTTP ${r.code}"); r.body!!.bytes() }

    internal fun now() = android.os.SystemClock.elapsedRealtime()

    companion object {
        @Volatile private var one: Offline? = null
        fun of(ctx: Context): Offline {
            val app = ctx.app
            return one?.takeIf { it.app === app } ?: synchronized(this) {
                one?.takeIf { it.app === app } ?: Offline(ctx.applicationContext, app).also { one = it }
            }
        }
    }
}
