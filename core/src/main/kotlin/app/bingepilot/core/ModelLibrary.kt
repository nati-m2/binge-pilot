package app.bingepilot.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** A translation model's card (models/library/<id>.json in the repo): what it translates into, and its files.
 * [name]: its generation's, the same in every language ("Dracula"); null: shown by its version.
 * [labels]: any other word to show beside it, by UI language ("en", "he"...), so a new label needs no app version. */
class ModelCard(val id: String, val lang: String, val version: Int, val name: String?, val engine: Int, val release: String,
                val recommended: Boolean, val experimental: Boolean, val labels: Map<String, String>, val files: Map<String, Part>) {
    class Part(val size: Long, val sha256: String)

    /** Its label in [lang], else in English, else none. */
    fun label(lang: String): String? = labels[lang] ?: labels["en"]

    fun json(): JsonObject = buildJsonObject {
        put("id", id); put("lang", lang); put("version", version); name?.let { put("name", it) }; put("engine", engine); put("release", release)
        put("recommended", recommended); put("experimental", experimental)
        if (labels.isNotEmpty()) put("label", buildJsonObject { labels.forEach { (l, t) -> put(l, t) } })
        put("files", buildJsonObject { files.forEach { (n, p) -> put(n, buildJsonObject { put("size", p.size); put("sha256", p.sha256) }) } })
    }

    companion object {
        /** The files every model has. */
        val FILES = listOf("encoder_model.ort", "decoder_model_merged.ort", "src.vocab", "tgt.vocab")
        // The id is a folder name on the device, the release a part of the address: nothing else gets in
        private val ID = Regex("[a-z][a-z0-9-]{1,30}")
        private val LANG = Regex("[a-z]{2,3}")
        private val RELEASE = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,60}")
        // On screen and in the credit line, where SubText.creditedTo finds it again
        private val TITLE = Regex(SubText.MODEL_NAME)
        private val SHA = Regex("[0-9a-f]{64}")
        private val NAME = Regex("([a-z]+)([0-9]*)")

        /** Null when anything is missing or odd: one bad card does not take the others with it. */
        fun of(e: JsonElement): ModelCard? = runCatching {
            val o = e.jsonObject
            fun text(k: String, r: Regex) = o.getValue(k).jsonPrimitive.content.also { require(r.matches(it)) }
            fun num(k: String) = o.getValue(k).jsonPrimitive.intOrNull!!.also { require(it > 0) }
            val files = o.getValue("files").jsonObject.let { f -> FILES.associateWith { n ->
                val p = f.getValue(n).jsonObject
                Part(p.getValue("size").jsonPrimitive.longOrNull!!.also { require(it in 1..1_000_000_000L) },
                    p.getValue("sha256").jsonPrimitive.content.also { require(SHA.matches(it)) })
            } }
            ModelCard(text("id", ID), text("lang", LANG), num("version"), o["name"]?.jsonPrimitive?.contentOrNull?.takeIf { TITLE.matches(it) }, num("engine"), text("release", RELEASE),
                o["recommended"]?.jsonPrimitive?.booleanOrNull == true, o["experimental"]?.jsonPrimitive?.booleanOrNull == true, labels(o["label"]), files)
        }.getOrNull()

        /** Short plain texts only; an odd one is left out, not the card. */
        private fun labels(e: JsonElement?): Map<String, String> = (e as? JsonObject).orEmpty().mapNotNull { (lang, v) ->
            (v as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { t -> LANG.matches(lang) && t.length in 1..30 && t.none { it.isISOControl() } }?.let { lang to it } }.toMap()

        /** Language and version of a model on the device that no card tells of: "he" is he, 1; "he2" is he, 2. */
        fun named(id: String): Pair<String, Int> = NAME.matchEntire(id)?.let { m ->
            m.groupValues[1] to (m.groupValues[2].toIntOrNull() ?: 1) } ?: (id to 1)
    }
}

/**
 * The translation models on offer: the cards in the repo's models/library folder, read from GitHub. A card put
 * there offers its model, one taken out stops new downloads of it, with no new app version. Until the
 * folder was read once: the cards of the day this app was built. The last read is kept in [cache].
 * Blocking calls; [refresh] throws when the folder can't be read, and the list stays as it was.
 */
class ModelLibrary(private val cache: File?, private val listing: String = LISTING, private val raw: String = RAW,
                   private val now: () -> Long = System::currentTimeMillis) {
    /** Each card with its file's name and git hash, so only changed ones are read again. */
    private class Entry(val name: String, val sha: String, val card: ModelCard?)

    @Volatile private var entries: List<Entry> = load() ?: bundled()
    private var readAt = cache?.lastModified() ?: 0L

    /** Those this app can run; of a language, the recommended one first, then the newest, experimental ones last. */
    val cards: List<ModelCard> get() = entries.mapNotNull { it.card }.filter { it.engine <= ENGINE }
        .sortedWith(compareBy<ModelCard> { it.lang }.thenByDescending { it.recommended }.thenBy { it.experimental }.thenByDescending { it.version })

    /** Reads the folder unless it was read in the last [maxAgeMs]; true when the list changed. */
    @Synchronized fun refresh(maxAgeMs: Long): Boolean {
        if (now() - readAt in 0 until maxAgeMs) return false
        val old = entries.associateBy { it.name }
        val fresh = Json.parseToJsonElement(get(listing).toString(Charsets.UTF_8)).jsonArray.map { it.jsonObject }
            .mapNotNull { o -> (o["name"]?.jsonPrimitive?.contentOrNull ?: "").takeIf { FILE.matches(it) }?.let { it to o.getValue("sha").jsonPrimitive.content } }
            .map { (name, sha) -> old[name]?.takeIf { it.sha == sha } ?: get(raw + name).let { text ->
                // The raw address may still give the file before the change: not kept under the new hash
                check(gitHash(text) == sha) { "models: $name is not up to date yet" }
                Entry(name, sha, parse(name, text.toString(Charsets.UTF_8)))
            } }
        // An empty folder is a mistake or a changed address, not a wish to have no models
        check(fresh.any { it.card != null }) { "models: no cards" }
        val changed = fresh.map { it.name to it.sha }.toSet() != entries.map { it.name to it.sha }.toSet()
        entries = fresh
        readAt = now()
        cache?.runCatching {
            parentFile?.mkdirs()
            val part = File(path + ".part")
            part.writeText(JsonArray(fresh.map { e -> buildJsonObject { put("name", e.name); put("sha", e.sha); e.card?.let { put("card", it.json()) } } }).toString())
            check(part.renameTo(this) || (delete() && part.renameTo(this)))
        }
        return changed
    }

    private fun load(): List<Entry>? = cache?.takeIf { it.length() > 0 }?.runCatching {
        Json.parseToJsonElement(readText()).jsonArray.map { it.jsonObject }.map { o ->
            Entry(o.getValue("name").jsonPrimitive.content, o.getValue("sha").jsonPrimitive.content, o["card"]?.let { ModelCard.of(it) }) }
            .takeIf { l -> l.any { it.card != null } }
    }?.getOrNull()

    companion object {
        /** What this app's engine can run; a card that asks for more is for a newer app. */
        const val ENGINE = 1
        const val LISTING = "https://api.github.com/repos/nati-m2/binge-pilot/contents/models/library?ref=master"
        const val RAW = "https://raw.githubusercontent.com/nati-m2/binge-pilot/master/models/library/"
        /** A model's file: an asset of its release, always in this repo. */
        fun url(c: ModelCard, file: String) = "https://github.com/nati-m2/binge-pilot/releases/download/${c.release}/${c.id}-$file"

        private val FILE = Regex("[a-z0-9-]+\\.json")
        /** The file is named by its id, so a copy left behind under another name can't pass for a model. */
        private fun parse(name: String, text: String) =
            runCatching { Json.parseToJsonElement(text) }.getOrNull()?.let { ModelCard.of(it) }?.takeIf { it.id + ".json" == name }

        private fun bundled(): List<Entry> = ModelLibrary::class.java.getResourceAsStream("/opus-models.json")?.use { s ->
            Json.parseToJsonElement(s.readBytes().toString(Charsets.UTF_8)).jsonArray.mapNotNull { ModelCard.of(it) }.map { Entry(it.id + ".json", "", it) }
        }.orEmpty()

        /** git's name for a file's content, as GitHub lists it. */
        fun gitHash(b: ByteArray): String = MessageDigest.getInstance("SHA-1").run {
            update("blob ${b.size}\u0000".toByteArray()); digest(b) }.joinToString("") { "%02x".format(it) }

        private fun get(url: String): ByteArray {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 10_000; c.readTimeout = 15_000
                c.setRequestProperty("User-Agent", "BingePilot")
                check(c.responseCode == 200) { "models: HTTP ${c.responseCode}" }
                return c.inputStream.use { it.readBytes() }
            } finally { c.disconnect() }
        }
    }
}
