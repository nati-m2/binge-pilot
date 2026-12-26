package app.bingepilot.plex

import app.bingepilot.core.*

/** Plex behind the neutral [MediaServer]. The only place Plex JSON meets the app's model. */
class PlexMediaServer(
    val api: PlexServer,
    override val id: String,
    override val name: String,
    watchlist: PlexWatchlist?,
    /** OpenSubtitles' list by IMDb id, to tell which results belong to the title; null: off. */
    private val index: SubtitleIndex? = null,
) : MediaServer {
    override val kind = ServerKind.Plex
    override val features = Features(
        themeMusic = true, markers = true, delete = true, refresh = true,
        rememberTracks = true, serverConversion = true, subtitleSearch = true, subtitleUpload = true,
    )
    override val personalList: PersonalList? = watchlist?.let { PlexWatchlistList(it, api) }

    override suspend fun libraries() = api.sections().map { it.toLibrary() }

    override suspend fun browse(library: Library, start: Int, size: Int, sort: SortBy, filter: Filter): Page<Item> {
        val c = api.sectionItems(library.id, start, size, sortKey(sort), filterQuery(filter, library.type == LibraryType.Shows))
        val items = c.metadata.map { it.toItem() }
        return Page(items, c.totalSize ?: (start + items.size))
    }

    override suspend fun letters(library: Library, filter: Filter) =
        api.firstCharacters(library.id, filterQuery(filter, library.type == LibraryType.Shows)).map { it.title to it.size }
    override suspend fun genres(library: Library) = api.genres(library.id).map { Tag(it.key, it.title) }
    override suspend fun continueWatching(limit: Int) = api.onDeck(limit).map { it.toItem() }
    override suspend fun recentlyAdded(library: Library, limit: Int) = api.recentlyAdded(library.id, limit).map { it.toItem() }
    override suspend fun item(id: String) = api.metadata(id, markers = true)?.toItem()
    override suspend fun children(id: String) = api.children(id).map { it.toItem() }
    override suspend fun search(query: String, limit: Int): SearchResults {
        val hubs = api.search(query, limit).associateBy { it.type }
        fun items(type: String) = hubs[type]?.metadata.orEmpty().map { it.toItem() }
        val people = hubs["actor"]?.directories.orEmpty().mapNotNull { o ->
            fun str(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.content
            val name = str("tag") ?: return@mapNotNull null
            Tag(str("id"), name, null, str("thumb"))
        }
        return SearchResults(items("movie"), items("show"), items("episode"), people)
    }
    override suspend fun similar(id: String, limit: Int) = api.similar(id, limit).map { it.toItem() }
    override suspend fun episodes(showId: String) = api.allLeaves(showId).map { it.toItem() }

    override suspend fun setWatched(id: String, watched: Boolean) =
        if (watched) api.markWatched(id) else api.markUnwatched(id)
    override suspend fun refresh(id: String) = api.refresh(id)
    override suspend fun delete(id: String) = api.delete(id)
    override suspend fun previews(version: MediaVersion): PreviewIndex? =
        if (!version.hasPreviews) null else BifIndex.parse(api.previewIndex(version.id))

    override suspend fun rememberAudio(version: MediaVersion, track: Track) =
        api.selectStreams(version.id.toLong(), audioStreamId = track.id.toLong())
    override suspend fun rememberSubtitle(version: MediaVersion, track: Track?) =
        api.selectStreams(version.id.toLong(), subtitleStreamId = track?.id?.toLong() ?: 0L)

    override suspend fun searchSubtitles(item: Item, language: String): List<SubtitleResult> = SubTries.search(item, language, "Plex") { how ->
        val results = api.searchSubtitles(item.id, language).mapNotNull { s ->
            val key = s.key ?: return@mapNotNull null
            SubtitleResult(key, s.title ?: s.displayTitle.orEmpty(), s.languageCode, s.providerTitle,
                s.score?.toIntOrNull() ?: 0, s.hearingImpaired, s.sourceKey, s.perfectMatch == "1")
        }.sortedByDescending { it.score }
        // Which belong to this title for sure: OpenSubtitles' own list for its IMDb id (Plex's are OpenSubtitles files)
        val imdb = item.imdbId ?: item(item.id)?.imdbId
        val listed = index?.takeIf { results.isNotEmpty() }?.let { i ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { i.files(imdb, language) } }
        how(when {
            imdb == null -> "with no IMDb id for it on the server, so Plex can only search by words"
            index == null -> "IMDb id $imdb (OpenSubtitles' own list is off)"
            results.isEmpty() -> "IMDb id $imdb"
            listed == null -> "IMDb id $imdb (OpenSubtitles did not say what is under it)"
            else -> "IMDb id $imdb (${listed.ids.size}${if (listed.whole) "" else "+"} under it)"
        })
        if (listed == null) results
        else results.map { r -> SubtitleIndex.fileId(r.sourceKey)?.let { r.copy(listed = listed.has(it)) } ?: r }
    }

    override suspend fun downloadSubtitle(item: Item, result: SubtitleResult): Track? = SubTries.download(item, result) { download(item, result) }

    private suspend fun download(item: Item, result: SubtitleResult): Track? {
        val before = item(item.id)?.version?.subtitles.orEmpty().map { it.id }.toSet()
        api.downloadSubtitle(item.id, result.id)
        // The server fetches the file in the background, and may swap the first stream id
        // for another: wait until a new stream's file is really there
        repeat(15) {
            kotlinx.coroutines.delay(1000)
            item(item.id)?.version?.subtitles?.lastOrNull { it.external && it.id !in before }
                ?.takeIf { api.streamExists(it.id) }?.let { return it }
        }
        return null
    }

    override suspend fun subtitleTimes(version: MediaVersion, track: Track): List<LongRange>? {
        if (track.external || version.container?.lowercase() != "mkv") return null
        val part = version.ref ?: return null
        val number = (track.streamIndex ?: return null) + 1
        return api.fileTimes(part, number)
    }

    override fun fileUrl(version: MediaVersion): String? = version.ref?.let { api.directPlayUrl(it) }

    override suspend fun subtitleText(version: MediaVersion, track: Track): String? {
        if (track.external || version.container?.lowercase() != "mkv") return null
        val part = version.ref ?: return null
        val number = (track.streamIndex ?: return null) + 1
        return api.fileText(part, number)
    }

    override suspend fun uploadSubtitle(item: Item, name: String, language: String, srt: String): Boolean {
        api.uploadSubtitle(item.id, name, language, srt)
        return true
    }

    override suspend fun removeSubtitle(item: Item, track: Track): Boolean =
        runCatching { api.deleteStream(track.id) }.isSuccess

    override fun subtitleUrl(track: Track) =
        api.url("/library/streams/${track.id}", "X-Plex-Token" to api.token).toString()

    override fun imageUrl(ref: String?, width: Int, height: Int, blur: Int) = api.imageUrl(ref, width, height, blur)
    override fun themeUrl(item: Item) = item.theme?.let { api.mediaUrl(it) }

    override suspend fun stream(item: Item, request: StreamRequest): StreamSource {
        val v = request.version
        val converted = request.convertAudio || request.convertVideo
        if (converted) api.transcodeDecision(item.id, request.session, request.offsetMs,
            copyVideo = !request.convertVideo, copyAudio = !request.convertAudio)
        val url = if (converted) api.transcodeUrl(item.id, request.session, request.offsetMs,
                copyVideo = !request.convertVideo, copyAudio = !request.convertAudio)
            else api.directPlayUrl(v.ref ?: error("No file for ${item.id}"))
        val subs = v.subtitles.filter { it.external }.associate { t -> t.id to subtitleUrl(t) }
        return StreamSource(url, converted = converted, subtitleUrls = subs)
    }

    override suspend fun stopStream(session: String) {
        // 404: no such session (nothing left over, or already ended), which is what stopping wants
        try { api.stopTranscode(session) } catch (e: PlexException) { if (e.code != 404) throw e }
    }

    override suspend fun report(item: Item, state: PlayState, positionMs: Long, durationMs: Long) =
        api.timeline(item.id, state.name.lowercase(), positionMs, durationMs)

    companion object {
        fun sortKey(s: SortBy) = when (s) {
            SortBy.Title -> "titleSort"
            SortBy.Added -> "addedAt:desc"
            SortBy.EpisodeAdded -> "episode.addedAt:desc"
            SortBy.Released -> "originallyAvailableAt:desc"
            SortBy.Year -> "year:desc"
            SortBy.Rating -> "audienceRating:desc"
            SortBy.LastViewed -> "lastViewedAt:desc"
            SortBy.Duration -> "duration:desc"
        }

        fun filterQuery(f: Filter, isShow: Boolean): Map<String, String> = when (f) {
            Filter.All -> emptyMap()
            Filter.Unwatched -> if (isShow) mapOf("unwatchedLeaves" to "1") else mapOf("unwatched" to "1")
            Filter.InProgress -> mapOf("inProgress" to "1")
            is Filter.Genre -> mapOf("genre" to f.id)
            is Filter.Person -> mapOf("actor" to f.id)
        }
    }
}

/** Plex's online Watchlist; entries are matched to the local server by agent guid. */
private class PlexWatchlistList(private val wl: PlexWatchlist, private val api: PlexServer) : PersonalList {
    override val kind = ListKind.Watchlist
    override suspend fun entries() = wl.items().map { it.toItem() }
    override suspend fun localFor(entry: Item) = entry.externalId?.let { api.byGuid(it) }?.toItem()
    override fun keyOf(item: Item) = PlexWatchlist.discoverKey(item.externalId)
    override suspend fun add(key: String) = wl.add(key)
    override suspend fun remove(key: String) = wl.remove(key)
}

internal fun Directory.toLibrary() = Library(key, title, if (type == "show") LibraryType.Shows else LibraryType.Movies)

internal fun Metadata.toItem() = Item(
    id = ratingKey,
    type = when (type) {
        "movie" -> ItemType.Movie; "show" -> ItemType.Show
        "season" -> ItemType.Season; "episode" -> ItemType.Episode
        else -> ItemType.Other
    },
    title = title,
    externalId = guid,
    imdbId = guids?.firstOrNull { it.id.startsWith("imdb://") }?.id?.removePrefix("imdb://"),
    originalTitle = originalTitle, summary = summary, tagline = tagline, year = year,
    thumb = thumb, art = art,
    parentId = parentRatingKey, parentTitle = parentTitle, parentThumb = parentThumb, parentIndex = parentIndex,
    showId = grandparentRatingKey, showTitle = grandparentTitle, showThumb = grandparentThumb, showArt = grandparentArt,
    index = index, durationMs = duration, resumeMs = viewOffset, playCount = viewCount,
    leafCount = leafCount, viewedLeafCount = viewedLeafCount, childCount = childCount,
    releaseDate = originallyAvailableAt, contentRating = contentRating,
    audienceRating = audienceRating, rating = rating, studio = studio, addedAt = addedAt,
    libraryId = librarySectionID?.toString(), libraryTitle = librarySectionTitle,
    theme = theme,
    markers = markers.map {
        Marker(when { it.isIntro -> MarkerType.Intro; it.isCredits -> MarkerType.Credits; else -> MarkerType.Other },
            it.startTimeOffset, it.endTimeOffset)
    },
    chapters = chapters.map { Chapter(it.index, it.tag?.takeIf { t -> t.isNotBlank() }, it.startTimeOffset, it.endTimeOffset, it.thumb) },
    versions = media.mapNotNull { m -> m.parts.firstOrNull()?.let { m.toVersion(it) } },
    genres = genres.map { it.toTag() }, directors = directors.map { it.toTag() },
    writers = writers.map { it.toTag() }, cast = roles.map { it.toTag() },
)

private fun app.bingepilot.plex.Tag.toTag() = app.bingepilot.core.Tag(id?.toString(), tag, role, thumb)

private fun Media.toVersion(p: Part) = MediaVersion(
    id = p.id.toString(), ref = p.key,
    durationMs = duration ?: p.duration, bitrate = bitrate, width = width, height = height,
    container = container ?: p.container, videoCodec = videoCodec, videoResolution = videoResolution,
    audioCodec = audioCodec, audioChannels = audioChannels, file = p.file, sizeBytes = p.size,
    tracks = p.streams.mapNotNull { it.toTrack() },
    hasPreviews = p.indexes == "sd",
)

private fun Stream.toTrack(): Track? {
    val kind = when (streamType) {
        Stream.VIDEO -> TrackType.Video
        Stream.AUDIO -> TrackType.Audio
        Stream.SUBTITLE -> TrackType.Subtitle
        else -> return null
    }
    return Track(
        id = id.toString(), type = kind,
        codec = codec, language = language, languageCode = languageCode, title = title,
        label = extendedDisplayTitle ?: displayTitle, channels = channels, profile = profile,
        selected = selected, default = default, forced = forced, external = isExternal, temporary = transient == "1", sourceKey = sourceKey,
        streamIndex = index,
        dolbyVision = doviPresent, dolbyVisionProfile = doviProfile, dolbyVisionCompat = doviCompat, colorTransfer = colorTrc, bitDepth = bitDepth, frameRate = frameRate,
    )
}
