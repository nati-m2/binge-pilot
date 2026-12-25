package app.bingepilot.offline

import android.net.Uri
import app.bingepilot.core.*
import app.bingepilot.jellyfin.JellyfinException
import app.bingepilot.plex.PlexException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

/** The server can't be reached from here, and what was asked isn't on the phone. */
class NotReached : IOException("The server is not reachable")

/** The server answered, with an error: not a lost connection. */
val Throwable.isAnswer get() = this is PlexException || this is JellyfinException
/** The error it answered with. */
val Throwable.answer get() = (this as? PlexException)?.code ?: (this as? JellyfinException)?.code
/** It has no such title, now or later. */
val Throwable.isGone get() = answer.let { it == 404 || it == 400 }

/**
 * The server as the pages and the player see it: the connected one ([live]), and when it can't be reached what was
 * downloaded, in its own words (the same ids and pictures). One for the whole run, so a page or a film goes on when
 * the connection comes or goes. A downloaded file is played from the phone also when the server is there.
 */
class OfflineServer(private val off: Offline) : MediaServer {
    /** The connected server, and the profile it was connected for ([Offline.scope]): one is never read without the other. */
    @Volatile var linked: Pair<MediaServer, String>? = null; private set
    var live: MediaServer?
        get() = linked?.first
        set(v) { linked = v?.let { it to off.scope } }

    private val up get() = off.online.value && live != null
    private val store get() = off.store
    private fun rec(id: String) = store.saved.value.firstOrNull { it.id == id && off.mine(it.scope) }
    private fun show(id: String) = store.shows.value.firstOrNull { it.id == id && off.mine(it.scope) }
    private fun here(showId: String) = store.saved.value.filter { it.done && it.item.showId == showId && off.mine(it.scope) }

    override val id get() = live?.id ?: off.app.prefs.serverId.orEmpty()
    override val name get() = live?.name ?: off.app.prefs.serverName.orEmpty()
    override val kind get() = live?.kind ?: if (off.app.isJellyfin) ServerKind.Jellyfin else ServerKind.Plex
    override val features get() = live?.takeIf { up }?.features ?: Features(markers = true, rememberTracks = true)
    override val personalList get() = live?.personalList

    /** Asks the server, looking for it first when it was lost. */
    private suspend fun <T> ask(call: suspend (MediaServer) -> T): T {
        if (!up && !off.look()) throw NotReached()
        val s = live ?: throw NotReached()
        return try { call(s) } catch (e: IOException) {
            if (!e.isAnswer) off.lost()
            throw e
        }
    }

    /** From the server, else what is on the phone ([mine]; null: it isn't). Without a server the phone answers at once. */
    private suspend fun <T : Any> either(mine: () -> T?, call: suspend (MediaServer) -> T?): T? {
        if (!up) mine()?.let { off.nudge(); return it }
        return try { ask(call) } catch (e: IOException) { if (e.isAnswer) throw e; mine() ?: throw e }
    }

    // Browsing

    override suspend fun libraries() = ask { it.libraries() }
    override suspend fun browse(library: Library, start: Int, size: Int, sort: SortBy, filter: Filter) = ask { it.browse(library, start, size, sort, filter) }
    override suspend fun letters(library: Library, filter: Filter) = ask { it.letters(library, filter) }
    override suspend fun genres(library: Library) = ask { it.genres(library) }
    override suspend fun continueWatching(limit: Int) = ask { it.continueWatching(limit) }
    override suspend fun recentlyAdded(library: Library, limit: Int) = ask { it.recentlyAdded(library, limit) }
    override suspend fun search(query: String, limit: Int) = ask { it.search(query, limit) }
    override suspend fun similar(id: String, limit: Int): List<Item> = if (up) ask { it.similar(id, limit) } else emptyList()

    override suspend fun item(id: String): Item? = either({ rec(id)?.takeIf { it.done }?.let { off.asPlayed(it) } ?: show(id)?.let { showHere(it) } }) { it.item(id) }

    override suspend fun children(id: String): List<Item> = either({
        show(id)?.let { k ->
            val eps = here(id)
            k.seasons.filter { s -> eps.any { it.item.parentId == s.id || it.item.parentIndex == s.index } }
        } ?: store.saved.value.filter { it.done && it.item.parentId == id && off.mine(it.scope) }.map { it.item }.ifEmpty { null }
    }) { it.children(id) }.orEmpty()

    override suspend fun episodes(showId: String): List<Item> = either({ here(showId).map { it.item }.ifEmpty { null } }) { it.episodes(showId) }.orEmpty()

    /** The show, counting what is on the phone. */
    private fun showHere(k: Kept): Item? {
        val eps = here(k.id).ifEmpty { return null }
        return k.show.copy(leafCount = eps.size, viewedLeafCount = eps.count { it.item.isWatched })
    }

    override suspend fun adjacentEpisodes(episode: Item): Pair<Item?, Item?> = either({
        // Only the very next one: jumping over an episode that isn't here would spoil it
        episode.showId?.let { show(it) }?.let { k ->
            val i = k.order.indexOfFirst { it.id == episode.id }
            fun at(n: Int) = k.order.getOrNull(n)?.let { rec(it.id) }?.takeIf { it.done }?.item
            if (i < 0) null to null else at(i - 1) to at(i + 1)
        }
    }) { it.adjacentEpisodes(episode) } ?: (null to null)

    // Actions

    override suspend fun setWatched(id: String, watched: Boolean) {
        off.mark(id, watched)
        try {
            ask { it.setWatched(id, watched) }
            store.owe(off.scope, id) { null }
        } catch (e: IOException) {
            if (e.isAnswer) throw e
            store.owe(off.scope, id) { it.copy(posMs = 0, over = false, mark = watched) }
        }
        off.kick()
    }

    override suspend fun refresh(id: String) = ask { it.refresh(id) }
    override suspend fun delete(id: String) { ask { it.delete(id) }; off.gone(id) }

    override suspend fun rememberAudio(version: MediaVersion, track: Track) {
        val r = recOf(version)
        if (r != null) store.change(r.scope, r.id) { s ->
            s.copy(item = s.item.copy(versions = s.item.versions.map { v -> if (v.id != version.id) v else
                v.copy(tracks = v.tracks.map { if (it.type == TrackType.Audio) it.copy(selected = it.id == track.id) else it }) }))
        }
        if (up || r == null) ask { it.rememberAudio(version, track) }
    }

    override suspend fun rememberSubtitle(version: MediaVersion, track: Track?) {
        val r = recOf(version)
        if (r != null) store.change(r.scope, r.id) { it.copy(subPick = track?.id.orEmpty()) }
        if (up || r == null) ask { it.rememberSubtitle(version, track) }
    }

    override suspend fun searchSubtitles(item: Item, language: String) = if (up) ask { it.searchSubtitles(item, language) } else emptyList()
    override suspend fun downloadSubtitle(item: Item, result: SubtitleResult) = ask { it.downloadSubtitle(item, result) }
    override suspend fun uploadSubtitle(item: Item, name: String, language: String, srt: String) = up && ask { it.uploadSubtitle(item, name, language, srt) }
    override suspend fun removeSubtitle(item: Item, track: Track) = up && ask { it.removeSubtitle(item, track) }

    override fun subtitleUrl(track: Track): String? {
        val mine = if (up && !track.id.startsWith(SavedSub.OWN)) null
            else store.saved.value.firstNotNullOfOrNull { r -> r.subs.firstOrNull { it.track.id == track.id } }?.let { store.subOf(it) }?.takeIf { it.isFile }
        return mine?.let { Uri.fromFile(it).toString() } ?: live?.subtitleUrl(track)
    }

    override suspend fun subtitleTimes(version: MediaVersion, track: Track): List<LongRange>? {
        val f = readable(version, track) ?: return if (up) ask { it.subtitleTimes(version, track) } else null
        return withContext(Dispatchers.IO) { runCatching { RandomAccessFile(f, "r").use { r -> MkvCues.subtitleTimes(r::part, track.streamIndex!! + 1) } }.getOrNull() }
    }

    override suspend fun subtitleText(version: MediaVersion, track: Track): String? {
        val f = readable(version, track) ?: return if (up) ask { it.subtitleText(version, track) } else null
        return withContext(Dispatchers.IO) {
            val job = coroutineContext[Job]
            runCatching { RandomAccessFile(f, "r").use { r -> MkvCues.text(r::part, { from(f, it) }, track.streamIndex!! + 1, { job?.isActive != false }) } }.getOrNull()
        }
    }

    private fun readable(v: MediaVersion, t: Track): File? =
        fileOf(v)?.takeIf { !t.external && t.streamIndex != null && v.container?.lowercase()?.contains("mkv") == true }

    override fun fileUrl(version: MediaVersion): String? = if (up) live?.fileUrl(version) else null

    // Pictures

    override fun imageUrl(ref: String?, width: Int, height: Int, blur: Int): String? {
        if (ref == null) return null
        if (up) return live?.imageUrl(ref, width, height, blur)
        return store.picture(ref).takeIf { it.isFile }?.let { Uri.fromFile(it).toString() } ?: live?.imageUrl(ref, width, height, blur)
    }

    override fun themeUrl(item: Item) = if (up) live?.themeUrl(item) else null
    override suspend fun previews(version: MediaVersion) = if (up) ask { it.previews(version) } else null

    // Playback

    private fun recOf(v: MediaVersion) = store.saved.value.firstOrNull { r -> r.done && r.item.version?.let { it.id == v.id && (v.sizeBytes == null || it.sizeBytes == v.sizeBytes) } == true && off.mine(r.scope) }
    private fun fileOf(v: MediaVersion): File? = recOf(v)?.let { store.fileOf(it) }?.takeIf { it.isFile }

    override suspend fun stream(item: Item, request: StreamRequest): StreamSource {
        val f = fileOf(request.version)
        if (f == null || request.convertAudio || request.convertVideo) return ask { it.stream(item, request) }
        val subs = request.version.subtitles.filter { it.external }.mapNotNull { t -> subtitleUrl(t)?.let { t.id to it } }.toMap()
        return StreamSource(Uri.fromFile(f).toString(), subtitleUrls = subs)
    }

    override suspend fun stopStream(session: String) { if (up) ask { it.stopStream(session) } }

    override suspend fun report(item: Item, state: PlayState, positionMs: Long, durationMs: Long) {
        off.watched(item.id, positionMs, durationMs)
        if (up) try {
            ask { it.report(item, state, positionMs, durationMs) }
            store.owe(off.scope, item.id) { o -> o.takeIf { it.over || it.mark != null } } // it knows a newer position now
            return
        } catch (e: IOException) { if (e.isAnswer) throw e }
        if (positionMs >= FROM_START) store.owe(off.scope, item.id) { it.copy(posMs = positionMs, durMs = durationMs, over = it.over || isOver(item, positionMs, durationMs)) }
    }
}

/** [length] bytes from [offset], fewer at the end of the file. */
private fun RandomAccessFile.part(offset: Long, length: Int): ByteArray {
    if (offset >= length()) return ByteArray(0)
    seek(offset)
    return ByteArray(minOf(length.toLong(), length() - offset).toInt()).also { readFully(it) }
}

private fun from(f: File, offset: Long): InputStream? {
    if (f.length() - offset !in 0..MkvCues.MAX_SCAN) return null
    return f.inputStream().also { it.channel.position(offset) }.buffered()
}
