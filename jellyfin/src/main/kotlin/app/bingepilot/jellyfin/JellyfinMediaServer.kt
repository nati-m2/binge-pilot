package app.bingepilot.jellyfin

import app.bingepilot.core.*
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Jellyfin behind the neutral [MediaServer]. The only place Jellyfin JSON meets the app's model.
 * Phase 1: browse, direct play, progress, favorites, theme music, media segments.
 * Subtitle search and download only through a server plugin ([subtitleProviders]), like Plex does it on its side.
 * Not yet: server conversion, seek previews, remembered tracks.
 */
class JellyfinMediaServer(
    val api: JellyfinApi,
    override val id: String,
    override val name: String,
    /** The signed-in user may delete and refresh items (an administrator, or deletion allowed). */
    admin: Boolean = false,
    canDelete: Boolean = admin,
    /** Subtitle plugins on the server (read once per connection); none: no downloads. */
    subtitleProviders: List<String> = emptyList(),
    /** The user may search and download subtitles (policy "subtitle management"; admins always). */
    canManageSubtitles: Boolean = admin,
) : MediaServer {
    override val kind = ServerKind.Jellyfin
    private val subtitleIssue = when {
        subtitleProviders.isEmpty() -> SubtitleIssue.NoProvider
        !canManageSubtitles -> SubtitleIssue.NotAllowed
        else -> null
    }
    override val features = Features(
        themeMusic = true, markers = true, delete = canDelete, refresh = admin,
        rememberTracks = false, serverConversion = false,
        subtitleSearch = subtitleIssue == null, subtitleIssue = subtitleIssue,
    )
    override val personalList: PersonalList = Favorites(api)

    /** Play session per item being reported, so start/progress/stop belong together on the server. */
    private val sessions = ConcurrentHashMap<String, String>()

    override suspend fun libraries() = api.views().mapNotNull { v ->
        when (v.collectionType) {
            "movies" -> Library(v.id, v.name, LibraryType.Movies)
            "tvshows" -> Library(v.id, v.name, LibraryType.Shows)
            else -> null
        }
    }

    override suspend fun browse(library: Library, start: Int, size: Int, sort: SortBy, filter: Filter): Page<Item> {
        val (by, order) = sortKey(sort, library.type == LibraryType.Shows)
        val p = api.libraryItems(library.id, types(library), start, size, by, order, filterQuery(filter))
        return Page(p.items.map { it.toItem() }, p.total)
    }

    override suspend fun letters(library: Library, filter: Filter): List<Pair<String, Int>> {
        // No server endpoint counts by first letter: count the sort names ourselves (no images, no user data)
        val names = api.sortNames(library.id, types(library), filterQuery(filter))
        return firstLetters(names.map { (it.sortName ?: it.name) })
    }

    override suspend fun genres(library: Library) = api.genres(library.id).map { Tag(it.id, it.name) }

    override suspend fun continueWatching(limit: Int): List<Item> {
        // Plex merges these on the server; here: in-progress first, then next episodes of other shows
        val resume = api.resume(limit)
        val shows = resume.mapNotNull { it.seriesId }.toSet()
        val next = runCatching { api.nextUp(limit) }.getOrDefault(emptyList()).filter { it.seriesId !in shows }
        return (resume + next).distinctBy { it.id }.take(limit).map { it.toItem() }
    }

    override suspend fun recentlyAdded(library: Library, limit: Int) = api.latest(library.id, limit).map { it.toItem() }

    override suspend fun item(id: String): Item? {
        val b = api.item(id) ?: return null
        val item = b.toItem(full = true)
        val markers = if (b.type == "Episode" || b.type == "Movie") api.segments(id).mapNotNull { it.toMarker() } else emptyList()
        val theme = if (b.type == "Series" || b.type == "Movie" || b.type == "Season" || b.type == "Episode")
            runCatching { api.themeSongs(id).firstOrNull()?.id }.getOrNull() else null
        return markDownload(item.copy(markers = markers, theme = theme))
    }

    /**
     * The subtitle downloaded for each item, by item id. Jellyfin keeps a download as an ordinary file beside the
     * video; marked [Track.temporary] here, it acts like Plex's: one per item, gone once another subtitle is chosen
     * (SubPilot tries several and cleans up after itself through that).
     */
    private val downloads = ConcurrentHashMap<String, String>()

    private fun markDownload(item: Item): Item {
        val d = downloads[item.id] ?: return item
        val v = item.version ?: return item
        if (v.tracks.none { it.id == d }) { downloads.remove(item.id, d); return item }
        val tracks = v.tracks.map { t ->
            when {
                t.id == d -> t.copy(temporary = true, selected = true)
                t.type == TrackType.Subtitle -> t.copy(selected = false)
                else -> t
            }
        }
        return item.copy(versions = listOf(v.copy(tracks = tracks)) + item.versions.drop(1))
    }

    override suspend fun children(id: String) = api.children(id).filter { it.type != "Folder" }.map { it.toItem() }
    override suspend fun episodes(showId: String) = api.episodes(showId).map { it.toItem() }

    override suspend fun search(query: String, limit: Int): SearchResults {
        val found = api.search(query, "Movie,Series,Episode", limit).map { it.toItem() }
        val people = runCatching { api.persons(query, limit) }.getOrDefault(emptyList()).map {
            Tag(it.id, it.name, null, it.primaryImageTag?.let { t -> ref(it.id, "Primary", null, t) })
        }
        return SearchResults(found.filter { it.type == ItemType.Movie }, found.filter { it.type == ItemType.Show },
            found.filter { it.type == ItemType.Episode }, people)
    }

    override suspend fun similar(id: String, limit: Int) = api.similar(id, limit).map { it.toItem() }

    // Actions

    override suspend fun setWatched(id: String, watched: Boolean) = api.setPlayed(id, watched)
    override suspend fun refresh(id: String) = api.refresh(id)
    override suspend fun delete(id: String) = api.delete(id)
    // Jellyfin keeps no track choice per item; the player still matches by language (TrackMatcher)
    override suspend fun rememberAudio(version: MediaVersion, track: Track) {}
    override suspend fun rememberSubtitle(version: MediaVersion, track: Track?) {
        // Another subtitle chosen: the download goes, as on Plex (Jellyfin remembers no choice itself)
        val d = version.tracks.firstOrNull { it.temporary && it.id != track?.id } ?: return
        val (itemId, _, index) = externalSub(d.id) ?: return
        if (runCatching { api.deleteSubtitle(itemId, index) }.isSuccess) downloads.remove(itemId, d.id)
    }

    override suspend fun subtitleTimes(version: MediaVersion, track: Track): List<LongRange>? {
        if (track.external || version.container?.lowercase()?.contains("mkv") != true) return null
        val number = (track.streamIndex ?: return null) + 1
        return api.fileTimes(fileUrl(version) ?: return null, number)
    }

    override suspend fun subtitleText(version: MediaVersion, track: Track): String? {
        if (track.external || version.container?.lowercase()?.contains("mkv") != true) return null
        val number = (track.streamIndex ?: return null) + 1
        return api.fileText(fileUrl(version) ?: return null, number)
    }

    // Subtitles, through the server's plugin

    override suspend fun searchSubtitles(item: Item, language: String): List<SubtitleResult> =
        if (!features.subtitleSearch) emptyList() else SubTries.search(item, language, "Jellyfin") { how ->
            how(item.imdbId?.let { "IMDb id $it" } ?: "with no IMDb id for it on the server")
            search(item, language)
        }

    private suspend fun search(item: Item, language: String): List<SubtitleResult> {
        val lang3 = runCatching { Locale(language).isO3Language }.getOrNull()?.takeIf { it.isNotEmpty() } ?: language
        val found = api.remoteSubtitles(item.id, lang3)
        // Human subtitles only: SubPilot makes its own translation when none fits
        return found.filter { it.id != null && it.aiTranslated != true && it.machineTranslated != true }
            .mapIndexed { i, s ->
                SubtitleResult(s.id!!, s.name ?: s.id, language, s.providerName,
                    // The plugin's order is its ranking; a file-hash match goes first
                    score = (if (s.isHashMatch == true) 1000 else 0) + (found.size - i),
                    hearingImpaired = s.hearingImpaired == true, sourceKey = s.id, perfectMatch = s.isHashMatch == true,
                    // The plugin keeps only results for this episode (its season and number) or this movie's IMDb id,
                    // as Plex's are checked against SubtitleIndex. A movie without one is searched by name: not listed
                    listed = item.type == ItemType.Episode || item.imdbId != null)
            }.sortedByDescending { it.score }
    }

    override suspend fun downloadSubtitle(item: Item, result: SubtitleResult): Track? = SubTries.download(item, result) { download(item, result) }

    private suspend fun download(item: Item, result: SubtitleResult): Track? {
        // One download per item: the one this replaces goes first (deleting after would renumber the new file)
        downloads.remove(item.id)?.let { old -> externalSub(old)?.let { (id, _, i) -> runCatching { api.deleteSubtitle(id, i) } } }
        val before = item(item.id)?.version?.subtitles.orEmpty().map { it.id }.toSet()
        api.downloadRemoteSubtitle(item.id, result.id)
        // Saved beside the video; the item lists it once the server has scanned it again
        repeat(15) {
            val fresh = item(item.id)?.version?.subtitles?.lastOrNull { it.external && it.id !in before }
            if (fresh != null) {
                downloads[item.id] = fresh.id
                return fresh.copy(sourceKey = result.sourceKey, temporary = true, selected = true)
            }
            kotlinx.coroutines.delay(1000)
        }
        return null
    }

    override suspend fun removeSubtitle(item: Item, track: Track): Boolean {
        val (itemId, _, index) = externalSub(track.id) ?: return false
        return runCatching { api.deleteSubtitle(itemId, index) }.isSuccess.also { if (it) downloads.remove(item.id, track.id) }
    }

    override fun subtitleUrl(track: Track): String? {
        val (itemId, sourceId, index) = externalSub(track.id) ?: return null
        return api.subtitleUrl(itemId, sourceId, index, subtitleFormat(track.codec))
    }

    override fun fileUrl(version: MediaVersion): String? =
        version.ref?.let { api.fileUrl(it, version.id, extension(version.file)) }

    // URLs

    override fun imageUrl(ref: String?, width: Int, height: Int, blur: Int): String? {
        val r = parseRef(ref) ?: return null
        return api.imageUrl(r.itemId, r.type, r.index, r.tag, width, height, blur)
    }

    override fun themeUrl(item: Item) = item.theme?.let { api.audioUrl(it) }

    // Playback

    override suspend fun stream(item: Item, request: StreamRequest): StreamSource {
        val v = request.version
        val itemId = v.ref ?: error("No file for ${item.id}")
        val url = api.fileUrl(itemId, v.id, extension(v.file))
        val subs = v.subtitles.filter { it.external }.mapNotNull { t -> subtitleUrl(t)?.let { t.id to it } }.toMap()
        return StreamSource(url, headers = mapOf("Authorization" to api.authorizationHeader()), subtitleUrls = subs)
    }

    override suspend fun stopStream(session: String) {}

    override suspend fun report(item: Item, state: PlayState, positionMs: Long, durationMs: Long) {
        val ticks = positionMs * TICKS_PER_MS
        val source = item.version?.id
        if (state == PlayState.Stopped) {
            val s = sessions.remove(item.id) ?: return
            api.playing("Stopped", PlaybackReport(item.id, source, ticks, playSessionId = s))
            return
        }
        val known = sessions[item.id]
        val s = known ?: UUID.randomUUID().toString().replace("-", "").also { sessions[item.id] = it }
        api.playing(if (known == null) "" else "Progress",
            PlaybackReport(item.id, source, ticks, isPaused = state == PlayState.Paused, playSessionId = s))
    }

    companion object {
        private fun types(library: Library) = if (library.type == LibraryType.Shows) "Series" else "Movie"

        /** (SortBy, SortOrder) for /Items; shows sort "added" by their newest episode. */
        fun sortKey(s: SortBy, isShow: Boolean): Pair<String, String> = when (s) {
            SortBy.Title -> "SortName" to "Ascending"
            SortBy.Added -> "DateCreated,SortName" to "Descending"
            SortBy.EpisodeAdded -> (if (isShow) "DateLastContentAdded,SortName" else "DateCreated,SortName") to "Descending"
            SortBy.Released -> "PremiereDate,SortName" to "Descending"
            SortBy.Year -> "ProductionYear,SortName" to "Descending"
            SortBy.Rating -> "CommunityRating,SortName" to "Descending"
            SortBy.LastViewed -> "DatePlayed,SortName" to "Descending"
            SortBy.Duration -> "Runtime,SortName" to "Descending"
        }

        fun filterQuery(f: Filter): Map<String, String> = when (f) {
            Filter.All -> emptyMap()
            Filter.Unwatched -> mapOf("Filters" to "IsUnplayed")
            Filter.InProgress -> mapOf("Filters" to "IsResumable")
            is Filter.Genre -> mapOf("GenreIds" to f.id)
            is Filter.Person -> mapOf("PersonIds" to f.id)
        }

        /** First letters in title order with counts; anything but a letter goes under "#", as on Plex. */
        fun firstLetters(sortNames: List<String>): List<Pair<String, Int>> {
            val out = linkedMapOf<String, Int>()
            for (n in sortNames) {
                val c = n.trimStart().firstOrNull() ?: continue
                val k = if (c.isLetter()) c.uppercaseChar().toString() else "#"
                out[k] = (out[k] ?: 0) + 1
            }
            return out.toList()
        }

        /** Extension of the file on the server ("mkv", "ts"), from its path. */
        fun extension(path: String?): String? = path?.substringAfterLast('/')?.substringAfterLast('\\')
            ?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.isNotEmpty() && it.length <= 5 && it.all(Char::isLetterOrDigit) }

        /** What the server should send an external subtitle as: text stays text, so the player can style it. */
        fun subtitleFormat(codec: String?): String = when (codec?.lowercase()) {
            "ass", "ssa" -> "ass"
            "vtt", "webvtt" -> "vtt"
            else -> "srt"
        }

        // Image refs: "itemId:Type:index:tag" (index may be empty); only this file reads them
        internal fun ref(itemId: String?, type: String, index: Int?, tag: String?): String? =
            if (itemId.isNullOrEmpty() || tag.isNullOrEmpty()) null else "$itemId:$type:${index ?: ""}:$tag"

        internal data class Ref(val itemId: String, val type: String, val index: Int?, val tag: String)

        /** A file beside the video is "x:<item>:<media source>:<stream index>", so it can be fetched alone. */
        internal fun externalSub(id: String): Triple<String, String, Int>? {
            val p = id.split(':')
            if (p.size != 4 || p[0] != "x") return null
            return Triple(p[1], p[2], p[3].toIntOrNull() ?: return null)
        }

        internal fun parseRef(ref: String?): Ref? {
            val p = ref?.split(':') ?: return null
            if (p.size != 4 || p[0].isEmpty()) return null
            return Ref(p[0], p[1], p[2].toIntOrNull(), p[3])
        }
    }
}

/** Jellyfin favorites as the personal list: every entry is a local item, keyed by its id. */
private class Favorites(private val api: JellyfinApi) : PersonalList {
    override val kind = ListKind.Favorites
    override suspend fun entries() = api.favorites().map { it.toItem() }
    override suspend fun localFor(entry: Item) = entry
    override fun keyOf(item: Item) = item.id.takeIf { item.type == ItemType.Movie || item.type == ItemType.Show }
    override suspend fun add(key: String) = api.setFavorite(key, true)
    override suspend fun remove(key: String) = api.setFavorite(key, false)
}

private fun MediaSegment.toMarker(): Marker? {
    val t = when (type) { "Intro" -> MarkerType.Intro; "Outro" -> MarkerType.Credits; else -> return null }
    return Marker(t, startTicks / TICKS_PER_MS, endTicks / TICKS_PER_MS)
}

internal fun BaseItem.toItem(full: Boolean = false): Item {
    val kind = when (type) {
        "Movie" -> ItemType.Movie; "Series" -> ItemType.Show
        "Season" -> ItemType.Season; "Episode" -> ItemType.Episode
        else -> ItemType.Other
    }
    val duration = runTimeTicks?.let { it / TICKS_PER_MS }
    val ud = userData
    // Seasons and shows: episodes below, and how many are watched
    val leaves = if (kind == ItemType.Show || kind == ItemType.Season) recursiveItemCount else null
    val viewed = if (leaves != null) ud?.unplayedItemCount?.let { (leaves - it).coerceAtLeast(0) } ?: (if (ud?.played == true) leaves else null) else null
    val primary = JellyfinMediaServer.ref(id, "Primary", null, imageTags["Primary"])
    val backdrop = JellyfinMediaServer.ref(id, "Backdrop", 0, backdropImageTags.firstOrNull())
        ?: JellyfinMediaServer.ref(parentBackdropItemId, "Backdrop", 0, parentBackdropImageTags.firstOrNull())
    val seriesPoster = JellyfinMediaServer.ref(seriesId, "Primary", null, seriesPrimaryImageTag)
    val seasonPoster = if (kind == ItemType.Episode) JellyfinMediaServer.ref(parentPrimaryImageItemId, "Primary", null, parentPrimaryImageTag)
        .takeIf { parentPrimaryImageItemId == seasonId } else null
    return Item(
        id = id, type = kind, title = name,
        externalId = providerIds["Imdb"] ?: providerIds["Tmdb"]?.let { "tmdb:$it" },
        originalTitle = originalTitle?.takeIf { it != name },
        imdbId = providerIds["Imdb"],
        summary = overview, tagline = taglines.firstOrNull(), year = productionYear,
        thumb = primary,
        art = if (kind == ItemType.Episode || kind == ItemType.Season) JellyfinMediaServer.ref(id, "Backdrop", 0, backdropImageTags.firstOrNull()) else backdrop,
        parentId = when (kind) { ItemType.Episode -> seasonId ?: parentId; ItemType.Season -> seriesId ?: parentId; else -> null },
        parentTitle = when (kind) { ItemType.Episode -> seasonName; ItemType.Season -> seriesName; else -> null },
        parentThumb = if (kind == ItemType.Season) seriesPoster else seasonPoster,
        parentIndex = if (kind == ItemType.Episode) parentIndexNumber else null,
        showId = if (kind == ItemType.Episode || kind == ItemType.Season) seriesId else null,
        showTitle = if (kind == ItemType.Episode || kind == ItemType.Season) seriesName else null,
        showThumb = if (kind == ItemType.Episode || kind == ItemType.Season) seriesPoster else null,
        showArt = if (kind == ItemType.Episode || kind == ItemType.Season)
            JellyfinMediaServer.ref(parentBackdropItemId, "Backdrop", 0, parentBackdropImageTags.firstOrNull()) else null,
        index = indexNumber,
        durationMs = duration,
        resumeMs = ud?.playbackPositionTicks?.takeIf { it > 0 }?.let { it / TICKS_PER_MS },
        playCount = ud?.let { if (it.played) it.playCount.coerceAtLeast(1) else 0 },
        leafCount = leaves, viewedLeafCount = viewed, childCount = childCount,
        releaseDate = premiereDate?.take(10),
        contentRating = officialRating,
        audienceRating = communityRating, rating = criticRating?.let { it / 10.0 },
        studio = studios.firstOrNull()?.name,
        addedAt = dateCreated?.let { runCatching { Instant.parse(it).epochSecond }.getOrNull() },
        chapters = if (full) chapters(duration) else emptyList(),
        versions = if (full || mediaSources.isNotEmpty()) mediaSources.map { it.toVersion(id, duration) } else emptyList(),
        genres = genreItems.map { Tag(it.id, it.name) },
        directors = people.filter { it.type == "Director" }.map { it.toTag(withRole = false) },
        writers = people.filter { it.type == "Writer" }.map { it.toTag(withRole = false) },
        cast = people.filter { it.type == "Actor" || it.type == "GuestStar" }.map { it.toTag(withRole = true) },
    )
}

private fun Person.toTag(withRole: Boolean) =
    Tag(id, name, role?.takeIf { withRole && it.isNotBlank() }, JellyfinMediaServer.ref(id, "Primary", null, primaryImageTag))

private fun BaseItem.chapters(durationMs: Long?): List<Chapter> = chapters.mapIndexed { i, c ->
    val start = c.startPositionTicks / TICKS_PER_MS
    val end = chapters.getOrNull(i + 1)?.let { it.startPositionTicks / TICKS_PER_MS } ?: durationMs ?: start
    Chapter(i, c.name?.takeIf { it.isNotBlank() }, start, end, JellyfinMediaServer.ref(id, "Chapter", i, c.imageTag))
}

private fun MediaSource.toVersion(itemId: String, itemDuration: Long?): MediaVersion {
    val video = mediaStreams.firstOrNull { it.type == "Video" }
    val audio = mediaStreams.firstOrNull { it.type == "Audio" && it.isDefault } ?: mediaStreams.firstOrNull { it.type == "Audio" }
    return MediaVersion(
        id = id, ref = itemId,
        durationMs = runTimeTicks?.let { it / TICKS_PER_MS } ?: itemDuration,
        bitrate = bitrate?.let { (it / 1000).toInt() },
        width = video?.width, height = video?.height,
        container = container, videoCodec = video?.codec, videoResolution = resolution(video?.width, video?.height),
        audioCodec = audio?.codec, audioChannels = audio?.channels,
        file = path, sizeBytes = size,
        tracks = mediaStreams.mapNotNull { it.toTrack(itemId, id) },
    )
}

/** Plex's names for a picture size: "4k", "1080", "720", "sd". */
internal fun resolution(width: Int?, height: Int?): String? {
    val w = width ?: return null
    val h = height ?: 0
    return when {
        w >= 3200 || h >= 1800 -> "4k"
        w >= 1700 || h >= 1000 -> "1080"
        w >= 1200 || h >= 700 -> "720"
        else -> "sd"
    }
}

private fun MediaStream.toTrack(itemId: String, sourceId: String): Track? {
    val kind = when (type) {
        "Video" -> TrackType.Video
        "Audio" -> TrackType.Audio
        "Subtitle" -> TrackType.Subtitle
        else -> return null
    }
    val range = videoRangeType.orEmpty()
    val dv = range.startsWith("DOVI") || dvProfile != null
    return Track(
        // Jellyfin's stream index; a file beside the video also carries where it lives ([externalSub])
        id = if (isExternal) "x:$itemId:$sourceId:$index" else index.toString(), type = kind,
        codec = codec, language = languageName(language), languageCode = language?.takeIf { it != "und" },
        title = title, label = displayTitle, channels = channels, profile = profile,
        // Jellyfin remembers no choice per item: the file's default stands in for it
        selected = isDefault, default = isDefault, forced = isForced, external = isExternal,
        streamIndex = if (isExternal) null else index,
        dolbyVision = kind == TrackType.Video && dv, dolbyVisionProfile = dvProfile,
        dolbyVisionCompat = dvBlSignalCompatibilityId,
        colorTransfer = colorTransfer ?: if (range.contains("HDR10") || range == "DOVIWithHDR10") "smpte2084" else null,
        bitDepth = bitDepth, frameRate = realFrameRate,
    )
}

private val iso3Names: Map<String, String> by lazy {
    Locale.getISOLanguages().mapNotNull { c ->
        val l = Locale.forLanguageTag(c)
        runCatching { l.isO3Language to l.getDisplayLanguage(Locale.ENGLISH) }.getOrNull()
    }.toMap() + mapOf("fre" to "French", "ger" to "German", "chi" to "Chinese", "dut" to "Dutch", "gre" to "Greek",
        "per" to "Persian", "rum" to "Romanian", "slo" to "Slovak", "cze" to "Czech", "alb" to "Albanian", "arm" to "Armenian",
        "baq" to "Basque", "bur" to "Burmese", "geo" to "Georgian", "ice" to "Icelandic", "mac" to "Macedonian",
        "mao" to "Maori", "may" to "Malay", "tib" to "Tibetan", "wel" to "Welsh")
}

/** "eng" -> "English", as Plex names languages. */
internal fun languageName(code: String?): String? {
    val c = code?.lowercase()?.takeIf { it.isNotEmpty() && it != "und" } ?: return null
    return iso3Names[c] ?: Locale.forLanguageTag(c).getDisplayLanguage(Locale.ENGLISH).takeIf { it.isNotEmpty() && it != c } ?: code
}
