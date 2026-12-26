package app.bingepilot.core

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SubTriesTest {
    private val dir = Files.createTempDirectory("tries").toFile()
    @Before fun start() = SubTries.start(dir)
    @After fun clean() { SubTries.clear(); dir.deleteRecursively() }

    private fun episode(folder: String = "The Lantern Diaries", guid: String? = "plex://episode/65f0") = Item("7", ItemType.Episode, "The Old Lighthouse",
        externalId = guid, showTitle = "The Lantern Diaries", showId = "3", parentIndex = 2, index = 9,
        versions = listOf(MediaVersion("v", file = "/data/$folder/Season 02/x - S02E09.mkv")))
    private fun result(name: String, listed: Boolean? = null) = SubtitleResult(name, name, "en", listed = listed)

    @Test fun aSearchByWordsShowsWhyAnotherShowCame(): Unit = runBlocking {
        val m = episode()
        SubTries.search(m, "en", "Plex") { how ->
            how("with no IMDb id for it on the server, so Plex can only search by words")
            listOf(result("Vampire Diaries - 209 - Katerina"), result("The.Lantern.Diaries.S02E09.1080p.WEB"), result("The.Lantern.Diaries.S02E08.1080p.WEB"))
        }
        val t = SubTries.text()
        assertTrue(t, "The Lantern Diaries · S2E9 · The Old Lighthouse\n  id on the server: plex episode/65f0\n  compared with: The Lantern Diaries · S2E9\n" in t)
        assertTrue(t, "search en at Plex, with no IMDb id for it on the server, so Plex can only search by words: 3 results, 1 of another title\n" in t)
        val lines = t.lines().map { it.trim() }
        assertTrue(t, lines.any { Regex("""ours · \d+%: The\.Lantern\.Diaries\.S02E09\.1080p\.WEB""").matches(it) })
        assertTrue(t, lines.any { Regex("""another episode · \d+%: The\.Lantern\.Diaries\.S02E08\.1080p\.WEB""").matches(it) })
        assertTrue(t, "hidden, another title: Vampire Diaries - 209 - Katerina" in lines)
        // Nothing of it is taken for an address or a secret
        assertEquals(t, BugReport.scrub(t))
    }

    @Test fun theSameResultsAreListedOnce(): Unit = runBlocking {
        repeat(3) { SubTries.search(episode(), "en", "Plex") { how -> how("IMDb id tt1"); listOf(result("The.Lantern.Diaries.S02E09.WEB", true)) } }
        val t = SubTries.text()
        assertEquals(t, 1, Regex("The\\.Lantern\\.Diaries\\.S02E09").findAll(t).count())
        assertEquals(t, 2, Regex("search en at Plex, IMDb id tt1: 1 result, 0 of another title \\(the same as before\\)").findAll(t).count())
        assertTrue(t, "under the id: The.Lantern" in t)
    }

    @Test fun aFailureIsNotedAndGoesOn(): Unit = runBlocking {
        val m = episode()
        val e = runCatching { SubTries.search(m, "he", "Plex") { throw java.io.IOException("HTTP 500\nbody") } }.exceptionOrNull()
        assertEquals("HTTP 500\nbody", e?.message)
        assertEquals(null, SubTries.download(m, result("A.Name")) { null })
        assertTrue(runCatching { SubTries.download(m, result("B.Name")) { error("gone") } }.isFailure)
        val t = SubTries.text()
        assertTrue(t, "search he at Plex: failed, HTTP 500 body" in t)
        assertTrue(t, "download A.Name: nothing came" in t); assertTrue(t, "download B.Name: failed, gone" in t)
    }

    /** The file's folder may be a person's name; its path is never told. */
    @Test fun aFolderOfAnotherNameIsLeftOut() {
        SubTries.note(episode(folder = "Dana Cohen", guid = "local://7"), "x")
        val t = SubTries.text()
        assertFalse(t, "Dana" in t || "/data" in t || ".mkv" in t)
        assertTrue(t, "compared with: The Lantern Diaries, the file's folder (another name, left out) · S2E9" in t)
        assertTrue(t, "local 7 (not matched to any title)" in t)
    }

    @Test fun keptUntilSentAndNoMoreThanTheLastTen() {
        assertEquals("None since the last report.", SubTries.text())
        (1..12).forEach { SubTries.note(Item("$it", ItemType.Movie, "Film number $it", year = 2000 + it), "first\nsecond\tpart") }
        SubTries.note(Item("5", ItemType.Movie, "Film number 5", year = 2005), "again")
        val t = SubTries.text()
        SubTries.start(dir)
        assertEquals("read back from the file", t, SubTries.text())
        val titles = t.lines().filter { it.startsWith("Film") }
        assertEquals(10, titles.size); assertEquals("Film number 5 (2005)", titles[0]); assertEquals("Film number 12 (2012)", titles[1]); assertEquals("Film number 3 (2003)", titles.last())
        assertTrue(t, "first\n      second part" in t)
        SubTries.clear()
        assertEquals("None since the last report.", SubTries.text()); assertEquals(0, dir.list()!!.size)
    }

    @Test fun oneTitleKeepsItsLastNotes() {
        val m = episode()
        (1..60).forEach { SubTries.note(m, "note $it.") }
        val t = SubTries.text()
        assertFalse(t, "note 20." in t); assertTrue(t, "note 21." in t); assertTrue(t, "note 60." in t)
        assertTrue(File(dir, "subtitle-tries.tsv").length() < 5_000)
    }
}
