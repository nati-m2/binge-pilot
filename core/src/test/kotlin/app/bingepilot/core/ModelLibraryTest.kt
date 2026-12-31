package app.bingepilot.core

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files

class ModelLibraryTest {
    /** The repo's folder: file name -> text; [raw] gives another text than the listing's (GitHub's cache). */
    private val folder = linkedMapOf<String, String>()
    private val raw = mutableMapOf<String, String>()
    private val asked = mutableListOf<String>()
    private var down = false
    private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val path = ex.requestURI.path; asked += path
            val body = if (down) null else if (path == "/list") folder.entries.joinToString(",", "[", "]") { (n, t) ->
                """{"name":"$n","type":"file","sha":"${ModelLibrary.gitHash(t.toByteArray())}"}""" }
            else path.removePrefix("/raw/").let { raw[it] ?: folder[it] }
            val b = body?.toByteArray()
            if (b == null) ex.sendResponseHeaders(if (down) 403 else 404, -1) else { ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.write(b) }
            ex.close()
        }
        start()
    }
    private val dir = Files.createTempDirectory("models").toFile()
    private val cache = File(dir, "models.json")
    private var clock = 1_000_000_000L
    private fun library(c: File? = cache) = "http://127.0.0.1:${http.address.port}".let { ModelLibrary(c, "$it/list", "$it/raw/") { clock } }
    @After fun stop() { http.stop(0); dir.deleteRecursively() }

    private fun card(id: String, lang: String = id.take(2), version: Int = 1, engine: Int = 1, release: String = "opus-mt-1", sha: String = "a".repeat(64),
                     recommended: Boolean = false, experimental: Boolean = false) =
        """{"id":"$id","lang":"$lang","version":$version,"engine":$engine,"release":"$release","recommended":$recommended,"experimental":$experimental,"files":{""" +
            ModelCard.FILES.joinToString(",") { """"$it":{"size":10,"sha256":"$sha"}""" } + "}}"
    private fun ids(l: ModelLibrary) = l.cards.map { it.id }

    /** None ships inside the app: before the folder was read once there is no list, also when the read fails; after it, the kept one. */
    @Test fun beforeAnyReadThereIsNoList() {
        val l = library()
        assertFalse(l.listed); assertEquals(emptyList<String>(), ids(l))
        down = true
        assertTrue(runCatching { l.refresh(0) }.isFailure)
        assertFalse(l.listed)
        down = false; folder["he2.json"] = card("he2", "he", 2, recommended = true)
        assertTrue(l.refresh(0)); assertTrue(l.listed)
        assertEquals(listOf("he2"), ids(library()))
        assertTrue(library().listed)
    }

    /** A kept list that can't be read is none: read at once, not after the wait. */
    @Test fun aBadKeptListIsReadAgainAtOnce() {
        folder["he2.json"] = card("he2", "he", 2)
        cache.writeText("not json"); clock = cache.lastModified() + 1000 // written a second ago
        val l = library(); assertFalse(l.listed)
        assertTrue(l.refresh(10 * 60_000L)); assertEquals(listOf("he2"), ids(l))
    }

    /** Every card in the repo is one the app can read, named by its id; one of each language is recommended. */
    @Test fun theRepoCardsAreGood() {
        val cards = File("../models/library").listFiles { f -> f.name.endsWith(".json") }!!.map { f ->
            val c = ModelCard.of(kotlinx.serialization.json.Json.parseToJsonElement(f.readText()))
            assertEquals(f.name, c?.id + ".json")
            assertEquals(c!!.lang to c.version, ModelCard.named(c.id))
            c
        }
        cards.groupBy { it.lang }.forEach { (lang, l) -> assertEquals(lang, 1, l.count { it.recommended }) }
        assertTrue(cards.none { it.recommended && it.experimental })
        assertTrue(cards.all { it.name != null })
        cards.groupBy { it.lang }.values.forEach { l -> assertEquals("a name for each version", l.size, l.map { it.name }.distinct().size) }
    }

    /** The credit line in About: a name changed in the library is the one shown, also where the model was downloaded under the old one. */
    @Test fun ourOwnModelsByTheNamesInTheirCards() {
        File("../models/library").listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }.forEach { folder[it.name] = it.readText() }
        val built = library(null).also { it.refresh(0) }.cards
        assertEquals(listOf("Loki", "Loki Classic"), ModelCard.ours(built))
        val loki = built.first { it.id == "he7" }
        fun changed(json: String) = ModelCard.of(kotlinx.serialization.json.Json.parseToJsonElement(json))
        val renamed = changed(loki.json.replace("\"Loki\"", "\"Thor\""))!!
        assertEquals(listOf("Thor", "Loki Classic"), ModelCard.ours(built.map { if (it.id == "he7") renamed else it } + loki))
        // No longer on offer, still on this device; and a card from before the credits
        val nemo = changed(loki.json.replace("\"he7\"", "\"he3\"").replace("\"Loki\"", "\"Nemo\"").replace("\"version\":7", "\"version\":3").replace("\"credits\"", "\"was\""))!!
        assertEquals(listOf("Loki", "Loki Classic", "Nemo"), ModelCard.ours(built + nemo))
    }

    @Test fun theRecommendedOneIsFirstAndTheMarkCanMove() {
        folder["he.json"] = card("he"); folder["he2.json"] = card("he2", version = 2, recommended = true); folder["he3.json"] = card("he3", version = 3)
        val l = library(); l.refresh(0); assertEquals(listOf("he2", "he3", "he"), ids(l))
        folder["he.json"] = card("he", recommended = true); folder["he2.json"] = card("he2", version = 2)
        l.refresh(0); assertEquals(listOf("he", "he3", "he2"), ids(l))
        assertEquals("kept with the mark", listOf("he", "he3", "he2"), ids(library()))
    }

    @Test fun aCardPutInTheFolderIsOfferedAndOneTakenOutIsNot() {
        folder["he2.json"] = card("he2", version = 2); folder["README.md"] = "not a card"
        val l = library()
        assertTrue(l.refresh(0)); assertEquals(listOf("he2"), ids(l))
        folder["he3.json"] = card("he3", version = 3)
        assertTrue(l.refresh(0)); assertEquals(listOf("he3", "he2"), ids(l))
        assertEquals("only the new one is read", 1, asked.count { it == "/raw/he2.json" })
        // Version 3 was a mistake
        folder.remove("he3.json")
        assertTrue(l.refresh(0)); assertEquals(listOf("he2"), ids(l))
        assertFalse(l.refresh(0))
        // Another start of the app, with no network
        down = true
        assertEquals(listOf("he2"), ids(library()))
    }

    /** With no recommended one, an experimental model is still not the first pick, though it is the newest. */
    @Test fun anExperimentalOneComesLast() {
        folder["he.json"] = card("he"); folder["he2.json"] = card("he2", version = 2); folder["he3.json"] = card("he3", version = 3, experimental = true)
        val l = library(); l.refresh(0); assertEquals(listOf("he2", "he", "he3"), ids(l))
        assertEquals("he3", library().cards.single { it.experimental }.id)
    }

    @Test fun aLabelInTheUsersLanguage() {
        fun put(label: String) { folder["he.json"] = card("he").replace("\"files\"", "\"label\":$label,\"files\"") }
        put("""{"en":"For strong computers","he":"למחשבים חזקים","fr":"${"x".repeat(31)}","de":5,"xx-1":"no"}""")
        library().refresh(0)
        val c = library().cards.single() // kept with it
        assertEquals("למחשבים חזקים", c.label("he")); assertEquals("For strong computers", c.label("fr")); assertEquals(setOf("en", "he", "de"), c.labels.keys)
        put("\"text\""); val l = library(); l.refresh(0)
        assertNull("an odd label is no reason to lose the model", l.cards.single().label("he"))
    }

    @Test fun readAgainOnlyWhenOld() {
        folder["he.json"] = card("he")
        val l = library(); l.refresh(1000); asked.clear()
        clock += 500; assertFalse(l.refresh(1000)); assertTrue(asked.isEmpty())
        clock += 600; l.refresh(1000); assertEquals(listOf("/list"), asked)
    }

    @Test fun aFolderThatCantBeReadChangesNothing() {
        folder["he.json"] = card("he")
        val l = library(); l.refresh(0)
        fun fails() = assertTrue(runCatching { l.refresh(0) }.isFailure).also { assertEquals(listOf("he"), ids(l)) }
        down = true; fails()
        down = false; folder.clear(); fails()
        folder["he.json"] = card("he", version = 5); raw["he.json"] = card("he"); fails()
        raw.clear(); l.refresh(0); assertEquals(5, l.cards.single().version)
    }

    @Test fun badCardsAndNewerEnginesAreLeftOut() {
        folder["he.json"] = card("he")
        folder["es.json"] = "{ broken"
        folder["fr.json"] = card("fr", release = "../../other")
        folder["de.json"] = card("de", sha = "short")
        folder["ru.json"] = card("ru2", version = 2) // another name than its id
        folder["pt2.json"] = card("pt2", version = 2, engine = ModelLibrary.ENGINE + 1)
        val l = library(); l.refresh(0)
        assertEquals(listOf("he"), ids(l))
        assertNull(ModelCard.of(kotlinx.serialization.json.Json.parseToJsonElement(card("he", lang = "../x"))))
    }

    /** What the window before a download says. */
    @Test fun aCardThatTellsWhatIsNew() {
        fun of(about: String) = ModelCard.of(kotlinx.serialization.json.Json.parseToJsonElement(card("he3", version = 3).replace("\"files\"", "\"about\":$about,\"files\"")))!!
        val c = of("""{"en":"Knows more","he":"יודע יותר","fr":"${"x".repeat(601)}"}""")
        assertEquals("OpusSubPilot Gen 3", c.generation)
        assertEquals("יודע יותר", c.about("he")); assertEquals("too long: in English", "Knows more", c.about("fr")); assertEquals("Knows more", c.about("ru"))
        assertNull("an odd one costs its text, not the model", of("3").about("en"))
        assertNull("in one line", of("""{"en":"a\nb"}""").about("en"))
        fun credits(t: String) = of("""{"en":"x"},"credits":{"en":"$t"}""").credits("he")
        assertEquals("a line each", "a\nb", credits("a\\nb")); assertNull("not a long list", credits("a\\n".repeat(9) + "a")); assertNull(credits("a\\tb"))
    }

    /** The cards in the repo, as an app has them on its first day: every text fits, in every language of the app. */
    @Test fun theRepoCardsSayWhatTheyAre() {
        val cards = File("../models/library").listFiles { f -> f.extension == "json" }!!.map { it.name to ModelCard.of(kotlinx.serialization.json.Json.parseToJsonElement(it.readText()))!! }
        for ((n, c) in cards) for (l in listOf("en", "he", "es", "fr", "de", "pt", "ru", "ar")) { assertTrue("$n label $l", l in c.labels); assertTrue("$n about $l", l in c.about); assertTrue("$n credits $l", l in c.credits) }
    }

    /** The tag step's own models come in the card; without them it can't run, so the card is a bad one. */
    @Test fun aCardWithTheTagStep() {
        fun of(s: String) = ModelCard.of(kotlinx.serialization.json.Json.parseToJsonElement(s))
        val part = """{"size":100,"sha256":"${"b".repeat(64)}"}"""
        fun tagger(files: List<String>) = """"steps":["translate","tags"],"tagger":{"id":"he-tags1","release":"opus-mt-4","files":{""" + files.joinToString(",") { "\"$it\":$part" } + "}},\"files\""
        val plain = card("he3", version = 3, engine = 2)
        val c = of(plain.replace("\"files\"", tagger(ModelCard.TAG_FILES)))!!
        assertTrue(c.tags); assertEquals("he-tags1", c.tagger!!.id); assertEquals(540, c.size); assertEquals(3, c.strength)
        assertEquals("read again from what is kept beside the model", c.tagger!!.files.keys, of(c.json)!!.tagger!!.files.keys)
        assertNull(of(plain.replace("\"files\"", tagger(ModelCard.TAG_FILES.drop(1)))))
        assertNull(of(plain.replace("\"files\"", "\"steps\":[\"translate\",\"tags\"],\"files\"")))
        assertFalse(of(plain)!!.tags); assertEquals(40, of(plain)!!.size)
        fun from(v: String) = of(plain.replace("\"files\"", tagger(ModelCard.TAG_FILES).replace("\"release\"", "\"from\":$v,\"release\"")))
        assertEquals("none told: the first tagger's", LineTags.FROM, c.tagger!!.from)
        assertEquals(listOf(0.861f, 0.81f, 0.721f), from("[0.861,0.810,0.721]")!!.tagger!!.from)
        for (odd in listOf("[0.861,0.810]", "[0.861,0.810,0]", "[0.861,0.810,\"x\"]", "0.8", "[0.861,0.810,\"NaN\"]")) assertNull(odd, from(odd))
        assertEquals("a newer one may be weaker, and says so", 1, of(plain.replace("\"files\"", "\"strength\":1,\"files\""))!!.strength)
        assertFalse(c.tagger!!.one)
    }

    /** One model for the tags and the word guesses: its own list of files, and only from engine 3, so older apps leave the card out. */
    @Test fun aTagStepInOneModel() {
        fun of(s: String) = ModelCard.of(kotlinx.serialization.json.Json.parseToJsonElement(s))
        val part = """{"size":100,"sha256":"${"b".repeat(64)}"}"""
        fun tagger(files: List<String>) = """"steps":["translate","tags"],"tagger":{"id":"he-tags3","release":"opus-mt-5","files":{""" + files.joinToString(",") { "\"$it\":$part" } + "}},\"files\""
        val c = of(card("he4", version = 4, engine = 3).replace("\"files\"", tagger(ModelCard.ONE_FILES)))!!
        assertTrue(c.tagger!!.one); assertEquals(ModelCard.ONE_FILES.toSet(), c.tagger!!.files.keys); assertEquals(440, c.size)
        assertTrue(of(c.json)!!.tagger!!.one)
        assertNull("engine 2 can't run it", of(card("he4", version = 4, engine = 2).replace("\"files\"", tagger(ModelCard.ONE_FILES))))
        assertNull(of(card("he4", version = 4, engine = 3).replace("\"files\"", tagger(ModelCard.ONE_FILES.drop(1)))))
        assertTrue(3 <= ModelLibrary.ENGINE)
    }

    /** Built on UltraBERT: says so, and only from engine 4, so older apps leave the card out. One this app does not know is a bad card, not read as another. */
    @Test fun aTagStepOnAnotherBase() {
        fun of(s: String) = ModelCard.of(kotlinx.serialization.json.Json.parseToJsonElement(s))
        val part = """{"size":100,"sha256":"${"b".repeat(64)}"}"""
        fun tagger(base: String, files: List<String> = ModelCard.ONE_FILES) = """"steps":["translate","tags"],"tagger":{"id":"he-tags4",$base"release":"opus-mt-6","files":{""" + files.joinToString(",") { "\"$it\":$part" } + "}},\"files\""
        fun card(engine: Int, tagger: String) = card("he5", version = 5, engine = engine).replace("\"files\"", tagger)
        val c = of(card(4, tagger("\"base\":\"ultrabert\",")))!!
        assertEquals(TagBase.UltraBert, c.tagger!!.base); assertEquals("read again from what is kept beside the model", TagBase.UltraBert, of(c.json)!!.tagger!!.base)
        assertEquals("none told", TagBase.ModernBert, of(card(3, tagger("")))!!.tagger!!.base)
        assertNull("engine 3 can't run it", of(card(3, tagger("\"base\":\"ultrabert\","))))
        assertNull(of(card(4, tagger("\"base\":\"other\",")))); assertNull(of(card(4, tagger("\"base\":\"ultrabert\",", ModelCard.TAG_FILES))))
        assertTrue(4 <= ModelLibrary.ENGINE)
    }

    /** A LoRA step after the tag step: its adapter among the model's files, its threshold, and only from engine 5. A step this app
     * doesn't know, or one named before what it needs, makes the card a bad one: it would run without it. */
    @Test fun aLoraStep() {
        fun of(s: String) = ModelCard.of(kotlinx.serialization.json.Json.parseToJsonElement(s))
        val part = """{"size":100,"sha256":"${"b".repeat(64)}"}"""
        val tagger = """"tagger":{"id":"he-tags4","base":"ultrabert","release":"opus-mt-6","files":{""" + ModelCard.ONE_FILES.joinToString(",") { "\"$it\":$part" } + "}},"
        fun card(engine: Int = 5, steps: String = "\"translate\",\"tags\",\"lora\"", lora: String = "\"lora\":{\"from\":0.2},", adapter: Boolean = true) =
            card("he6", version = 6, engine = engine).replace("\"files\":{", "\"steps\":[$steps],$tagger$lora\"files\":{" + if (adapter) "\"${ModelCard.ADAPTER}\":$part," else "")
        val c = of(card())!!
        assertEquals(listOf(ModelCard.Step.Translate, ModelCard.Step.Tags, ModelCard.Step.Lora), c.steps); assertEquals("translate, tags, lora", c.stepNames)
        assertEquals(0.2f, c.lora!!.from); assertTrue(ModelCard.ADAPTER in c.files); assertEquals(0.2f, of(c.json)!!.lora!!.from)
        assertNull("engine 4 can't run it", of(card(engine = 4)))
        assertNull("no adapter", of(card(adapter = false)))
        assertNull("no threshold", of(card(lora = "")))
        for (odd in listOf("0", "1.5", "\"x\"")) assertNull(odd, of(card(lora = "\"lora\":{\"from\":$odd},")))
        assertNull("it reads the tag step's scores", of(card(steps = "\"translate\",\"lora\"")))
        assertNull("after the tag step", of(card(steps = "\"translate\",\"lora\",\"tags\"")))
        assertNull("a step this app doesn't know", of(card(steps = "\"translate\",\"tags\",\"dance\"")))
        assertNull("twice", of(card(steps = "\"translate\",\"tags\",\"tags\",\"lora\"")))
        // A newer app's card, kept beside a model it downloaded: still read for its name and strength, never run here
        val newer = of(card(engine = ModelLibrary.ENGINE + 1, steps = "\"translate\",\"tags\",\"dance\",\"lora\""))!!
        assertEquals(listOf(ModelCard.Step.Translate, ModelCard.Step.Tags, ModelCard.Step.Lora), newer.steps)
        assertNull("the translation first", of(card(steps = "\"tags\",\"translate\",\"lora\"")))
        assertEquals("without the step the adapter is not one of its files", ModelCard.FILES.toSet(), of(card(adapter = false, lora = "", steps = "\"translate\",\"tags\""))!!.files.keys)
        assertTrue(5 <= ModelLibrary.ENGINE)
    }

    /** What this version can't read is kept as text, for the next version to read with no new download. */
    @Test fun anUnreadableCardIsKeptAsItIs() {
        folder["he.json"] = card("he"); folder["he9.json"] = """{"id":"he9","shape":"new"}"""
        library().refresh(0)
        assertTrue(cache.readText().contains("shape"))
        assertEquals(listOf("he"), ids(library()))
    }

    @Test fun gitHashIsGits() = assertEquals("ce013625030ba8dba906f756967f9e9ca394464a", ModelLibrary.gitHash("hello\n".toByteArray()))
}
