package app.bingepilot.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * The user's own OpenSubtitles account on this device (REST API), as Kodi does it: signed in once per player,
 * then search and download go straight to OpenSubtitles, before any server. Downloads always need the user's
 * sign-in: the app's [apiKey] alone only searches ([SubtitleIndex]). Blocking calls: run them off the main thread.
 */
class OpenSubtitles(private val apiKey: String, private val userAgent: String, private val saved: Saved) {

    /** Where the sign-in is kept (encrypted on the TV, DPAPI on Windows). The password renews an expired token. */
    interface Saved {
        var osUser: String?
        var osPassword: String?
        var osToken: String?
        /** The API host the sign-in answered with (VIP accounts get their own). */
        var osHost: String?
    }

    class Failure(val code: Int, message: String) : Exception(message)

    data class Account(val name: String, val vip: Boolean, val allowed: Int?, val remaining: Int?, val level: String?)

    /** One subtitle file found: [fileId] is what [download] takes. */
    data class Found(
        val fileId: Long, val release: String, val language: String?, val downloads: Int,
        val hashMatch: Boolean, val hearingImpaired: Boolean, val machine: Boolean,
    )

    /** What to look for. An episode: its own IMDb id, or the show's with season and episode numbers. */
    data class Query(
        val language: String,
        val imdbId: String? = null,
        val parentImdbId: String? = null,
        val season: Int? = null,
        val episode: Int? = null,
        val text: String? = null,
        val movieHash: String? = null,
    )

    val usable get() = apiKey.isNotBlank()
    val signedIn get() = usable && !saved.osUser.isNullOrEmpty() && !saved.osPassword.isNullOrEmpty()
    val user get() = saved.osUser

    /** Downloads left today, from the last download or account check; null until one was made. */
    @Volatile var remaining: Int? = null
        private set(v) { field = v; if (v == 0) usedUpAt = System.currentTimeMillis() }
    @Volatile private var usedUpAt = 0L

    /** Today's downloads are used up: skip the account for a while (the count resets daily; it is checked again then). */
    val usedUp get() = remaining == 0 && System.currentTimeMillis() - usedUpAt < RECHECK_MS

    /** Checks the user and password, and keeps them on success. Failure 401: wrong user or password. */
    fun signIn(user: String, password: String): Account {
        val r = call("POST", "/login", body = JsonObject(mapOf("username" to JsonPrimitive(user), "password" to JsonPrimitive(password))),
            host = HOST)
        val token = r.str("token") ?: throw Failure(500, "no token")
        saved.osUser = user; saved.osPassword = password; saved.osToken = token
        // A host name ("vip-api.opensubtitles.com"); kept as one even if it ever comes as a URL
        saved.osHost = r.str("base_url")?.substringAfter("://")?.substringBefore('/')?.takeIf { it.isNotBlank() } ?: HOST
        return account(r["user"]?.jsonObject, user)
    }

    fun signOut() {
        val token = saved.osToken
        if (token != null) runCatching { call("DELETE", "/logout", token = token) }
        saved.osUser = null; saved.osPassword = null; saved.osToken = null; saved.osHost = null
        remaining = null
    }

    /** The signed-in account with today's quota; null when not signed in or unreachable. */
    fun account(): Account? {
        if (!signedIn) return null
        return runCatching { withToken { t -> account(call("GET", "/infos/user", token = t)["data"]?.jsonObject, saved.osUser!!) } }.getOrNull()
    }

    private fun account(o: JsonObject?, name: String): Account {
        val left = o?.int("remaining_downloads")
        if (left != null) remaining = left
        return Account(name, o?.bool("vip") == true, o?.int("allowed_downloads"), left, o?.str("level"))
    }

    /** Best first: a file-hash match, then the most downloaded. Translations by machine or AI are left out. */
    fun search(q: Query): List<Found> {
        val p = sortedMapOf<String, String>()
        p["languages"] = languages(q.language)
        q.imdbId?.let { p["imdb_id"] = digits(it) }
        if (q.imdbId == null) q.parentImdbId?.let { p["parent_imdb_id"] = digits(it) }
        if (q.imdbId == null) q.season?.let { p["season_number"] = it.toString() }
        if (q.imdbId == null) q.episode?.let { p["episode_number"] = it.toString() }
        if (q.imdbId == null && q.parentImdbId == null) q.text?.let { p["query"] = it.lowercase() }
        q.movieHash?.let { p["moviehash"] = it }
        if (p.size == 1) return emptyList()
        // Sorted, lower case: what the API asks for, so it doesn't redirect
        val query = p.entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        val r = call("GET", "/subtitles?$query", host = saved.osHost ?: HOST)
        val out = r["data"]?.jsonArray.orEmpty().mapNotNull { e ->
            val a = e.jsonObject["attributes"]?.jsonObject ?: return@mapNotNull null
            val file = a["files"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@mapNotNull null
            val id = file["file_id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            Found(id, a.str("release")?.takeIf { it.isNotBlank() } ?: file.str("file_name") ?: id.toString(), a.str("language"),
                a.int("download_count") ?: 0, a.bool("moviehash_match") == true, a.bool("hearing_impaired") == true,
                a.bool("ai_translated") == true || a.bool("machine_translated") == true)
        }
        return out.filter { !it.machine }.sortedWith(compareByDescending<Found> { it.hashMatch }.thenByDescending { it.downloads })
    }

    /** The file as SRT, or null when today's downloads are used up (then [remaining] is 0). */
    fun download(fileId: Long): ByteArray? {
        val r = try {
            withToken { t ->
                call("POST", "/download", token = t,
                    body = JsonObject(mapOf("file_id" to JsonPrimitive(fileId), "sub_format" to JsonPrimitive("srt"))))
            }
        } catch (e: Failure) {
            // 406: the daily limit
            if (e.code == 406) { remaining = 0; return null }
            throw e
        }
        r.int("remaining")?.let { remaining = it }
        val link = r.str("link") ?: return null
        return fetch(link)
    }

    /** Runs [block] with the token; an expired one (401) is renewed once with the kept password. */
    private fun <T> withToken(block: (String) -> T): T {
        val token = saved.osToken ?: renew()
        return try { block(token) } catch (e: Failure) {
            if (e.code != 401) throw e
            block(renew())
        }
    }

    private fun renew(): String {
        val user = saved.osUser ?: throw Failure(401, "signed out")
        val pass = saved.osPassword ?: throw Failure(401, "signed out")
        signIn(user, pass)
        return saved.osToken ?: throw Failure(401, "no token")
    }

    private fun call(method: String, path: String, token: String? = null, body: JsonObject? = null,
                     host: String = saved.osHost ?: HOST): JsonObject {
        val c = URL("https://$host/api/v1$path").openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 8_000; c.readTimeout = 15_000
            c.setRequestProperty("Api-Key", apiKey)
            c.setRequestProperty("User-Agent", userAgent)
            c.setRequestProperty("Accept", "application/json")
            token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().encodeToByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            if (code !in 200..299) throw Failure(code, messageOf(text) ?: "HTTP $code")
            return runCatching { Json.parseToJsonElement(text).jsonObject }.getOrDefault(JsonObject(emptyMap()))
        } finally { c.disconnect() }
    }

    private fun fetch(link: String): ByteArray {
        val c = URL(link).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8_000; c.readTimeout = 15_000
            c.setRequestProperty("User-Agent", userAgent)
            if (c.responseCode !in 200..299) throw Failure(c.responseCode, "download failed")
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    companion object {
        const val HOST = "api.opensubtitles.com"
        private const val RECHECK_MS = 60 * 60_000L

        /** OpenSubtitles' codes: ISO 639-1, with Portuguese split in two. */
        fun languages(code: String): String = when (val c = code.lowercase().take(2)) {
            "pt" -> "pt-br,pt-pt"
            "zh" -> "zh-cn,zh-tw"
            else -> c
        }

        private fun digits(imdb: String) = imdb.removePrefix("tt").trimStart('0')

        private fun messageOf(text: String): String? = runCatching {
            val o = Json.parseToJsonElement(text).jsonObject
            o.str("message") ?: o["errors"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull
        }.getOrNull()

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
        private fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull
        private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
    }
}

/**
 * OpenSubtitles' file hash: the size plus the 64-bit little-endian words of the first and last 64KB.
 * [read] returns [length] bytes at [offset] (a Range request on the server's file).
 */
object MovieHash {
    private const val CHUNK = 65536

    fun of(size: Long, read: (offset: Long, length: Int) -> ByteArray): String? {
        if (size < CHUNK * 2) return null
        var h = size
        for (part in listOf(read(0, CHUNK), read(size - CHUNK, CHUNK))) {
            if (part.size < CHUNK) return null
            for (i in 0 until CHUNK step 8) {
                var w = 0L
                for (b in 7 downTo 0) w = (w shl 8) or (part[i + b].toLong() and 0xFF)
                h += w
            }
        }
        return "%016x".format(h)
    }
}
