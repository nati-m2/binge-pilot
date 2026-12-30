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
 * [steps]: what runs for a translation, in order ([Step]); none told: the translation alone. The engine runs these and nothing else.
 * [tagger]: the tag step's own models. [lora]: the adapter step's threshold (its file is one of [files]). [strength]: a translation by a stronger model replaces a weaker one's; none told: the version.
 * [labels]: any other word to show beside it, by UI language ("en", "he"...), so a new label needs no app version.
 * [about]: what it does, by UI language too, for the window before its download; [credits]: who made what it is built of, a line each. */
class ModelCard(val id: String, val lang: String, val version: Int, val name: String?, val engine: Int, val release: String,
                val recommended: Boolean, val experimental: Boolean, val labels: Map<String, String>, val files: Map<String, Part>,
                val steps: List<Step> = listOf(Step.Translate), val tagger: Tagger? = null, val strength: Int = version,
                /** The card as it was written, to keep beside the model. */
                val json: String = "", val about: Map<String, String> = emptyMap(), val credits: Map<String, String> = emptyMap(),
                val lora: Lora? = null) {
    class Part(val size: Long, val sha256: String)

    /**
     * A step of a translation, by its name in a card's "steps"; a card naming one this app doesn't know is a bad one.
     * [Tags]: the tag step ([tagger]): the show's own words, then who speaks to whom. [Lora]: after it, lines it left unsure are
     * translated again with a LoRA adapter on the decoder ([lora]).
     */
    enum class Step(val key: String) {
        Translate("translate"), Tags("tags"), Lora("lora");
        companion object { fun of(key: String) = entries.firstOrNull { it.key == key } }
    }

    /** The LoRA step: a line is unsure from the score [from] up to its tag's own threshold. Its adapter is [ADAPTER], among the card's files. */
    class Lora(val from: Float)

    /** The tag step's models: the languages' models that name the same [id] share one copy.
     * [from]: the score each tag counts from ([LineTags.tag]), as measured for this tagger. [base]: how it is read. */
    class Tagger(val id: String, val release: String, val files: Map<String, Part>, val from: List<Float> = LineTags.FROM, val base: TagBase = TagBase.ModernBert) {
        /** One model for the tags and the word guesses ([ONE_FILES]), not two ([TAG_FILES]). */
        val one: Boolean get() = ONE in files
    }

    /** The tag step goes over its translation. */
    val tags: Boolean get() = tagger != null

    /** The step names, for a report line: "translate, tags". */
    val stepNames: String get() = steps.joinToString(", ") { it.key }

    /** Everything to download. */
    val size: Long get() = (files.values + tagger?.files?.values.orEmpty()).sumOf { it.size }

    /** Its label in [lang], else in English, else none. */
    fun label(lang: String): String? = labels[lang] ?: labels["en"]
    fun about(lang: String): String? = about[lang] ?: about["en"]
    fun credits(lang: String): String? = credits[lang] ?: credits["en"]

    /** Trained by us, not only made to fit the device: its credits say so; a card older than credits: by its tag step. */
    private val ours: Boolean get() = credits["en"]?.contains("natilab ©") ?: tags

    /** Its number, told apart from its name: "OpusSubPilot Gen 3". */
    val generation: String get() = "${SubText.CREDIT_NAME} Gen $version"

    companion object {
        /** The names of our own models among [cards], the newest first. Of two cards with one id the first counts: a new name in the library, not the one a device downloaded. */
        fun ours(cards: List<ModelCard>): List<String> = cards.distinctBy { it.id }.filter { it.ours }.sortedByDescending { it.version }.mapNotNull { it.name }.distinct()

        /** The files every model has. */
        val FILES = listOf("encoder_model.ort", "decoder_model_merged.ort", "src.vocab", "tgt.vocab")
        /** The files of the tag step. */
        val TAG_FILES = listOf("tag.ort", "mlm.ort", "bpe.txt", "names.txt", "words.txt")
        /** The files of a tag step whose one model does both (engine 3). */
        const val ONE = "tags.ort"
        val ONE_FILES = listOf(ONE, "bpe.txt", "names.txt", "words.txt")
        /** The LoRA step's adapter (engine 5), beside a decoder made to take one. */
        const val ADAPTER = "lora.onnx_adapter"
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
            fun text(k: String, r: Regex, of: JsonObject = o) = of.getValue(k).jsonPrimitive.content.also { require(r.matches(it)) }
            fun num(k: String) = o.getValue(k).jsonPrimitive.intOrNull!!.also { require(it > 0) }
            fun files(of: JsonObject, names: List<String>) = of.getValue("files").jsonObject.let { f -> names.associateWith { n ->
                val p = f.getValue(n).jsonObject
                Part(p.getValue("size").jsonPrimitive.longOrNull!!.also { require(it in 1..1_000_000_000L) },
                    p.getValue("sha256").jsonPrimitive.content.also { require(SHA.matches(it)) })
            } }
            // A step this app doesn't know makes the card a bad one: it would be run without it. Not one for a newer engine (never run
            // here, ModelLibrary.ENGINE): it is still read, for the name and strength of a model a newer app downloaded
            val newer = num("engine") > ModelLibrary.ENGINE
            val steps = (o["steps"] as? JsonArray)?.mapNotNull { s -> Step.of(s.jsonPrimitive.content) ?: if (newer) null else error("step") }
                ?.takeIf { it.isNotEmpty() } ?: listOf(Step.Translate)
            require(steps.first() == Step.Translate && steps.distinct().size == steps.size)
            val tagger = if (Step.Tags !in steps) null else o.getValue("tagger").jsonObject.let { t ->
                val one = ONE in t.getValue("files").jsonObject
                require(!one || num("engine") >= 3)
                // None told: ModernBERT, the only one until engine 4. Read as another than it is, a tagger gives nonsense
                val base = t["base"]?.jsonPrimitive?.content.let { if (it == null) TagBase.ModernBert else TagBase.of(it)!! }
                require(base == TagBase.ModernBert || (one && num("engine") >= 4))
                Tagger(text("id", ID, t), text("release", RELEASE, t), files(t, if (one) ONE_FILES else TAG_FILES), from(t["from"]), base)
            }
            // The adapter reads the tag step's scores: no LoRA step without it
            val lora = if (Step.Lora !in steps) null else o.getValue("lora").jsonObject.let { l ->
                require(num("engine") >= 5 && Step.Tags in steps && steps.indexOf(Step.Lora) > steps.indexOf(Step.Tags))
                Lora(l.getValue("from").jsonPrimitive.content.toFloat().also { require(it in 0.05f..0.95f) })
            }
            ModelCard(text("id", ID), text("lang", LANG), num("version"), o["name"]?.jsonPrimitive?.contentOrNull?.takeIf { TITLE.matches(it) }, num("engine"), text("release", RELEASE),
                o["recommended"]?.jsonPrimitive?.booleanOrNull == true, o["experimental"]?.jsonPrimitive?.booleanOrNull == true, labels(o["label"]),
                files(o, if (lora != null) FILES + ADAPTER else FILES), steps, tagger, if ("strength" in o) num("strength") else num("version"), e.toString(),
                labels(o["about"], 600), labels(o["credits"], 500, 8), lora)
        }.getOrNull()

        /** Three shares; none told: the first tagger's. Odd ones make the card a bad one: a wrong threshold is a tag on every line. */
        private fun from(e: JsonElement?): List<Float> = if (e == null) LineTags.FROM else
            e.jsonArray.map { it.jsonPrimitive.content.toFloat() }.also { l -> require(l.size == 3 && l.all { it in 0.3f..1f }) }

        /** Plain texts only, up to [most] letters in [rows] lines; an odd one is left out, not the card. */
        private fun labels(e: JsonElement?, most: Int = 30, rows: Int = 1): Map<String, String> = (e as? JsonObject).orEmpty().mapNotNull { (lang, v) ->
            (v as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { t -> LANG.matches(lang) && t.length in 1..most && t.count { it == '\n' } < rows && t.none { it.isISOControl() && it != '\n' } }?.let { lang to it } }.toMap()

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
    /** Each file's name, git hash (only changed ones are read again) and text: a newer app may read what this one can't. */
    private class Entry(val name: String, val sha: String, val text: String) { val card = parse(name, text) }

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
                Entry(name, sha, text.toString(Charsets.UTF_8))
            } }
        // An empty folder is a mistake or a changed address, not a wish to have no models
        check(fresh.any { it.card != null }) { "models: no cards" }
        val changed = fresh.map { it.name to it.sha }.toSet() != entries.map { it.name to it.sha }.toSet()
        entries = fresh
        readAt = now()
        cache?.runCatching {
            parentFile?.mkdirs()
            val part = File(path + ".part")
            part.writeText(JsonArray(fresh.map { e -> buildJsonObject { put("name", e.name); put("sha", e.sha); put("text", e.text) } }).toString())
            check(part.renameTo(this) || (delete() && part.renameTo(this)))
        }
        return changed
    }

    private fun load(): List<Entry>? = cache?.takeIf { it.length() > 0 }?.runCatching {
        Json.parseToJsonElement(readText()).jsonArray.map { it.jsonObject }.map { o ->
            Entry(o.getValue("name").jsonPrimitive.content, o.getValue("sha").jsonPrimitive.content, o.getValue("text").jsonPrimitive.content) }
            .takeIf { l -> l.any { it.card != null } }
    }?.getOrNull()

    companion object {
        /** What this app's engine can run; a card that asks for more is for a newer app. 2: the tag step. 3: the tag step in one model.
         * 4: that model built on [TagBase.UltraBert]. 5: the LoRA step ([ModelCard.Step.Lora]). */
        const val ENGINE = 5
        const val LISTING = "https://api.github.com/repos/nati-m2/binge-pilot/contents/models/library?ref=master"
        const val RAW = "https://raw.githubusercontent.com/nati-m2/binge-pilot/master/models/library/"
        /** A model's file: an asset of its release, always in this repo. */
        fun url(c: ModelCard, file: String) = url(c.release, c.id, file)
        fun url(release: String, id: String, file: String) = "https://github.com/nati-m2/binge-pilot/releases/download/$release/$id-$file"

        private val FILE = Regex("[a-z0-9-]+\\.json")
        /** The file is named by its id, so a copy left behind under another name can't pass for a model. */
        private fun parse(name: String, text: String) =
            runCatching { Json.parseToJsonElement(text) }.getOrNull()?.let { ModelCard.of(it) }?.takeIf { it.id + ".json" == name }

        private fun bundled(): List<Entry> = ModelLibrary::class.java.getResourceAsStream("/opus-models.json")?.use { s ->
            Json.parseToJsonElement(s.readBytes().toString(Charsets.UTF_8)).jsonArray.mapNotNull { e -> ModelCard.of(e)?.let { Entry(it.id + ".json", "", e.toString()) } }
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
