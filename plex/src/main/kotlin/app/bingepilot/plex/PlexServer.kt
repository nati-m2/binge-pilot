package app.bingepilot.plex

import app.bingepilot.core.MkvCues
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** One media server reached over a local connection. */
class PlexServer(
    private val http: OkHttpClient,
    private val info: ClientInfo,
    val baseUrl: String,
    val token: String,
) {
    private val base = baseUrl.trimEnd('/').toHttpUrl()

    fun url(path: String, vararg query: Pair<String, Any?>): HttpUrl {
        val b = base.newBuilder()
        val q = path.indexOf('?')
        b.encodedPath(if (q >= 0) path.substring(0, q) else path)
        if (q >= 0) b.encodedQuery(path.substring(q + 1))
        query.forEach { (k, v) -> if (v != null) b.addQueryParameter(k, v.toString()) }
        return b.build()
    }

    private suspend fun get(url: HttpUrl, start: Int? = null, size: Int? = null): MediaContainer {
        val b = info.apply(Request.Builder(), token).url(url).get()
        if (start != null) b.header("X-Plex-Container-Start", start.toString())
        if (size != null) b.header("X-Plex-Container-Size", size.toString())
        return PlexJson.decodeFromString(ContainerResponse.serializer(), http.fetch(b.build())).container
    }

    private suspend fun send(method: String, url: HttpUrl, body: ByteArray = ByteArray(0)) {
        val b = info.apply(Request.Builder(), token).url(url).method(method, if (method == "GET" || method == "DELETE") null else body.toRequestBody())
        // A header wins over the URL: a conversion must carry the URL's profile (see transcode())
        url.queryParameter("X-Plex-Platform")?.let { b.header("X-Plex-Platform", it) }
        http.fetch(b.build())
    }

    // Browsing

    suspend fun identity() = get(url("/identity"))

    /** Server root: friendlyName and machineIdentifier (needs a token). */
    suspend fun root() = get(url("/"))

    /** Movie and show libraries only; music/photos are out of scope for v1. */
    suspend fun sections(): List<Directory> =
        get(url("/library/sections")).directories.filter { it.type == "movie" || it.type == "show" }

    /** [filters] are Plex query filters such as unwatched=1 or genre=<id>. */
    suspend fun sectionItems(sectionId: String, start: Int, size: Int = 50, sort: String = "titleSort",
                             filters: Map<String, String> = emptyMap()): MediaContainer =
        get(url("/library/sections/$sectionId/all", "sort" to sort, "includeCollections" to 0,
            *filters.map { it.key to it.value }.toTypedArray()), start, size)

    /** First letters of titles in title order, with counts. */
    suspend fun firstCharacters(sectionId: String, filters: Map<String, String>): List<Directory> =
        get(url("/library/sections/$sectionId/firstCharacter", *filters.map { it.key to it.value }.toTypedArray())).directories

    /** Genres used in a library (key = filter id). */
    suspend fun genres(sectionId: String): List<Directory> =
        get(url("/library/sections/$sectionId/genre")).directories

    suspend fun recentlyAdded(sectionId: String, size: Int = 20): List<Metadata> =
        get(url("/library/sections/$sectionId/recentlyAdded"), 0, size).metadata

    /** Continue watching + next episodes, server-side merged. */
    suspend fun onDeck(size: Int = 20): List<Metadata> =
        get(url("/library/onDeck"), 0, size).metadata

    suspend fun metadata(ratingKey: String, markers: Boolean = false): Metadata? =
        get(url("/library/metadata/$ratingKey", "includeExtras" to 0,
            "includeMarkers" to (if (markers) 1 else null), "includeChapters" to (if (markers) 1 else null))).metadata.firstOrNull()

    /** Local item with this agent guid (new Plex agents only), or null. */
    suspend fun byGuid(guid: String): Metadata? =
        get(url("/library/all", "guid" to guid), 0, 1).metadata.firstOrNull()

    /** Library titles like this one (Plex's "More like this"). */
    suspend fun search(query: String, limit: Int): List<Hub> =
        get(url("/hubs/search", "query" to query, "limit" to limit, "includeCollections" to 0)).hubs

    suspend fun similar(ratingKey: String, count: Int): List<Metadata> =
        get(url("/library/metadata/$ratingKey/similar", "count" to count)).metadata

    suspend fun children(ratingKey: String): List<Metadata> =
        get(url("/library/metadata/$ratingKey/children")).metadata

    suspend fun allLeaves(ratingKey: String): List<Metadata> =
        get(url("/library/metadata/$ratingKey/allLeaves")).metadata

    // Actions

    suspend fun markWatched(ratingKey: String) =
        send("GET", url("/:/scrobble", "key" to ratingKey, "identifier" to "com.plexapp.plugins.library"))

    suspend fun markUnwatched(ratingKey: String) =
        send("GET", url("/:/unscrobble", "key" to ratingKey, "identifier" to "com.plexapp.plugins.library"))

    suspend fun refresh(ratingKey: String) = send("PUT", url("/library/metadata/$ratingKey/refresh"))

    suspend fun delete(ratingKey: String) = send("DELETE", url("/library/metadata/$ratingKey"))

    /** Persist track choice on the server; 0 turns subtitles off. */
    suspend fun selectStreams(partId: Long, audioStreamId: Long? = null, subtitleStreamId: Long? = null) =
        send("PUT", url("/library/parts/$partId", "audioStreamID" to audioStreamId,
            "subtitleStreamID" to subtitleStreamId, "allParts" to 1))

    /** Online subtitle search (OpenSubtitles through the server); [language] is ISO 639-1. */
    suspend fun searchSubtitles(ratingKey: String, language: String): List<Stream> =
        get(url("/library/metadata/$ratingKey/subtitles", "language" to language,
            "hearingImpaired" to 0, "forced" to 0)).streams

    /** Saves a search result next to the file; the server selects it. */
    suspend fun downloadSubtitle(ratingKey: String, key: String) =
        send("PUT", url("/library/metadata/$ratingKey/subtitles", "key" to key))

    /** Adds a subtitle of our own to an item; the server selects it. The [title] is a file name: with no ".srt" the server fails (500). */
    suspend fun uploadSubtitle(ratingKey: String, title: String, language: String, srt: String) =
        send("POST", url("/library/metadata/$ratingKey/subtitles", "title" to "$title.srt", "format" to "srt", "language" to language), srt.toByteArray())

    /** Deletes a downloaded or uploaded subtitle. */
    suspend fun deleteStream(streamId: String) = send("DELETE", url("/library/streams/$streamId"))

    /** True when a stream's file can be fetched (a just-downloaded subtitle may still be replaced). */
    suspend fun streamExists(streamId: String): Boolean = runCatching {
        http.fetch(info.apply(Request.Builder(), token).url(url("/library/streams/$streamId")).head().build())
    }.isSuccess

    /** Ends a transcode; the server refuses a new one from this device while an old one runs. */
    suspend fun stopTranscode(session: String) =
        send("GET", url("/video/:/transcode/universal/stop", "session" to session))

    suspend fun timeline(ratingKey: String, state: String, timeMs: Long, durationMs: Long) =
        send("GET", url("/:/timeline",
            "ratingKey" to ratingKey, "key" to "/library/metadata/$ratingKey", "state" to state,
            "time" to timeMs, "duration" to durationMs, "hasMDE" to 1))

    // URLs

    /** Server-resized image; keeps bitmaps small on a 2GB device. */
    fun imageUrl(path: String?, width: Int, height: Int, blur: Int = 0): String? {
        if (path.isNullOrEmpty()) return null
        return url("/photo/:/transcode",
            "url" to path, "width" to width, "height" to height,
            "minSize" to 1, "upscale" to 1, "blur" to blur.takeIf { it > 0 },
            "format" to "jpeg", "quality" to 80,
            "X-Plex-Token" to token).toString()
    }

    /** Original file, direct play. */
    /** Preview thumbnails (BIF) of a part; only when its `indexes` is "sd". */
    suspend fun previewIndex(partId: String): ByteArray =
        http.fetchBytes(info.apply(Request.Builder(), token).url(url("/library/parts/$partId/indexes/sd")).get().build())

    fun directPlayUrl(partKey: String): String = url(partKey, "X-Plex-Token" to token).toString()

    /** Subtitle line times of Matroska track [trackNumber] from the file's index, by Range requests. */
    suspend fun fileTimes(partKey: String, trackNumber: Int): List<LongRange>? = withContext(Dispatchers.IO) {
        runCatching { MkvCues.subtitleTimes(rangeReader(partKey), trackNumber) }.getOrNull()
    }

    /** A text subtitle inside the file, read line by line where the index points ([MkvCues.subtitleText]). */
    suspend fun fileText(partKey: String, trackNumber: Int): String? = withContext(Dispatchers.IO) {
        val job = coroutineContext
        runCatching { MkvCues.text(rangeReader(partKey), { openFrom(partKey, it) }, trackNumber, { job.isActive }) }.getOrNull()
    }

    /** The file's bytes from [offset] to its end; null: too much to read ([MkvCues.MAX_SCAN]). */
    private fun openFrom(partKey: String, offset: Long): java.io.InputStream? {
        val req = info.apply(Request.Builder(), token).url(url(partKey)).header("Range", "bytes=$offset-").build()
        val r = http.newCall(req).execute()
        val body = r.body
        if (r.code != 206 || body == null || body.contentLength() !in 0..MkvCues.MAX_SCAN) { r.close(); return null }
        return body.byteStream()
    }

    private fun rangeReader(partKey: String): (Long, Int) -> ByteArray {
        val file = url(partKey)
        return { offset, length ->
            val req = info.apply(Request.Builder(), token).url(file).header("Range", "bytes=$offset-${offset + length - 1}").build()
            http.newCall(req).execute().use { r ->
                // 200 would be the whole file (Range ignored): never read that
                if (r.code != 206) throw PlexException(r.code, "HTTP ${r.code} for a range")
                r.body?.bytes() ?: ByteArray(0)
            }
        }
    }

    /** Streams through the server (theme songs). */
    fun mediaUrl(path: String): String = url(path, "X-Plex-Token" to token).toString()

    fun subtitleUrl(stream: Stream): String? = stream.key?.let { url(it, "X-Plex-Token" to token).toString() }

    /**
     * Server stream over HLS. copyVideo=false converts the video to H.264/HEVC
     * (e.g. 4K AV1 the device can't decode); copyAudio=false makes AC3 5.1.
     */
    fun transcodeUrl(ratingKey: String, session: String, offsetMs: Long = 0,
                     copyVideo: Boolean = true, copyAudio: Boolean = false): String =
        transcode("start.m3u8", ratingKey, session, offsetMs, copyVideo, copyAudio).toString()

    /**
     * Asks the server to plan the session first, as Plex's own apps do. Without it start.m3u8
     * answers HTTP 400 most of the time; with it, every start worked.
     */
    suspend fun transcodeDecision(ratingKey: String, session: String, offsetMs: Long = 0,
                                  copyVideo: Boolean = true, copyAudio: Boolean = false) =
        // Not parsed: the planned Part has no "key", which our model requires
        send("GET", transcode("decision", ratingKey, session, offsetMs, copyVideo, copyAudio))

    private fun transcode(endpoint: String, ratingKey: String, session: String, offsetMs: Long,
                          copyVideo: Boolean, copyAudio: Boolean): HttpUrl {
        val audio = if (copyAudio) "ac3,eac3" else "ac3"
        // Adds AC3 to the server's own HLS target. A new target (add-transcode-target) was ignored:
        // the server sent AAC stereo. HEVC copy could not be enabled at all.
        val profile = "add-transcode-target-audio-codec(type=videoProfile&context=streaming&protocol=hls&audioCodec=$audio)" +
            "+add-limitation(scope=videoAudioCodec&scopeName=ac3&type=upperBound&name=audio.channels&value=6)"
        return url("/video/:/transcode/universal/$endpoint",
            "path" to "/library/metadata/$ratingKey",
            "mediaIndex" to 0, "partIndex" to 0,
            "protocol" to "hls", "fastSeek" to 1, "copyts" to 1,
            "offset" to offsetMs / 1000,
            "directPlay" to 0, "directStream" to (if (copyVideo) 1 else 0), "directStreamAudio" to (if (copyAudio) 1 else 0),
            "videoQuality" to 100, "maxVideoBitrate" to (if (copyVideo) 200000 else 40000), "videoResolution" to (if (copyVideo) null else "3840x2160"),
            "location" to "lan", "session" to session,
            // The player draws subtitles itself. The server's Android profile burns the selected subtitle into the
            // video whatever we ask (twice on screen, and H.264 re-encoded instead of copied); the tvOS
            // profile honours "none" and keeps AC3 5.1. Only these conversion requests use it.
            "subtitles" to "none",
            "X-Plex-Session-Identifier" to session,
            "X-Plex-Client-Identifier" to info.clientId,
            "X-Plex-Product" to info.product,
            "X-Plex-Platform" to CONVERT_PLATFORM,
            "X-Plex-Client-Profile-Extra" to profile,
            "X-Plex-Token" to token)
    }

    private companion object {
        /** Client profile for server conversions: see transcode(). */
        const val CONVERT_PLATFORM = "tvOS"
    }
}
