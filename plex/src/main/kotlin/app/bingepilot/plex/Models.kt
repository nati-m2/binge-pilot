package app.bingepilot.plex

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// plex.tv

@Serializable
data class Pin(
    val id: Long,
    val code: String,
    val authToken: String? = null,
    val expiresIn: Int? = null,
)

@Serializable
data class PlexUser(
    val id: Long = 0,
    /** The same as [HomeUser.uuid] for this account. */
    val uuid: String = "",
    val username: String = "",
    val title: String = "",
    val thumb: String? = null,
)

/** A Plex Home member (profile). */
@Serializable
data class HomeUser(
    val id: Long = 0,
    val uuid: String = "",
    val title: String = "",
    val thumb: String? = null,
    /** Has a PIN. */
    val protected: Boolean = false,
    val admin: Boolean = false,
)

@Serializable
internal data class HomeUsers(val users: List<HomeUser> = emptyList())

@Serializable
internal data class SwitchedUser(val authToken: String? = null)

@Serializable
data class Resource(
    val name: String,
    val clientIdentifier: String,
    val provides: String = "",
    val owned: Boolean = false,
    val accessToken: String? = null,
    val presence: Boolean = false,
    val connections: List<Connection> = emptyList(),
) {
    val isServer get() = provides.split(',').contains("server")
}

@Serializable
data class Connection(
    val protocol: String = "http",
    val address: String = "",
    val port: Int = 32400,
    val uri: String,
    val local: Boolean = false,
    val relay: Boolean = false,
    @SerialName("IPv6") val ipv6: Boolean = false,
)

// Media server

@Serializable
data class ContainerResponse(
    @SerialName("MediaContainer") val container: MediaContainer,
)

@Serializable
data class MediaContainer(
    val size: Int = 0,
    val totalSize: Int? = null,
    val offset: Int? = null,
    val machineIdentifier: String? = null,
    val friendlyName: String? = null,
    val version: String? = null,
    val title1: String? = null,
    val title2: String? = null,
    @SerialName("Directory") val directories: List<Directory> = emptyList(),
    @SerialName("Metadata") val metadata: List<Metadata> = emptyList(),
    @SerialName("Hub") val hubs: List<Hub> = emptyList(),
    /** Subtitle search results. */
    @SerialName("Stream") val streams: List<Stream> = emptyList(),
)

/** A library section, from /library/sections. */
@Serializable
data class Directory(
    val key: String,
    val title: String,
    val type: String = "",
    val thumb: String? = null,
    val art: String? = null,
    val hidden: Int = 0,
    /** Item count, in /firstCharacter. */
    val size: Int = 0,
)

@Serializable
data class Hub(
    val hubIdentifier: String = "",
    val title: String = "",
    val type: String = "",
    val key: String? = null,
    val size: Int = 0,
    @SerialName("Metadata") val metadata: List<Metadata> = emptyList(),
    /** Tags in search hubs (actors, genres...); kept loose, their fields differ by hub. */
    @SerialName("Directory") val directories: List<kotlinx.serialization.json.JsonObject> = emptyList(),
)

@Serializable
data class GuidRef(val id: String = "")

@Serializable
data class Metadata(
    val ratingKey: String,
    val key: String = "",
    /** plex://movie/<id> for the new agents; links a local item to the Watchlist. */
    val guid: String? = null,
    /** imdb://tt..., tmdb://..., tvdb://... */
    @SerialName("Guid") val guids: List<GuidRef>? = null,
    val type: String = "",
    val title: String = "",
    val titleSort: String? = null,
    val originalTitle: String? = null,
    val summary: String? = null,
    val tagline: String? = null,
    val year: Int? = null,
    val thumb: String? = null,
    val art: String? = null,
    val parentRatingKey: String? = null,
    val parentTitle: String? = null,
    val parentThumb: String? = null,
    val parentIndex: Int? = null,
    val grandparentRatingKey: String? = null,
    val grandparentTitle: String? = null,
    val grandparentThumb: String? = null,
    val grandparentArt: String? = null,
    val index: Int? = null,
    val duration: Long? = null,
    val viewOffset: Long? = null,
    val viewCount: Int? = null,
    val leafCount: Int? = null,
    val viewedLeafCount: Int? = null,
    val childCount: Int? = null,
    val originallyAvailableAt: String? = null,
    val contentRating: String? = null,
    val audienceRating: Double? = null,
    val rating: Double? = null,
    val studio: String? = null,
    val addedAt: Long? = null,
    val librarySectionID: Int? = null,
    val librarySectionTitle: String? = null,
    /** Theme song path (shows), played through the server. */
    val theme: String? = null,
    @SerialName("Marker") val markers: List<Marker> = emptyList(),
    @SerialName("Chapter") val chapters: List<PlexChapter> = emptyList(),
    @SerialName("Media") val media: List<Media> = emptyList(),
    @SerialName("Genre") val genres: List<Tag> = emptyList(),
    @SerialName("Director") val directors: List<Tag> = emptyList(),
    @SerialName("Writer") val writers: List<Tag> = emptyList(),
    @SerialName("Role") val roles: List<Tag> = emptyList(),
) {
    val isWatched get() = (viewCount ?: 0) > 0 ||
        (leafCount != null && leafCount > 0 && leafCount == viewedLeafCount)
    val unwatchedLeaves get() = if (leafCount == null) null else leafCount - (viewedLeafCount ?: 0)
    val progress: Float?
        get() = if (viewOffset != null && duration != null && duration > 0)
            (viewOffset.toFloat() / duration).coerceIn(0f, 1f) else null

    /** Poster to show in a grid: episodes fall back to the show poster. */
    val posterPath get() = if (type == "episode") grandparentThumb ?: parentThumb ?: thumb else thumb ?: parentThumb
    val backdropPath get() = art ?: grandparentArt
}

@Serializable
data class Tag(
    /** Tag id; for cast it filters a library by actor (actor=<id>). */
    val id: Long? = null,
    val tag: String = "",
    /** Character name, for cast entries. */
    val role: String? = null,
    /** Photo URL, for cast entries (often on plex's metadata host; fetched via the server). */
    val thumb: String? = null,
)

/** Chapter of the file (needs includeChapters=1); [tag] is its title when the file has one. */
@Serializable
data class PlexChapter(
    val index: Int = 0,
    val tag: String? = null,
    val startTimeOffset: Long = 0,
    val endTimeOffset: Long = 0,
    val thumb: String? = null,
)

/** Intro/credits range from the server's analysis (needs includeMarkers=1). */
@Serializable
data class Marker(
    val type: String = "",
    val startTimeOffset: Long = 0,
    val endTimeOffset: Long = 0,
) {
    val isIntro get() = type == "intro"
    val isCredits get() = type == "credits"
}

@Serializable
data class Media(
    val id: Long = 0,
    val duration: Long? = null,
    val bitrate: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val container: String? = null,
    val videoCodec: String? = null,
    val videoResolution: String? = null,
    val videoProfile: String? = null,
    val audioCodec: String? = null,
    val audioChannels: Int? = null,
    @SerialName("Part") val parts: List<Part> = emptyList(),
)

@Serializable
data class Part(
    val id: Long,
    val key: String,
    val duration: Long? = null,
    val file: String? = null,
    val size: Long? = null,
    val container: String? = null,
    /** "sd" when the server made preview thumbnails (BIF). */
    val indexes: String? = null,
    @SerialName("Stream") val streams: List<Stream> = emptyList(),
) {
    val audioStreams get() = streams.filter { it.streamType == Stream.AUDIO }
    val subtitleStreams get() = streams.filter { it.streamType == Stream.SUBTITLE }
    val videoStream get() = streams.firstOrNull { it.streamType == Stream.VIDEO }
}

@Serializable
data class Stream(
    val id: Long,
    val streamType: Int,
    val codec: String? = null,
    val index: Int? = null,
    val key: String? = null,
    val language: String? = null,
    val languageCode: String? = null,
    val languageTag: String? = null,
    val title: String? = null,
    val displayTitle: String? = null,
    val extendedDisplayTitle: String? = null,
    val channels: Int? = null,
    val profile: String? = null,
    val selected: Boolean = false,
    val default: Boolean = false,
    val forced: Boolean = false,
    @SerialName("DOVIPresent") val doviPresent: Boolean = false,
    @SerialName("DOVIProfile") val doviProfile: Int? = null,
    @SerialName("DOVIBLCompatID") val doviCompat: Int? = null,
    val colorTrc: String? = null,
    val bitDepth: Int? = null,
    val frameRate: Double? = null,
    /** "1" on a downloaded subtitle: the server deletes it once another subtitle (or none) is selected. */
    val transient: String? = null,
    // Subtitle search results only
    val score: String? = null,
    val providerTitle: String? = null,
    val hearingImpaired: Boolean = false,
    /** Search results and downloaded subtitles: the provider's id (the same in every search). */
    val sourceKey: String? = null,
    /** "1": timed to a file with this one's hash. */
    val perfectMatch: String? = null,
) {
    /** External subtitle files have a key; embedded ones don't. */
    val isExternal get() = key != null

    companion object {
        const val VIDEO = 1
        const val AUDIO = 2
        const val SUBTITLE = 3
    }
}
