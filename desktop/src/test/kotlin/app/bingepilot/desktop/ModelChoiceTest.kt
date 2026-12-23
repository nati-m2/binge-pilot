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
    private fun model(id: String, good: Boolean = true, recommended: Boolean = false, name: String? = null): String {
        val (lang, version) = ModelCard.named(id)
        return """{"id":"$id","lang":"$lang","version":$version,${name?.let { "\"name\":\"$it\"," } ?: ""}"engine":1,"release":"r","recommended":$recommended,"files":{""" + ModelCard.FILES.joinToString(",") { n ->
            val text = "$id $n"
            File(side, "$id-$n").writeText(if (good) text else "damaged")
            val sha = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
            """"$n":{"size":${text.length},"sha256":"$sha"}"""
        } + "}}"
    }

    /** A model an older app version downloaded. */
    private fun installed(id: String) = ModelCard.FILES.forEach { File(dir, "opus/$id").apply { mkdirs() }.resolve(it).writeText("x") }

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
