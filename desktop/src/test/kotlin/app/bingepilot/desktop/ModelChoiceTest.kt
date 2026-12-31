package app.bingepilot.desktop

import app.bingepilot.core.ModelCard
import app.bingepilot.core.ModelLibrary
import app.bingepilot.data.MachineTranslator
import app.bingepilot.data.OpusMt
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest

/** The models on a device, beside the repo's folder. The "models" are small files taken from the side folder. */
class ModelChoiceTest {
    private val folder = linkedMapOf<String, String>()
    private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val path = ex.requestURI.path
            val b = (if (path == "/list") folder.entries.joinToString(",", "[", "]") { (n, t) ->
                """{"name":"$n","sha":"${ModelLibrary.gitHash(t.toByteArray())}"}""" } else folder.getValue(path.removePrefix("/raw/"))).toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.write(b); ex.close()
        }
        start()
    }
    private val dir = Files.createTempDirectory("sync").toFile()
    private val side = File(dir, "side").apply { mkdirs() }
    private val base = "http://127.0.0.1:${http.address.port}"
    private fun device() = MachineTranslator(OpusMt(File(dir, "opus"), OkHttpClient(), side,
        ModelLibrary(File(dir, "opus/models.json"), "$base/list", "$base/raw/")))
    @After fun stop() { http.stop(0); dir.deleteRecursively() }

    /** The card of a made-up model, its files ready to be "downloaded". */
    private fun model(id: String, good: Boolean = true, recommended: Boolean = false, name: String? = null, tagger: String? = null): String {
        val (lang, version) = ModelCard.named(id)
        val tags = tagger?.let { """"steps":["translate","tags"],"tagger":{"id":"$it","release":"t","files":{${files(it, ModelCard.TAG_FILES, good)}}},""" } ?: ""
        return """{"id":"$id","lang":"$lang","version":$version,${name?.let { "\"name\":\"$it\"," } ?: ""}"engine":1,"release":"r","recommended":$recommended,$tags"files":{""" +
            files(id, ModelCard.FILES, good) + "}}"
    }
    private fun files(id: String, names: List<String>, good: Boolean) = names.joinToString(",") { n ->
        val text = "$id $n"
        File(side, "$id-$n").writeText(if (good) text else "damaged")
        val sha = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        """"$n":{"size":${text.length},"sha256":"$sha"}"""
    }

    /** A model an older app version downloaded. */
    private fun installed(id: String) = ModelCard.FILES.forEach { File(dir, "opus/$id").apply { mkdirs() }.resolve(it).writeText("x") }

    /** No list ships inside the app: searching until the folder is read, failed when it can't be; a model already here goes on with neither. */
    @Test fun noListUntilTheFolderIsRead() = runBlocking {
        fun opus() = OpusMt(File(dir, "opus"), OkHttpClient(), side, ModelLibrary(File(dir, "opus/models.json"), "$base/list", "$base/raw/"))
        folder["he2.json"] = model("he2", recommended = true, name = "Dracula")
        val first = opus()
        assertEquals(OpusMt.Listing.Searching, first.listing.value); assertEquals(emptyList<ModelCard>(), first.cards.value)
        first.refresh(0); assertEquals(OpusMt.Listing.Ready, first.listing.value)
        first.install("he2")
        // The kept list gone, and the folder can't be read now
        File(dir, "opus/models.json").delete(); folder.clear()
        val o = opus()
        assertEquals(OpusMt.Listing.Searching, o.listing.value)
        assertTrue(runCatching { o.refresh(0) }.isFailure)
        assertEquals(OpusMt.Listing.Failed, o.listing.value)
        assertEquals(listOf("he2"), o.installed("he")); assertEquals("he2", o.model("he"))
        assertEquals("Dracula", o.card("he2")?.name); assertTrue(o.size("he2") > 0)
        assertTrue(o.ready("he2")); assertTrue(o.supports("he"))
        // Back: the list again
        folder["he2.json"] = model("he2", recommended = true, name = "Dracula")
        o.refresh(0); assertEquals(OpusMt.Listing.Ready, o.listing.value); assertEquals(listOf("he2"), o.offered("he"))
    }

    @Test fun nothingOnTheDeviceChangesByItself() = runBlocking {
        installed("he")
        folder["he.json"] = model("he"); folder["he2.json"] = model("he2", recommended = true)
        val tr = device(); tr.opus.refresh(0)
        assertEquals(listOf("he2", "he"), tr.models(listOf("he")))
        assertEquals(listOf("he"), tr.opus.installed()); assertEquals("he", tr.opus.model("he"))
        // Its card gone too
        folder.remove("he.json"); tr.opus.refresh(0)
        assertEquals(listOf("he2", "he"), tr.models(listOf("he")))
        assertTrue(tr.ready("he")); assertEquals("OpusSubPilot", tr.creditName("he"))
    }

    @Test fun onlyTheSubtitleLanguagesAreOffered() = runBlocking {
        installed("fr")
        for (id in listOf("he", "es", "fr", "fr2")) folder["$id.json"] = model(id)
        val tr = device(); tr.opus.refresh(0)
        assertEquals(listOf("he", "fr"), tr.models(listOf("he", "en")).sortedBy { it != "he" })
        assertEquals(setOf("he", "es", "fr"), tr.models(listOf("es", "he")).toSet())
        assertEquals(listOf("fr"), tr.models(listOf("en")))
        tr.delete("fr"); assertEquals(emptyList<String>(), tr.models(listOf("en")))
    }

    /** A model on trial, its card and files put on the device by hand: offered last, never the default, and there to come back to. */
    @Test fun oneOfItsOwn() = runBlocking {
        folder["he2.json"] = model("he2", recommended = true, name = "Dracula")
        File(side, "he3-try.json").writeText(model("he3-try", name = "Nemo", tagger = "tags-try").replace("\"lang\":\"he3-try\",\"version\":1", "\"lang\":\"he\",\"version\":3"))
        File(side, "odd.json").writeText("{")
        val own = OpusMt.ownCards(side); assertEquals(listOf("he3-try"), own.map { it.id })
        val tr = MachineTranslator(OpusMt(File(dir, "opus"), OkHttpClient(), side, ModelLibrary(File(dir, "opus/models.json"), "$base/list", "$base/raw/"), own))
        tr.opus.refresh(0)
        assertEquals(listOf("he2", "he3-try"), tr.models(listOf("he"))); assertEquals("he2", tr.opus.model("he")); assertNull(tr.opus.tagModels("he"))
        repeat(2) {
            // Its translator stays in the side folder to come back to; the tag models are too big to keep twice
            files("tags-try", ModelCard.TAG_FILES, true); tr.opus.install("he3-try")
            assertFalse(File(side, "tags-try-tag.ort").exists()); assertTrue(File(side, "he3-try-src.vocab").exists())
            assertEquals(listOf("he3-try"), tr.opus.installed("he")); assertEquals("tags-try", tr.opus.tagModels("he")?.name); assertEquals("OpusSubPilot Nemo", tr.creditName("he"))
            model("he2"); tr.opus.install("he2")
            assertEquals(listOf("he2"), tr.opus.installed("he")); assertNull(tr.opus.tagModels("he")); assertEquals("OpusSubPilot Dracula", tr.creditName("he"))
        }
    }

    /** Two models that share a tag step: one copy, there as long as one of them is. */
    @Test fun theTagModelsComeWithTheirTranslators() = runBlocking {
        folder["he3.json"] = model("he3", name = "Nemo", tagger = "tags1"); folder["es3.json"] = model("es3", name = "Nemo", tagger = "tags1")
        val tr = device(); tr.opus.refresh(0)
        val both = tr.opus.toDownload("he3")
        tr.opus.install("he3"); assertTrue(tr.ready("he")); assertEquals(0, tr.opus.toDownload("he3"))
        val tags = File(dir, "opus/_tags/tags1"); assertEquals(ModelCard.TAG_FILES.toSet(), tags.list()!!.toSet())
        assertTrue("less for the second", tr.opus.toDownload("es3") < both)
        tr.opus.install("es3"); assertEquals(listOf("es3", "he3"), tr.opus.installed())
        // No longer on offer: its name and its tag step are kept beside it, also in another run of the app
        folder.remove("he3.json"); folder["he.json"] = model("he"); tr.opus.refresh(0)
        for (t in listOf(tr, device())) { assertTrue(t.ready("he")); assertEquals("OpusSubPilot Nemo", t.creditName("he")); assertEquals(tags, t.opus.tagModels("he")) }
        tr.delete("he3"); assertTrue(tags.exists()); assertTrue(tr.ready("es"))
        tr.delete("es3"); assertFalse(tags.exists())
    }

    /** Loki's encoder and vocabularies are Odin's: a file another model here has, as its card says, is copied from it and not downloaded
     * again; one that is not as its card says is downloaded. */
    @Test fun aFileAnotherModelHasIsCopied() = runBlocking {
        folder["he5.json"] = model("he5", name = "Odin", tagger = "tags4")
        val tr = device(); tr.opus.refresh(0); tr.opus.install("he5")
        fun sha(t: String) = MessageDigest.getInstance("SHA-256").digest(t.toByteArray()).joinToString("") { "%02x".format(it) }
        val mine = listOf("decoder_model_merged.ort", ModelCard.ADAPTER)
        fun loki() = (ModelCard.FILES + ModelCard.ADAPTER).joinToString(",") { n ->
            val text = if (n in mine) "he6 $n" else "he5 $n"
            if (n in mine) File(side, "he6-$n").writeText(text)
            """"$n":{"size":${text.length},"sha256":"${sha(text)}"}"""
        }
        folder["he6.json"] = """{"id":"he6","lang":"he","version":6,"name":"Loki","engine":5,"release":"r","steps":["translate","tags","lora"],""" +
            """"tagger":{"id":"tags4","release":"t","files":{${files("tags4", ModelCard.TAG_FILES, true)}}},"lora":{"from":0.2},"files":{${loki()}}}"""
        // Odin no longer offered: its card on the device is enough to find its files
        folder.remove("he5.json")
        tr.opus.refresh(0)
        assertEquals(listOf("he6"), tr.opus.offered("he"))
        assertEquals("only its own files", mine.sumOf { "he6 $it".length }.toLong(), tr.opus.toDownload("he6"))
        val whole = (ModelCard.FILES + ModelCard.ADAPTER).sumOf { n -> (if (n in mine) "he6 $n" else "he5 $n").length.toLong() } +
            ModelCard.TAG_FILES.sumOf { n -> tr.opus.cards.value.first { it.id == "he6" }.tagger!!.files.getValue(n).size }
        assertEquals("the list shows the whole model, not what comes down", whole, tr.opus.size("he6"))
        tr.opus.install("he6")
        assertEquals("he6", tr.opus.model("he")); assertTrue(tr.ready("he")); assertEquals(listOf("he6"), tr.opus.installed("he"))
        assertEquals("he5 encoder_model.ort", File(dir, "opus/he6/encoder_model.ort").readText())
        // Odin left once Loki was there. Again with Odin's encoder damaged, same size: the download brings Loki's
        tr.delete("he6"); folder["he5.json"] = model("he5", name = "Odin", tagger = "tags4"); tr.opus.refresh(0); tr.opus.install("he5")
        File(dir, "opus/he5/encoder_model.ort").writeText("he5 encoder_model.orx")
        loki(); File(side, "he6-encoder_model.ort").writeText("he5 encoder_model.ort")
        tr.opus.install("he6")
        assertEquals("he5 encoder_model.ort", File(dir, "opus/he6/encoder_model.ort").readText()); assertFalse(File(side, "he6-encoder_model.ort").exists())
    }

    /** An older app put back over a newer one's files (Windows): it translates with the model that is there, without the tag step it can't read. */
    @Test fun aTagStepOfANewerApp() = runBlocking {
        folder["he3.json"] = model("he3", name = "Nemo", tagger = "tags1")
        device().run { opus.refresh(0); opus.install("he3"); assertEquals("tags1", opus.tagModels("he")?.name) }
        File(dir, "opus/he3/card.json").run { writeText(readText().replace("\"engine\":1", "\"engine\":${ModelLibrary.ENGINE + 1}")) }
        val old = device(); assertTrue(old.ready("he")); assertNull(old.opus.tagModels("he")); assertNull(old.opus.tagger("he")); assertEquals("OpusSubPilot Nemo", old.creditName("he"))
    }

    /** Half of it is no model: the one that was there goes on, and the next try brings only what is missing. */
    @Test fun aTagStepThatDidNotCome() = runBlocking {
        installed("he")
        folder["he.json"] = model("he"); folder["he3.json"] = model("he3", name = "Nemo", tagger = "tags1")
        File(side, "tags1-mlm.ort").writeText("damaged")
        val tr = device(); tr.opus.refresh(0)
        assertTrue(runCatching { tr.opus.install("he3") }.isFailure)
        for (t in listOf(tr, device())) { assertFalse(t.opus.ready("he3")); assertEquals("he", t.opus.model("he")); assertEquals(listOf("he"), t.opus.installed()) }
        assertEquals(emptyList<String>(), File(dir, "opus").walk().filter { it.name.endsWith(".part") }.map { it.name }.toList())
        files("tags1", listOf("mlm.ort", "bpe.txt", "names.txt", "words.txt"), true)
        tr.opus.install("he3"); assertEquals(listOf("he3"), tr.opus.installed())
    }

    /** Which translation is better, by the names in their credits. */
    @Test fun strengthByTheCredit() = runBlocking {
        installed("he2")
        folder["he.json"] = model("he", name = "Alice"); folder["he2.json"] = model("he2", name = "Dracula"); folder["he3.json"] = model("he3", name = "Nemo")
        folder["he4.json"] = model("he4", name = "Mini").replace("\"version\":4", "\"version\":4,\"strength\":1")
        val tr = device(); tr.opus.refresh(0)
        fun s(by: String) = tr.strength("OpusSubPilot$by", "he")
        assertEquals(listOf(1, 1, 2, 2, 3, 1, 7), listOf("", " Alice", " 2", " Dracula", " Nemo", " Mini", " 7").map { s(it) })
        assertEquals("made by a model this app never heard of", Int.MAX_VALUE, s(" Zeus"))
        assertTrue(tr.betterThan("OpusSubPilot", "he"))
        for (by in listOf(" Dracula", " 2", " Nemo", " Zeus")) assertFalse(by, tr.betterThan("OpusSubPilot$by", "he"))
        tr.delete("he2"); assertFalse("no model here", tr.betterThan("OpusSubPilot", "he"))
    }

    @Test fun aDeviceWithNoneGetsTheRecommendedOne() = runBlocking {
        folder["he.json"] = model("he"); folder["he2.json"] = model("he2", recommended = true); folder["he3.json"] = model("he3")
        val tr = device(); tr.opus.refresh(0)
        assertFalse(tr.ready("he")); tr.download("he")
        assertEquals(listOf("he2"), tr.opus.installed()); assertEquals("OpusSubPilot 2", tr.creditName("he"))
    }

    @Test fun anOlderVersionCanBeChosenAndStays() = runBlocking {
        installed("he2")
        folder["he.json"] = model("he"); folder["he2.json"] = model("he2", recommended = true)
        val tr = device(); tr.opus.refresh(0)
        tr.opus.install("he")
        assertEquals(listOf("he"), tr.opus.installed())
        tr.opus.refresh(0); assertEquals("he", tr.opus.model("he"))
    }

    /** Both on the device (an older app left them): the ticked one translates, not the recommended one. */
    @Test fun theTickedOneOfTwoTranslates() = runBlocking {
        installed("he"); installed("he2")
        folder["he.json"] = model("he"); folder["he2.json"] = model("he2", recommended = true)
        val tr = device(); tr.opus.refresh(0)
        assertEquals("he2", tr.opus.model("he"))
        tr.opus.choose("he"); assertEquals("he", device().opus.model("he"))
        // Its download fails: what is there stays, and translates
        tr.delete("he"); File(side, "he-src.vocab").writeText("damaged")
        assertTrue(runCatching { tr.opus.install("he") }.isFailure)
        assertEquals(listOf("he2"), tr.opus.installed()); assertEquals("he2", tr.opus.model("he"))
    }

    @Test fun theModelsNameIsInTheCredit() = runBlocking {
        installed("he2")
        folder["he2.json"] = model("he2", name = "Dracula"); folder["he.json"] = model("he", name = "<b>")
        val tr = device(); tr.opus.refresh(0)
        assertEquals("OpusSubPilot Dracula", tr.creditName("he"))
        assertEquals("an odd name is not shown", null, tr.opus.name("he"))
    }

    @Test fun aDamagedDownloadIsNoModel() = runBlocking {
        installed("he")
        folder["he2.json"] = model("he2", good = false)
        val tr = device(); tr.opus.refresh(0)
        assertTrue(runCatching { tr.opus.download("he2") }.isFailure)
        assertEquals(listOf("he"), tr.opus.installed())
    }

    @Test fun aNewLanguageComesFromTheList() = runBlocking {
        folder["it.json"] = model("it")
        val tr = device(); assertFalse(tr.supports("it"))
        tr.opus.refresh(0); assertTrue(tr.supports("it")); assertFalse(tr.ready("it"))
    }
}
