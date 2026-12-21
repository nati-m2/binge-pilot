package app.bingepilot.jellyfin

import app.bingepilot.core.MkvCues
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private val JSON_TYPE = "application/json".toMediaType()

/** Calls that need no sign-in: server info, Quick Connect and password sign-in. */
class JellyfinAuth(
    private val http: OkHttpClient,
    private val client: JellyfinClient,
    baseUrl: String,
) {
    private val base = baseUrl.trimEnd('/').toHttpUrl()

    private fun url(path: String, vararg q: Pair<String, Any?>): HttpUrl = base.newBuilder().encodedPath(path).apply {
        q.forEach { (k, v) -> if (v != null) addQueryParameter(k, v.toString()) }
    }.build()

    private fun req(url: HttpUrl) = client.apply(Request.Builder(), null).url(url)

    /** Answers without sign-in; also tells a Jellyfin server from anything else at the address. */
    suspend fun publicInfo(): PublicInfo =
        JfJson.decodeFromString(PublicInfo.serializer(), http.fetch(req(url("/System/Info/Public")).get().build()))

    suspend fun quickConnectEnabled(): Boolean = runCatching {
        http.fetch(req(url("/QuickConnect/Enabled")).get().build()).trim() == "true"
    }.getOrDefault(false)

    /** A code the user approves in another Jellyfin client (Settings › Quick Connect). */
    suspend fun quickConnectStart(): QuickConnect =
        JfJson.decodeFromString(QuickConnect.serializer(), http.fetch(req(url("/QuickConnect/Initiate")).post(ByteArray(0).toRequestBody()).build()))

    suspend fun quickConnectState(secret: String): QuickConnect =
        JfJson.decodeFromString(QuickConnect.serializer(), http.fetch(req(url("/QuickConnect/Connect", "secret" to secret)).get().build()))

    /** Once [quickConnectState] says authenticated: the user's token. */
    suspend fun quickConnectFinish(secret: String): AuthResult = post("/Users/AuthenticateWithQuickConnect",
        JfJson.encodeToString(SecretBody.serializer(), SecretBody(secret)))

    /** Wrong name or password: [JellyfinException] with code 401. */
    suspend fun signIn(username: String, password: String): AuthResult = post("/Users/AuthenticateByName",
        JfJson.encodeToString(PasswordLogin.serializer(), PasswordLogin(username, password)))

    /** Users shown on the sign-in screen (may be none: the admin can hide them). */
    suspend fun publicUsers(): List<User> = runCatching {
        JfJson.decodeFromString(ListSerializer(User.serializer()), http.fetch(req(url("/Users/Public")).get().build()))
    }.getOrDefault(emptyList())

    private suspend fun post(path: String, body: String): AuthResult =
        JfJson.decodeFromString(AuthResult.serializer(), http.fetch(req(url(path)).post(body.toRequestBody(JSON_TYPE)).build()))
}

/**
 * One Jellyfin server as one signed-in user. Uses the 10.9+ endpoints (`/Items?userId=`, `/UserViews`...).
 * The token goes in the Authorization header; URLs handed to players also carry it as a query parameter.
 */
class JellyfinApi(
    private val http: OkHttpClient,
    private val client: JellyfinClient,
    baseUrl: String,
    val token: String,
    val userId: String,
) {
    val baseUrl = baseUrl.trimEnd('/')
    private val base = this.baseUrl.toHttpUrl()

    fun url(path: String, vararg query: Pair<String, Any?>): HttpUrl = base.newBuilder().encodedPath(path).apply {
        query.forEach { (k, v) -> if (v != null) addQueryParameter(k, v.toString()) }
    }.build()

    /** A URL that works without our headers (players, theme music, range readers). */
    fun authedUrl(path: String, vararg query: Pair<String, Any?>): HttpUrl =
        // ApiKey is the current name; api_key is what servers before 10.9 read
        url(path, *query, "ApiKey" to token, "api_key" to token)

    /** The Authorization header value with the token, for players that send headers. */
    fun authorizationHeader() = client.authorization(token)

    private suspend fun <T> get(s: KSerializer<T>, url: HttpUrl): T =
        JfJson.decodeFromString(s, http.fetch(client.apply(Request.Builder(), token).url(url).get().build()))

    private suspend fun items(url: HttpUrl) = get(ItemsResult.serializer(), url)

    private suspend fun send(method: String, url: HttpUrl, json: String? = null) {
        val body = json?.toRequestBody(JSON_TYPE) ?: if (method == "DELETE") null else ByteArray(0).toRequestBody()
        http.fetch(client.apply(Request.Builder(), token).url(url).method(method, body).build())
    }

    // Browsing

    suspend fun me(): User = get(User.serializer(), url("/Users/Me"))

    suspend fun views(): List<BaseItem> = items(url("/UserViews", "userId" to userId)).items

    suspend fun libraryItems(parentId: String, types: String, start: Int, size: Int, sortBy: String, order: String,
                             filters: Map<String, String>): ItemsPage {
        val r = items(url("/Items", "userId" to userId, "ParentId" to parentId, "IncludeItemTypes" to types,
            "Recursive" to true, "StartIndex" to start, "Limit" to size, "SortBy" to sortBy, "SortOrder" to order,
            "Fields" to LIST_FIELDS, "EnableTotalRecordCount" to true, "ImageTypeLimit" to 1,
            *filters.map { it.key to it.value }.toTypedArray()))
        return ItemsPage(r.items, r.totalRecordCount ?: (start + r.items.size))
    }

    /** Sort names only (images and user data off), for the letter jump. */
    suspend fun sortNames(parentId: String, types: String, filters: Map<String, String>): List<BaseItem> =
        items(url("/Items", "userId" to userId, "ParentId" to parentId, "IncludeItemTypes" to types, "Recursive" to true,
            "SortBy" to "SortName", "SortOrder" to "Ascending", "Fields" to "SortName", "EnableImages" to false,
            "EnableUserData" to false, *filters.map { it.key to it.value }.toTypedArray())).items

    suspend fun genres(parentId: String): List<BaseItem> =
        items(url("/Genres", "userId" to userId, "ParentId" to parentId, "SortBy" to "SortName", "EnableImages" to false)).items

    suspend fun resume(limit: Int): List<BaseItem> =
        items(url("/UserItems/Resume", "userId" to userId, "Limit" to limit, "MediaTypes" to "Video",
            "Fields" to LIST_FIELDS, "ImageTypeLimit" to 1)).items

    suspend fun nextUp(limit: Int): List<BaseItem> =
        items(url("/Shows/NextUp", "userId" to userId, "Limit" to limit, "Fields" to LIST_FIELDS,
            "ImageTypeLimit" to 1, "EnableResumable" to false)).items

    suspend fun latest(parentId: String, limit: Int): List<BaseItem> =
        get(ListSerializer(BaseItem.serializer()), url("/Items/Latest", "userId" to userId, "ParentId" to parentId,
            "Limit" to limit, "Fields" to LIST_FIELDS, "ImageTypeLimit" to 1))

    /** Null when the item is gone (404). */
    suspend fun item(id: String): BaseItem? = try {
        get(BaseItem.serializer(), url("/Items/$id", "userId" to userId, "Fields" to FULL_FIELDS))
    } catch (e: JellyfinException) { if (e.code == 404 || e.code == 400) null else throw e }

    /** Seasons of a series, episodes of a season (any folder's children). */
    suspend fun children(parentId: String): List<BaseItem> =
        items(url("/Items", "userId" to userId, "ParentId" to parentId, "Fields" to LIST_FIELDS,
            "SortBy" to "ParentIndexNumber,IndexNumber,SortName", "SortOrder" to "Ascending", "ImageTypeLimit" to 1)).items

    suspend fun episodes(seriesId: String): List<BaseItem> =
        items(url("/Shows/$seriesId/Episodes", "userId" to userId, "Fields" to LIST_FIELDS, "ImageTypeLimit" to 1)).items

    suspend fun search(query: String, types: String, limit: Int): List<BaseItem> =
        items(url("/Items", "userId" to userId, "searchTerm" to query, "IncludeItemTypes" to types, "Recursive" to true,
            "Limit" to limit, "Fields" to LIST_FIELDS, "ImageTypeLimit" to 1)).items

    suspend fun persons(query: String, limit: Int): List<BaseItem> =
        items(url("/Persons", "userId" to userId, "searchTerm" to query, "Limit" to limit)).items

    suspend fun similar(id: String, limit: Int): List<BaseItem> =
        items(url("/Items/$id/Similar", "userId" to userId, "Limit" to limit, "Fields" to LIST_FIELDS)).items

    suspend fun favorites(): List<BaseItem> =
        items(url("/Items", "userId" to userId, "Filters" to "IsFavorite", "IncludeItemTypes" to "Movie,Series",
            "Recursive" to true, "SortBy" to "SortName", "Fields" to LIST_FIELDS, "ImageTypeLimit" to 1)).items

    suspend fun themeSongs(id: String): List<BaseItem> =
        items(url("/Items/$id/ThemeSongs", "userId" to userId, "InheritFromParent" to true)).items

    /** Intro and credits times (10.10+, filled by a plugin such as Intro Skipper); empty when none. */
    suspend fun segments(id: String): List<MediaSegment> = runCatching {
        get(SegmentsResult.serializer(), url("/MediaSegments/$id")).items
    }.getOrDefault(emptyList())

    // Actions

    suspend fun setPlayed(id: String, played: Boolean) =
        send(if (played) "POST" else "DELETE", url("/UserPlayedItems/$id", "userId" to userId))

    suspend fun setFavorite(id: String, favorite: Boolean) =
        send(if (favorite) "POST" else "DELETE", url("/UserFavoriteItems/$id", "userId" to userId))

    suspend fun refresh(id: String) = send("POST", url("/Items/$id/Refresh",
        "MetadataRefreshMode" to "FullRefresh", "ImageRefreshMode" to "Default", "ReplaceAllMetadata" to false))

    suspend fun delete(id: String) = send("DELETE", url("/Items/$id"))

    /** [event]: "" (started), "Progress" or "Stopped". */
    internal suspend fun playing(event: String, report: PlaybackReport) =
        send("POST", url("/Sessions/Playing" + if (event.isEmpty()) "" else "/$event"),
            JfJson.encodeToString(PlaybackReport.serializer(), report))

    // URLs

    /** [type] is Primary, Backdrop, Thumb...; [index] for backdrops and chapters. */
    fun imageUrl(itemId: String, type: String, index: Int?, tag: String?, width: Int, height: Int, blur: Int): String =
        url("/Items/$itemId/Images/$type" + (index?.let { "/$it" } ?: ""),
            "fillWidth" to width, "fillHeight" to height, "quality" to 80, "tag" to tag,
            "blur" to blur.takeIf { it > 0 }).toString()

    /** The file itself; the extension lets the player tell a .ts rip from the URL (see TsContinuity). */
    fun fileUrl(itemId: String, mediaSourceId: String, ext: String?): String =
        authedUrl("/Videos/$itemId/stream" + (ext?.let { ".$it" } ?: ""),
            "static" to true, "mediaSourceId" to mediaSourceId).toString()

    fun subtitleUrl(itemId: String, mediaSourceId: String, index: Int, format: String): String =
        authedUrl("/Videos/$itemId/$mediaSourceId/Subtitles/$index/0/Stream.$format").toString()

    // Subtitles through a server plugin (OpenSubtitles): Jellyfin itself has no subtitle service

    /** Names of the subtitle providers (plugins) installed on the server; readable by every user. */
    suspend fun subtitleProviders(): List<String> =
        get(LibraryOptionsInfo.serializer(), url("/Libraries/AvailableOptions", "libraryContentType" to "tvshows"))
            .subtitleFetchers.mapNotNull { it.name }

    /** [language]: ISO 639-2 ("eng"). Needs subtitle management (HTTP 403 without it). */
    suspend fun remoteSubtitles(itemId: String, language: String): List<RemoteSubtitle> =
        get(ListSerializer(RemoteSubtitle.serializer()), url("/Items/$itemId/RemoteSearch/Subtitles/$language"))

    /** The server downloads it and saves it beside the video, as a new external stream. */
    suspend fun downloadRemoteSubtitle(itemId: String, subtitleId: String) =
        send("POST", url("/Items/$itemId/RemoteSearch/Subtitles/$subtitleId"))

    suspend fun deleteSubtitle(itemId: String, index: Int) = send("DELETE", url("/Videos/$itemId/Subtitles/$index"))

    fun audioUrl(itemId: String): String = authedUrl("/Audio/$itemId/stream", "static" to true).toString()

    /** Subtitle line times of Matroska track [trackNumber], by Range requests on the file. */
    suspend fun fileTimes(fileUrl: String, trackNumber: Int): List<LongRange>? = withContext(Dispatchers.IO) {
        runCatching { MkvCues.subtitleTimes(rangeReader(fileUrl), trackNumber) }.getOrNull()
    }

    suspend fun fileText(fileUrl: String, trackNumber: Int): String? = withContext(Dispatchers.IO) {
        val job = coroutineContext
        runCatching {
            val read = rangeReader(fileUrl)
            MkvCues.subtitleText(read, trackNumber) ?: MkvCues.scanText(read, { openFrom(fileUrl, it) }, trackNumber) { job.isActive }
        }.getOrNull()
    }

    /** The file's bytes from [offset] to its end; null: too much to read ([MkvCues.MAX_SCAN]). */
    private fun openFrom(fileUrl: String, offset: Long): java.io.InputStream? {
        val req = client.apply(Request.Builder(), token).url(fileUrl).header("Range", "bytes=$offset-").build()
        val r = http.newCall(req).execute()
        val body = r.body
        if (r.code != 206 || body == null || body.contentLength() !in 0..MkvCues.MAX_SCAN) { r.close(); return null }
        return body.byteStream()
    }

    private fun rangeReader(fileUrl: String): (Long, Int) -> ByteArray = { offset, length ->
        val req = client.apply(Request.Builder(), token).url(fileUrl).header("Range", "bytes=$offset-${offset + length - 1}").build()
        http.newCall(req).execute().use { r ->
            // 200 would be the whole file (Range ignored): never read that
            if (r.code != 206) throw JellyfinException(r.code, "HTTP ${r.code} for a range")
            r.body?.bytes() ?: ByteArray(0)
        }
    }

    companion object {
        /** Enough for cards and rows. */
        const val LIST_FIELDS = "DateCreated,ChildCount,RecursiveItemCount,ProviderIds,Overview,PrimaryImageAspectRatio"
        /** A detail page and playback: streams, people, chapters. */
        const val FULL_FIELDS = "$LIST_FIELDS,Taglines,Genres,People,Studios,MediaSources,MediaStreams,Chapters,OriginalTitle,Path"
    }
}

data class ItemsPage(val items: List<BaseItem>, val total: Int)
