package app.bingepilot.core

/*
 * Server-neutral model. Every server adapter (Plex, Jellyfin, ...) maps its own JSON to these.
 * Ids and image refs are opaque strings: only the adapter that made them knows what is inside.
 */

enum class ServerKind { Plex, Jellyfin }

enum class LibraryType { Movies, Shows, PersonalList }

data class Library(val id: String, val title: String, val type: LibraryType)

enum class ItemType { Movie, Show, Season, Episode, Other }

data class Item(
    val id: String,
    val type: ItemType,
    val title: String,
    /** Id on the server's metadata provider; links a local item to the personal list. */
    val externalId: String? = null,
    val originalTitle: String? = null,
    /** IMDb id of this movie or episode ("tt13932680"), when the server has one. */
    val imdbId: String? = null,
    val summary: String? = null,
    val tagline: String? = null,
    val year: Int? = null,
    /** Poster for movies/shows/seasons, still frame for episodes. */
    val thumb: String? = null,
    val art: String? = null,
    /** Season of an episode, show of a season. */
    val parentId: String? = null,
    val parentTitle: String? = null,
    val parentThumb: String? = null,
    /** Season number of an episode. */
    val parentIndex: Int? = null,
    /** Show of an episode. */
    val showId: String? = null,
    val showTitle: String? = null,
    val showThumb: String? = null,
    val showArt: String? = null,
    /** Episode or season number. */
    val index: Int? = null,
    val durationMs: Long? = null,
    val resumeMs: Long? = null,
    val playCount: Int? = null,
    /** Episodes under a show/season, and how many were watched. */
    val leafCount: Int? = null,
    val viewedLeafCount: Int? = null,
    val childCount: Int? = null,
    /** yyyy-MM-dd */
    val releaseDate: String? = null,
    val contentRating: String? = null,
    val audienceRating: Double? = null,
    val rating: Double? = null,
    val studio: String? = null,
    val addedAt: Long? = null,
    val libraryId: String? = null,
    val libraryTitle: String? = null,
    /** Theme song ref; play it via [MediaServer.themeUrl]. */
    val theme: String? = null,
    val markers: List<Marker> = emptyList(),
    /** Chapters inside the file, in order (full items only). */
    val chapters: List<Chapter> = emptyList(),
    val versions: List<MediaVersion> = emptyList(),
    val genres: List<Tag> = emptyList(),
    val directors: List<Tag> = emptyList(),
    val writers: List<Tag> = emptyList(),
    val cast: List<Tag> = emptyList(),
) {
    val isWatched get() = (playCount ?: 0) > 0 ||
        (leafCount != null && leafCount > 0 && leafCount == viewedLeafCount)
    val unwatchedLeaves get() = if (leafCount == null) null else leafCount - (viewedLeafCount ?: 0)
    val progress: Float?
        get() = if (resumeMs != null && durationMs != null && durationMs > 0)
            (resumeMs.toFloat() / durationMs).coerceIn(0f, 1f) else null

    /** Poster to show in a grid: episodes fall back to the show poster. */
    val posterPath get() = if (type == ItemType.Episode) showThumb ?: parentThumb ?: thumb else thumb ?: parentThumb
    val backdropPath get() = art ?: showArt
    /** The default (first) version of a playable item. */
    val version get() = versions.firstOrNull()
}

/** A genre, person or other tag. [id] filters a library by it, when the server gives one. */
data class Tag(
    val id: String? = null,
    val name: String,
    /** Character name, for cast entries. */
    val role: String? = null,
    val thumb: String? = null,
)

enum class MarkerType { Intro, Credits, Other }

data class Marker(val type: MarkerType, val startMs: Long, val endMs: Long)

/** A chapter of the file; [thumb] is an image ref for [MediaServer.imageUrl]. */
data class Chapter(val index: Int, val title: String?, val startMs: Long, val endMs: Long, val thumb: String? = null)

/** One playable file of an item (a movie can have several versions). */
data class MediaVersion(
    val id: String,
    /** The adapter's own locator for the file (Plex: part key). */
    val ref: String? = null,
    val durationMs: Long? = null,
    /** kb/s */
    val bitrate: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
    val container: String? = null,
    val videoCodec: String? = null,
    /** "4k", "1080", "720", "sd" */
    val videoResolution: String? = null,
    val audioCodec: String? = null,
    val audioChannels: Int? = null,
    val file: String? = null,
    val sizeBytes: Long? = null,
    val tracks: List<Track> = emptyList(),
    /** The server has seek preview images for this file ([MediaServer.previews]). */
    val hasPreviews: Boolean = false,
) {
    val video get() = tracks.firstOrNull { it.type == TrackType.Video }
    val audio get() = tracks.filter { it.type == TrackType.Audio }
    val subtitles get() = tracks.filter { it.type == TrackType.Subtitle }

    /** Bigger than Full HD (2K and up); a few rows over 1080 (1920x1082 encodes) still count as 1080p. */
    val aboveFullHd get() = (width ?: 0) > 2048 || (height ?: 0) > 1200
}

enum class TrackType { Video, Audio, Subtitle }

data class Track(
    val id: String,
    val type: TrackType,
    val codec: String? = null,
    val language: String? = null,
    /** ISO 639 code when the server gives one. */
    val languageCode: String? = null,
    val title: String? = null,
    /** Human label made by the server ("English (AC3 5.1)"). */
    val label: String? = null,
    val channels: Int? = null,
    val profile: String? = null,
    /** Chosen for this item (remembered on the server). */
    val selected: Boolean = false,
    val default: Boolean = false,
    val forced: Boolean = false,
    /** A separate subtitle file rather than one inside the container. */
    val external: Boolean = false,
    /** Kept by the server only while it is the selected subtitle (Plex: a downloaded one). */
    val temporary: Boolean = false,
    /** A downloaded subtitle: its [SubtitleResult.sourceKey], to download it again. */
    val sourceKey: String? = null,
    /** Position of the track in the file (0-based, all kinds counted); Matroska track number = this + 1. */
    val streamIndex: Int? = null,
    val dolbyVision: Boolean = false,
    /** Dolby Vision profile (5, 7, 8...) when known. */
    val dolbyVisionProfile: Int? = null,
    /** Dolby Vision base-layer compatibility: 0 = none (DV-only, profile 5), 1 = HDR10, 2 = SDR, 4 = HLG, 6 = Blu-ray HDR10. */
    val dolbyVisionCompat: Int? = null,
    val colorTransfer: String? = null,
    val bitDepth: Int? = null,
    val frameRate: Double? = null,
) {
    /** As the server calls it; a translation of ours without the episode it is for ([SubText.signed]), which is the one on screen. */
    val displayName get() = (label ?: language ?: codec.orEmpty()).let { l ->
        SubText.uploadedBy(title)?.let { by -> l.replace(title!!, by) } ?: l }
    val isHdr10 get() = colorTransfer == "smpte2084"
    /** Dolby Vision with no HDR10/SDR layer to fall back to: only a Dolby Vision display shows its colours right. */
    val isDolbyVisionOnly get() = dolbyVision && (dolbyVisionProfile == 5 || dolbyVisionCompat == 0)
}

data class Page<T>(val items: List<T>, val total: Int)

enum class SortBy { Title, Added, EpisodeAdded, Released, Year, Rating, LastViewed, Duration }

sealed interface Filter {
    data object All : Filter
    data object Unwatched : Filter
    data object InProgress : Filter
    data class Genre(val id: String) : Filter
    data class Person(val id: String) : Filter
}

enum class PlayState { Playing, Paused, Stopped }
