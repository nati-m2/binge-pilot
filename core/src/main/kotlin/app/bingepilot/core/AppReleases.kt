package app.bingepilot.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * The app's versions on GitHub, as the updaters of the TV, the phone and the PC read them.
 * v1.2.3 is a version for everyone; v1.2.3-beta.1 comes before it, a pre-release, for those who asked for beta versions.
 */
object AppReleases {
    private const val ALL = "https://api.github.com/repos/nati-m2/binge-pilot/releases"
    private val TAG = Regex("""v(\d.*)""")
    private val VERSION = Regex("""(\d{1,3})(?:\.(\d{1,3}))?(?:\.(\d{1,3}))?(?:-(.+))?""")
    private val BETA = Regex("""beta\.(\d{1,3})""")
    private const val DONE = 999L

    /** GitHub's "latest" is never a pre-release: only who wants [beta] versions reads the list. */
    fun url(beta: Boolean): String = if (beta) "$ALL?per_page=20" else "$ALL/latest"

    /** A version as one number, to compare: 1.2.3-beta.2 is under 1.2.3, and any other word (a trial build) under both. 0: not a version. */
    fun number(version: String): Long {
        val (a, b, c, word) = VERSION.matchEntire(version)?.destructured ?: return 0
        val end = if (word.isEmpty()) DONE else BETA.matchEntire(word)?.groupValues?.get(1)?.toLong()?.coerceAtMost(DONE - 1) ?: 0
        return listOf(a, b, c).fold(0L) { n, p -> n * 1000 + (p.toLongOrNull() ?: 0) } * 1000 + end
    }

    /** A file of a release. [name]: as it matched. [sha256]: GitHub's own, of the file it got. */
    class Asset(val version: String, val name: MatchResult, val url: String, val size: Long, val sha256: String?)

    /**
     * What [url] answered ([body]) has above [current], the newest version first: the file of each release whose name is like [file].
     * A release without one is left out: its files may still be on their way. So are the translation models' releases.
     */
    fun above(current: String, body: String, beta: Boolean, file: Regex): List<Asset> {
        val e = Json.parseToJsonElement(body)
        val now = number(current)
        return (if (e is JsonArray) e.toList() else listOf(e)).mapNotNull { r -> asset(r.jsonObject, beta, file) }
            .filter { number(it.version) > now }.sortedByDescending { number(it.version) }
    }

    private fun asset(release: JsonObject, beta: Boolean, file: Regex): Asset? {
        fun JsonObject.text(k: String) = (get(k) as? JsonPrimitive)?.contentOrNull
        val version = release.text("tag_name")?.let { TAG.matchEntire(it) }?.groupValues?.get(1) ?: return null
        if (number(version) == 0L || release.text("draft") == "true" || (!beta && '-' in version)) return null
        return (release["assets"] as? JsonArray)?.firstNotNullOfOrNull { a: JsonElement ->
            val o = a.jsonObject
            val name = file.matchEntire(o.text("name").orEmpty()) ?: return@firstNotNullOfOrNull null
            Asset(version, name, o.text("browser_download_url") ?: return@firstNotNullOfOrNull null, (o["size"] as? JsonPrimitive)?.longOrNull ?: 0,
                o.text("digest")?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"))
        }
    }
}
