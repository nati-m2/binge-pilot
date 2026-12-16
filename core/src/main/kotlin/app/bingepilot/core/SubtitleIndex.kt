package app.bingepilot.core

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * The OpenSubtitles files listed under a title's IMDb id (REST API, search only: no download, no quota).
 * A search result whose file is listed belongs to this episode or movie for sure; one that is not may be
 * another show's that only shares words ("Time.2021" for an anime episode, 2026-12-13). Plex's results carry the
 * same file numbers ([fileId]). [apiKey] is the app's own (one for every user); empty: off.
 */
class SubtitleIndex(private val apiKey: String, private val userAgent: String) {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    val enabled get() = apiKey.isNotBlank()

    /** File ids listed for [imdbId] ("tt13932680" or digits) in [language] (ISO 639-1); null: unknown (off, no answer). */
    fun fileIds(imdbId: String?, language: String): Set<String>? {
        if (!enabled) return null
        val id = imdbId?.removePrefix("tt")?.trimStart('0')?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: return null
        val lang = language.lowercase().take(2)
        val key = "$id/$lang"
        cache[key]?.let { return it }
        val ids = mutableSetOf<String>()
        var page = 1
        while (page <= MAX_PAGES) {
            val body = get("imdb_id=$id&languages=${URLEncoder.encode(lang, "UTF-8")}&page=$page") ?: return null
            FILE_ID.findAll(body).forEach { ids += it.groupValues[1] }
            val pages = TOTAL_PAGES.find(body)?.groupValues?.get(1)?.toIntOrNull() ?: 1
            if (page >= pages) break
            page++
        }
        cache[key] = ids
        return ids
    }

    private fun get(query: String): String? = runCatching {
        val c = URL("$BASE/subtitles?$query").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 5_000; c.readTimeout = 8_000
            c.setRequestProperty("Api-Key", apiKey)
            c.setRequestProperty("User-Agent", userAgent)
            c.setRequestProperty("Accept", "application/json")
            if (c.responseCode != 200) null else c.inputStream.use { it.readBytes().decodeToString() }
        } finally { c.disconnect() }
    }.getOrNull()

    companion object {
        private const val BASE = "https://api.opensubtitles.com/api/v1"
        private const val MAX_PAGES = 3
        private val FILE_ID = Regex(""""file_id"\s*:\s*(\d+)""")
        private val TOTAL_PAGES = Regex(""""total_pages"\s*:\s*(\d+)""")

        /** The OpenSubtitles file number in a result's provider key ("/library/streams/8502623"). */
        fun fileId(sourceKey: String?): String? = sourceKey?.substringAfterLast('/')?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
    }
}
