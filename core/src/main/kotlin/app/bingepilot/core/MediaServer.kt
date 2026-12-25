package app.bingepilot.core

/**
 * The one interface the app talks to. Screens and both player engines use only this;
 * a new server type is a new implementation and nothing else.
 * One instance is live at a time (the connected server).
 */
interface MediaServer {
    /** Stable id of this server (per-server settings are keyed by it). */
    val id: String
    val name: String
    val kind: ServerKind
    val features: Features
    /** Watchlist (Plex) or favorites (Jellyfin); null when the server has neither. */
    val personalList: PersonalList?

    // Browsing

    /** Movie and show libraries only. */
    suspend fun libraries(): List<Library>
    suspend fun browse(library: Library, start: Int, size: Int, sort: SortBy, filter: Filter): Page<Item>
    /** First letters of the titles under [filter], in title order, with how many start with each (empty: not offered). */
    suspend fun letters(library: Library, filter: Filter): List<Pair<String, Int>> = emptyList()
    /** Genres used in a library; [Tag.id] goes into [Filter.Genre]. */
    suspend fun genres(library: Library): List<Tag>
    /** In-progress items and next episodes. */
    suspend fun continueWatching(limit: Int = 20): List<Item>
    suspend fun recentlyAdded(library: Library, limit: Int = 20): List<Item>
    /** Full item: versions with tracks, cast and markers. Null when gone. */
    suspend fun item(id: String): Item?
    /** Seasons of a show, episodes of a season. */
    suspend fun children(id: String): List<Item>
    /** Every episode of a show, in order. */
    suspend fun episodes(showId: String): List<Item>

    /** Titles, episodes and people matching [query], from this server's libraries only. */
    suspend fun search(query: String, limit: Int = 20): SearchResults = SearchResults()

    /** Titles like this movie or show, from this server's libraries (empty when unknown). */
    suspend fun similar(id: String, limit: Int = 20): List<Item> = emptyList()

    /** Episodes before and after this one across seasons (null at either end). */
    suspend fun adjacentEpisodes(episode: Item): Pair<Item?, Item?> {
        val show = episode.showId ?: return null to null
        val all = episodes(show)
        val i = all.indexOfFirst { it.id == episode.id }
        return if (i < 0) null to null else all.getOrNull(i - 1) to all.getOrNull(i + 1)
    }

    // Actions

    suspend fun setWatched(id: String, watched: Boolean)
    suspend fun refresh(id: String)
    suspend fun delete(id: String)
    /** Remember the audio track for next time (and for other clients). */
    suspend fun rememberAudio(version: MediaVersion, track: Track)
    /** Remember the subtitle track; null turns subtitles off. */
    suspend fun rememberSubtitle(version: MediaVersion, track: Track?)

    /** Online subtitle search ([Features.subtitleSearch]); [language] is ISO 639-1. Best first. */
    suspend fun searchSubtitles(item: Item, language: String): List<SubtitleResult> = emptyList()
    /** Saves [result] next to the file and selects it; returns the new track once the server lists it. */
    suspend fun downloadSubtitle(item: Item, result: SubtitleResult): Track? = null
    /**
     * Puts a subtitle made on this device on the server ([Features.subtitleUpload]), selected, for every device that plays
     * [item]: [srt] in [language] (ISO 639-1), shown as [name]. It stays until it is deleted. False: not supported.
     */
    suspend fun uploadSubtitle(item: Item, name: String, language: String, srt: String): Boolean = false
    /** Deletes a downloaded or uploaded subtitle from the server. */
    suspend fun removeSubtitle(item: Item, track: Track): Boolean = false
    /** URL of an external subtitle track (one added after [stream] was made). */
    fun subtitleUrl(track: Track): String? = null
    /**
     * Line times (ms) of a subtitle inside the file, without fetching the file ([MkvCues]: Matroska only),
     * for sync against it ([RefSync]). Null: not readable this way.
     */
    suspend fun subtitleTimes(version: MediaVersion, track: Track): List<LongRange>? = null

    /** A text subtitle inside the file as SRT ([MkvCues.subtitleText]: Matroska only). Null: not readable this way. */
    suspend fun subtitleText(version: MediaVersion, track: Track): String? = null

    /** The file itself, for a reader on this device (the audio referee); null: this server can't. */
    fun fileUrl(version: MediaVersion): String? = null

    // URLs

    /** Server-resized image (keeps bitmaps small on a 2GB device); null for no image. */
    fun imageUrl(ref: String?, width: Int, height: Int, blur: Int = 0): String?
    /** Theme song stream, or null. */
    fun themeUrl(item: Item): String?

    // Playback

    /** Where the engine should read [StreamRequest.version] from. */
    suspend fun stream(item: Item, request: StreamRequest): StreamSource
    /** Ends a server-side conversion started by [stream] (no-op when none runs). */
    suspend fun stopStream(session: String)
    /** Progress for resume points and "now playing" on the server. */
    suspend fun report(item: Item, state: PlayState, positionMs: Long, durationMs: Long)

    /** Seek preview images made by the server, or null when it has none for [version]. */
    suspend fun previews(version: MediaVersion): PreviewIndex? = null
}

/** What the server can do; screens hide what is missing instead of asking which server it is. */
data class Features(
    val themeMusic: Boolean = false,
    val markers: Boolean = false,
    val delete: Boolean = false,
    val refresh: Boolean = false,
    /** Audio/subtitle choice saved on the server. */
    val rememberTracks: Boolean = false,
    /** Can convert audio to AC3 and/or video while streaming. */
    val serverConversion: Boolean = false,
    /** Can search and download subtitles. */
    val subtitleSearch: Boolean = false,
    /** Why this server can't search subtitles, when it could with a setup change (shown where downloads are). */
    val subtitleIssue: SubtitleIssue? = null,
    /** Takes subtitles made on the device ([MediaServer.uploadSubtitle]). */
    val subtitleUpload: Boolean = false,
)

/** Jellyfin downloads subtitles only through a plugin set up by its admin, for users allowed to manage them. */
enum class SubtitleIssue { NoProvider, NotAllowed }

/** One online subtitle; [name] is the original release name, so the user can judge the match. */
data class SubtitleResult(
    val id: String,
    val name: String,
    val languageCode: String? = null,
    val provider: String? = null,
    val score: Int = 0,
    val hearingImpaired: Boolean = false,
    /** The provider's own id, the same in every search (a downloaded [Track.sourceKey] points to it). */
    val sourceKey: String? = null,
    /** The provider has this subtitle timed to a file with this one's hash (OpenSubtitles moviehash). */
    val perfectMatch: Boolean = false,
    /** Listed under this title's IMDb id ([SubtitleIndex]): true, false, or null when unknown. */
    val listed: Boolean? = null,
)

/** A search, by kind. [people] ids filter a library ([Filter.Person]). */
data class SearchResults(
    val movies: List<Item> = emptyList(),
    val shows: List<Item> = emptyList(),
    val episodes: List<Item> = emptyList(),
    val people: List<Tag> = emptyList(),
) {
    val isEmpty get() = movies.isEmpty() && shows.isEmpty() && episodes.isEmpty() && people.isEmpty()
}

enum class ListKind { Watchlist, Favorites }

/**
 * The user's personal list. On Plex entries can be titles the server lacks
 * (shown as "not in library"); on Jellyfin every entry is local.
 */
interface PersonalList {
    val kind: ListKind
    /** List entries; [Item.id] of an entry is its list key. */
    suspend fun entries(): List<Item>
    /** The server's own item for an entry, or null when the library lacks it. */
    suspend fun localFor(entry: Item): Item?
    /** List key of a local item, or null when it can't be listed. */
    fun keyOf(item: Item): String?
    suspend fun add(key: String)
    suspend fun remove(key: String)
}

data class StreamRequest(
    val version: MediaVersion,
    val offsetMs: Long,
    /** Ask the server to convert audio to AC3 5.1 (see [AudioPolicy]). */
    val convertAudio: Boolean = false,
    /** Ask the server to convert video (e.g. 4K AV1 the device can't decode). */
    val convertVideo: Boolean = false,
    /** Fixed per device, so a new conversion replaces a leftover one. */
    val session: String,
)

data class StreamSource(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** Converted by the server (HLS). Its playlist still covers the whole item, so positions are the item's. */
    val converted: Boolean = false,
    /** URL of each external subtitle track, by [Track.id]. */
    val subtitleUrls: Map<String, String> = emptyMap(),
)
