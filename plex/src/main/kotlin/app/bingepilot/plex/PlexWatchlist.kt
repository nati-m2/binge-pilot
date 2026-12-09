package app.bingepilot.plex

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * The account's Watchlist on Plex's discover service. The one online feature
 * kept: items are matched to the local server; nothing links to streaming services.
 */
class PlexWatchlist(
    private val http: OkHttpClient,
    private val info: ClientInfo,
    private val token: String,
    private val baseUrl: String = "https://discover.provider.plex.tv",
) {
    /** Watchlisted movies and shows; ratingKey here is the discover id. */
    suspend fun items(): List<Metadata> {
        val url = "$baseUrl/library/sections/watchlist/all".toHttpUrl().newBuilder()
            .addQueryParameter("includeAdvanced", "1")
            .addQueryParameter("includeMeta", "1")
            .build()
        // discover caps the page size at 100 (more returns HTTP 400)
        val out = mutableListOf<Metadata>()
        while (out.size < MAX_ITEMS) {
            val req = info.apply(Request.Builder(), token).url(url)
                .header("X-Plex-Container-Start", out.size.toString())
                .header("X-Plex-Container-Size", PAGE.toString()).get().build()
            val c = PlexJson.decodeFromString(ContainerResponse.serializer(), http.fetch(req)).container
            out += c.metadata
            if (c.metadata.size < PAGE || out.size >= (c.totalSize ?: 0)) break
        }
        return out
    }


    suspend fun add(discoverKey: String) = action("addToWatchlist", discoverKey)
    suspend fun remove(discoverKey: String) = action("removeFromWatchlist", discoverKey)

    private suspend fun action(name: String, key: String) {
        val url = "$baseUrl/actions/$name".toHttpUrl().newBuilder().addQueryParameter("ratingKey", key).build()
        http.fetch(info.apply(Request.Builder(), token).url(url).put(ByteArray(0).toRequestBody()).build())
    }

    companion object {
        private const val PAGE = 100
        private const val MAX_ITEMS = 1000

        /** Discover id from a new-agent guid (plex://movie/<id>); legacy agent guids have none. */
        fun discoverKey(guid: String?): String? =
            guid?.takeIf { it.startsWith("plex://") }?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
    }
}
