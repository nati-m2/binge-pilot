package app.bingepilot.desktop

import app.bingepilot.core.*
import app.bingepilot.data.LocalStore
import app.bingepilot.data.MachineTranslator
import app.bingepilot.data.OpusMt
import app.bingepilot.player.SubPilot
import app.bingepilot.player.SubPilot.Outcome
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The SubPilot chain against a made-up server: no player, no window, no audio
 * referee. Downloads replace each other, as on Plex; every call is recorded.
 */
class SubPilotTest {
    private val dir = Files.createTempDirectory("bp-pilot-test").toFile()
        .also { seedModels(File(it, "opus")) } // the repo's cards, as a device keeps them
    @After fun clean() { dir.deleteRecursively() }

    /** Line times of one cut of the film; another [seed] is another film. */
    private fun times(seed: Long) = java.util.Random(seed).let { r ->
        generateSequence(5_000L) { it + 2500 + r.nextInt(6000) }.take(300).map { it..it + 1200 + r.nextInt(1200) }.toList()
    }
    private val film = times(7)
    private val other = times(99)
    private fun shifted(ms: Long) = film.map { it.first + ms..it.last + ms }

    private val show = "The Quiet Harbor"
    private fun name(release: String) = "The.Quiet.Harbor.S01E03.$release"

    private inner class Server(val inFile: List<LongRange>? = null) : MediaServer {
        override val id = "s"; override val name = "Test"; override val kind = ServerKind.Plex
        override val features = Features(subtitleSearch = true, subtitleUpload = true)
        override val personalList: PersonalList? = null
        val calls = mutableListOf<String>()
        /** Results by language, with the times of the file each one downloads. */
        val online = mutableListOf<Pair<SubtitleResult, List<LongRange>>>()
        /** The one download the server holds, selected. */
        var download: Track? = null
        private val files = mutableMapOf<String, File>()
        /** Subtitles put there by this app ([put]) or beside the video; a shared server lets nobody add one. */
        val placed = mutableListOf<Track>()
        var locked = false
        private var puts = 0
        fun put(name: String, text: String, lang: String = "he", selected: Boolean = true): Track {
            if (selected) placed.replaceAll { it.copy(selected = false) }
            val id = "u${puts++}"
            files[id] = File(dir, "$id.srt").apply { writeText(text) }
            return Track(id, TrackType.Subtitle, "srt", lang, lang, title = name, selected = selected, external = true).also { placed += it }
        }
        fun textOf(t: Track) = files.getValue(t.id).readText()
        override suspend fun uploadSubtitle(item: Item, name: String, language: String, srt: String): Boolean {
            calls += "upload $name"
            if (locked) throw java.io.IOException("403")
            put(name, srt, language); return true
        }

        fun add(lang: String, id: String, name: String, times: List<LongRange>, hash: Boolean = false, listed: Boolean? = null) {
            online += SubtitleResult(id, name, lang, sourceKey = id, perfectMatch = hash, listed = listed) to times
        }

        /** The user's download before the run, selected. */
        fun holds(id: String, lang: String) {
            download = Track(id, TrackType.Subtitle, "srt", lang, lang, selected = true, external = true, temporary = true, sourceKey = id)
        }

        private val ref = Track("in", TrackType.Subtitle, "srt", "English", "eng", streamIndex = 2)
        private val audio = Track("a", TrackType.Audio, "aac", "Japanese", "jpn", selected = true, streamIndex = 1)
        fun item() = Item("e3", ItemType.Episode, "The Third", showTitle = show, showId = "sh", parentIndex = 1, index = 3,
            durationMs = 1_400_000, versions = listOf(MediaVersion("v", "ref", 1_400_000, container = "mkv",
                file = "/tv/$show/Season 01/$show - S01E03.mkv", tracks = listOfNotNull(audio, ref.takeIf { inFile != null }, download) + placed +
                    inside.keys.mapIndexed { i, id -> Track(id, TrackType.Subtitle, "srt", "English", "eng", streamIndex = 5 + i) })))

        override suspend fun item(id: String) = item()
        override suspend fun searchSubtitles(item: Item, language: String) =
            online.filter { it.first.languageCode == language }.map { it.first }.also { calls += "search $language" }
        /** OpenSubtitles' daily limit spent: every download fails. */
        var refuse = false

        override suspend fun downloadSubtitle(item: Item, result: SubtitleResult): Track? {
            calls += "download ${result.id}"
            if (refuse) return null
            val times = online.first { it.first.id == result.id }.second
            files[result.id] = File(dir, "${result.id}.srt").apply {
                writeText(SubText.toSrt(times.mapIndexed { i, t -> SubText.Cue(t.first, t.last, "line $i") }))
            }
            return Track(result.id, TrackType.Subtitle, "srt", result.languageCode, result.languageCode, selected = true,
                external = true, temporary = true, sourceKey = result.sourceKey).also { download = it }
        }
        override suspend fun removeSubtitle(item: Item, track: Track): Boolean {
            calls += "remove ${track.title ?: track.id}"
            if (!placed.removeAll { it.id == track.id }) download = null
            return true
        }
        override fun subtitleUrl(track: Track) = files[track.id]?.toURI()?.toString()
        /** English inside the file by track id: line count, and how many reads fail before one works. */
        val inside = linkedMapOf<String, Int>()
        var failReads = 0
        var noIndex = false
        override suspend fun subtitleTimes(version: MediaVersion, track: Track) =
            inside[track.id]?.let { if (noIndex) null else film.take(it) } ?: inFile.takeIf { track.id == "in" }
        override suspend fun subtitleText(version: MediaVersion, track: Track): String? {
            val n = inside[track.id] ?: return null
            calls += "read ${track.id}"
            if (failReads-- > 0) return null
            return SubText.toSrt(film.take(n).mapIndexed { i, t -> SubText.Cue(t.first, t.last, "line $i") })
        }
        override suspend fun rememberSubtitle(version: MediaVersion, track: Track?) { calls += "remember ${track?.id}" }

        override suspend fun libraries() = emptyList<Library>()
        override suspend fun browse(library: Library, start: Int, size: Int, sort: SortBy, filter: Filter) = Page(emptyList<Item>(), 0)
        override suspend fun genres(library: Library) = emptyList<Tag>()
        override suspend fun continueWatching(limit: Int) = emptyList<Item>()
        override suspend fun recentlyAdded(library: Library, limit: Int) = emptyList<Item>()
        override suspend fun children(id: String) = emptyList<Item>()
        override suspend fun episodes(showId: String) = emptyList<Item>()
        override suspend fun setWatched(id: String, watched: Boolean) {}
        override suspend fun refresh(id: String) {}
        override suspend fun delete(id: String) {}
        override suspend fun rememberAudio(version: MediaVersion, track: Track) {}
        override fun imageUrl(ref: String?, width: Int, height: Int, blur: Int): String? = null
        override fun themeUrl(item: Item): String? = null
        override suspend fun stream(item: Item, request: StreamRequest) = StreamSource("x")
        override suspend fun stopStream(session: String) {}
        override suspend fun report(item: Item, state: PlayState, positionMs: Long, durationMs: Long) {}
    }

    private fun pilot(s: Server) = SubPilot(s, LocalStore(File(dir, "files"), File(dir, "cache")) { 50 },
        MachineTranslator(OpusMt(File(dir, "opus"), OkHttpClient())))

    // ---- Our translations on the server ----

    private val store by lazy { LocalStore(File(dir, "files"), File(dir, "cache")) { 50 } }
    private var uploads = true
    private var painting = false
    private fun uploading(s: Server) = SubPilot(s, store, MachineTranslator(OpusMt(File(dir, "opus"), OkHttpClient())).also { it.paint = { painting } }, upload = { uploads })
    /** A model on this device, by its files alone: it is there, but can't run. */
    private fun model(id: String) = app.bingepilot.core.ModelCard.FILES.forEach { File(dir, "opus/$id").apply { mkdirs() }.resolve(it).writeText("x") }
    /** The same for its tag step. */
    private fun tags(id: String) {
        // One no longer offered (Van Helsing) from the test's own copy of its card
        val card = File("../models/library/$id.json").takeIf { it.exists() }?.readText() ?: javaClass.getResource("/cards/$id.json")!!.readText()
        File(dir, "opus/$id/card.json").writeText(card)
        val t = app.bingepilot.core.ModelCard.of(kotlinx.serialization.json.Json.parseToJsonElement(card))!!.tagger!!
        t.files.keys.forEach { File(dir, "opus/_tags/${t.id}").apply { mkdirs() }.resolve(it).writeText("x") }
    }
    private fun srt(by: String, text: String = "שורה") = SubText.toSrt(SubText.withCredit(film.map { SubText.Cue(it.first, it.last, text) }, "he", by))
    /** A translation kept on this device. */
    private fun keep(by: String, checked: Boolean = true, text: String = "שורה", marks: String = if (checked) "" else "\tunchecked") =
        store.write("mt", "e3-he", "English\t${System.currentTimeMillis()}$marks\n" + srt(by, text))
    /** The title a translation of the test's episode gets on the server. */
    private fun up(by: String) = "$show S01E03 - $by"
    private fun titles(s: Server) = s.placed.map { it.title }

    @Test fun aTranslationGoesUpOnceInPlaceOfAWeakerOne() {
        val s = Server(); val p = uploading(s); val m = s.item()
        s.put("OpusSubPilot Alice", srt("OpusSubPilot Alice")); s.put("A file of the user's", srt("x"), selected = false); s.put("OpusSubPilot Alice", srt("OpusSubPilot Alice"), "es")
        keep("OpusSubPilot Dracula", text = "חדש")
        runBlocking { p.publish(m, "he") }
        assertEquals("the weaker one goes, nothing else", listOf("A file of the user's", "OpusSubPilot Alice", up("OpusSubPilot Dracula")), titles(s))
        assertTrue(s.placed.last().selected); assertEquals(srt("OpusSubPilot Dracula", "חדש"), s.textOf(s.placed.last()))
        // Deleted there by the user: it does not come back
        s.placed.removeAt(2); s.calls.clear()
        runBlocking { p.publish(m, "he") }
        assertEquals(emptyList<String>(), s.calls)
        // Made again (of other English): its equal is replaced
        s.put("OpusSubPilot Dracula", srt("OpusSubPilot Dracula", "ישן"))
        runBlocking { p.publish(m, "he", made = true) }
        assertEquals(listOf("A file of the user's", "OpusSubPilot Alice", up("OpusSubPilot Dracula")), titles(s)); assertTrue("חדש" in s.textOf(s.placed.last()))
    }

    /** Only a line that is not what the translator wrote alone has a colour: the show's own words, over them the tags, over those the LoRA step. */
    @Test fun onlyWhatChangedHasAColour() {
        fun cues(vararg t: String) = t.mapIndexed { i, x -> SubText.Cue(i * 1000L, i * 1000L + 900, x) }
        val alone = cues("אני עייף", "אתה בא?", "ריר, אתה בא?", "ריר", "שלום"); val named = cues("אני עייף", "אתה בא?", "סליים, אתה בא?", "סליים", "שלום")
        val out = cues("אני עייפה", "אתה בא?", "סליים, את באה?", "סליים", "שלום"); val tagged = cues("אני עייפה", "אתה בא?", "סליים, את באה?", "סליים", "שלום")
        val tr = MachineTranslator(OpusMt(File(dir, "opus"), OkHttpClient()))
        assertEquals(out, tr.painted(out, tagged, named, alone))
        tr.paint = { true }
        assertEquals(cues("<font color=\"#8CF0A0\">אני עייפה</font>", "אתה בא?", "<font color=\"#8CF0A0\">סליים, את באה?</font>", "<font color=\"#7FC4FF\">סליים</font>", "שלום"),
            tr.painted(out, tagged, named, alone))
        assertEquals(alone, tr.painted(alone, alone, alone, alone))
        // A line the LoRA step changed has its own colour
        val lora = cues("אני עייפה", "באת?", "סליים, את באה?", "סליים", "שלום")
        assertEquals("<font color=\"#7FD8FF\">באת?</font>", tr.painted(lora, tagged, named, alone)[1].text)
    }

    /** The colours of the changed lines (the developer tools): one kept with them is shown so only while they are on, and sent without. */
    @Test fun coloursOfTheTagsStayBehind() {
        assertFalse("off unless asked for", MachineTranslator(OpusMt(File(dir, "opus"), OkHttpClient())).paint())
        val own = "<font color=\"#112233\">שלט</font>"
        val plain = srt("OpusSubPilot Dracula", "היא $own\nאמרה")
        // Those of older debug builds too
        for (c in MachineTranslator.Change.entries.map { it.colour } + "#FF9AD5") {
            uploads = true; painting = false
            val s = Server(); val p = uploading(s); val m = s.item(); val coloured = "<font color=\"$c\">היא $own\nאמרה</font>"
            keep("OpusSubPilot Dracula", text = coloured)
            assertEquals(plain, p.savedMachine(m, "he")!!.srt)
            painting = true
            assertEquals(srt("OpusSubPilot Dracula", coloured), p.savedMachine(m, "he")!!.srt)
            runBlocking { p.publish(m, "he", made = true) }
            assertEquals(plain, s.textOf(s.placed.last()))
        }
    }

    /** With the colours on, one kept without them is made again, once; not in place of a stronger model's, nor by one that tags nothing. */
    @Test fun colouredWhenAskedFor() {
        val s = Server(); val p = uploading(s); val m = s.item()
        model("he4"); tags("he4")
        keep("OpusSubPilot Van Helsing"); assertNull(p.weaker(m, "he"))
        painting = true
        assertNotNull(p.weaker(m, "he"))
        // Made with them, also where nothing changed and there is no colour to see
        keep("OpusSubPilot Van Helsing", marks = "\t\tpainted"); assertNull(p.weaker(m, "he")); assertTrue(p.savedMachine(m, "he")!!.checked)
        keep("OpusSubPilot Van Helsing", marks = "\tunchecked\tpainted"); assertNull(p.weaker(m, "he")); assertFalse(p.savedMachine(m, "he")!!.checked)
        keep("OpusSubPilot Odin"); assertNull("another device's, by a stronger model", p.weaker(m, "he"))
        keep("OpusSubPilot Zeus"); assertNull(p.weaker(m, "he"))
        File(dir, "opus/he4").deleteRecursively(); model("he2")
        keep("OpusSubPilot Dracula"); assertNull(p.weaker(m, "he"))
    }

    /** On this device the file says what it is, in place of the bare id of older versions; the id still finds it. */
    @Test fun theKeptFileSaysWhatItIs() {
        val s = Server(); val p = uploading(s); val m = s.item(); val mt = File(dir, "files/store/mt")
        keep("OpusSubPilot Alice"); assertEquals(listOf("e3-he.txt"), mt.list()!!.toList())
        assertEquals("OpusSubPilot Alice", p.savedMachine(m, "he")!!.by)
        assertEquals(listOf(up("OpusSubPilot Alice") + ".e3-he.txt"), mt.list()!!.toList())
        assertTrue(p.hasLocal(m)); assertNull("another language", p.savedMachine(m, "es"))
        // One by another model, from the server: one file still
        s.put("OpusSubPilot Dracula", srt("OpusSubPilot Dracula", "טוב"))
        assertTrue(runBlocking { p.takeUpload(s.item(), s.item().version!!, "he") })
        assertEquals(listOf(up("OpusSubPilot Dracula") + ".e3-he.txt"), mt.list()!!.toList())
        // Its id alone is another item's
        assertNull(p.savedMachine(m.copy(id = "3"), "he"))
        p.dropMachine(m, "he"); assertEquals(0, mt.list()!!.size); assertFalse(p.hasLocal(m))
    }

    /** Sharing turned off: nothing goes up, and what other devices put there is not seen, even when it is the one selected. */
    @Test fun withSharingOffTheServersTranslationsAreNotThere() {
        val s = Server(); val seen = app.bingepilot.core.NoSharedTranslations(s) { !uploads }
        val p = SubPilot(seen, store, MachineTranslator(OpusMt(File(dir, "opus"), OkHttpClient())), upload = { uploads })
        fun item() = runBlocking { seen.item("e3")!! }
        s.put("A file of the user's", srt("x"), selected = false); s.put("OpusSubPilot Nemo", srt("OpusSubPilot Nemo")); s.put(up("OpusSubPilot Dracula"), srt("OpusSubPilot Dracula"))
        assertTrue(p.hasBetterUpload(item(), item().version!!, "he"))
        uploads = false
        assertEquals(listOf("A file of the user's"), item().version!!.subtitles.filter { it.external }.map { it.title })
        assertTrue(item().version!!.subtitles.none { it.external && it.selected })
        assertFalse(p.hasBetterUpload(item(), item().version!!, "he")); assertFalse(runBlocking { p.takeUpload(item(), item().version!!, "he") })
        keep("OpusSubPilot Zeus"); runBlocking { p.publish(item(), "he", made = true) }
        assertEquals("nothing sent, nothing removed", emptyList<String>(), s.calls); assertEquals(3, s.placed.size)
        uploads = true
        assertEquals(3, item().version!!.subtitles.count { it.external })
    }

    @Test fun whatDoesNotGoUp() {
        val s = Server(); val p = uploading(s); val m = s.item()
        fun left(why: String) = runBlocking { p.publish(m, "he", made = true); assertEquals(why, 0, s.calls.count { it.startsWith("upload") }) }
        left("nothing kept")
        keep("OpusSubPilot Dracula", checked = false); left("its times were not checked")
        keep("OpusSubPilot Alice"); uploads = false; left("turned off"); uploads = true
        s.put("OpusSubPilot Dracula", srt("OpusSubPilot Dracula")); left("a stronger one is there")
        s.placed.clear(); s.put("OpusSubPilot Zeus", srt("OpusSubPilot Zeus")); left("one of a model this app does not know")
        // The user's own choice of what it is made from goes before the model
        p.pickMachine(m, "he"); runBlocking { p.publish(m, "he", made = true) }
        assertEquals(listOf(up("OpusSubPilot Alice")), titles(s))
    }

    @Test fun aServerThatTakesNoneIsAskedAgainNextTime() {
        val s = Server().apply { locked = true }; val p = uploading(s); val m = s.item()
        s.put("OpusSubPilot Alice", srt("OpusSubPilot Alice")); keep("OpusSubPilot Dracula")
        runBlocking { p.publish(m, "he") }
        assertEquals("what was there stays", listOf("OpusSubPilot Alice"), titles(s))
        s.locked = false; runBlocking { p.publish(m, "he") }
        assertEquals(listOf(up("OpusSubPilot Dracula")), titles(s))
    }

    @Test fun aTranslationFromAnotherDeviceIsTaken() {
        val s = Server(); val p = uploading(s)
        fun take() = s.item().let { m -> runBlocking { p.takeUpload(m, m.version!!, "he") } }
        fun has() = s.item().let { m -> p.hasBetterUpload(m, m.version!!, "he") }
        assertFalse(has()); assertFalse(take())
        s.put("A file of the user's", srt("OpusSubPilot Zeus")); s.put("OpusSubPilot Zeus", srt("OpusSubPilot Zeus"), "es"); assertFalse("not ours, or not in Hebrew", has())
        s.put("OpusSubPilot Alice", srt("OpusSubPilot Alice")); s.put("OpusSubPilot Dracula", srt("OpusSubPilot Dracula", "טוב"))
        assertTrue(has()); assertTrue(take())
        val saved = p.savedMachine(s.item(), "he")!!
        assertEquals("OpusSubPilot Dracula", saved.by); assertEquals("", saved.from); assertTrue("טוב" in saved.srt); assertTrue(saved.checked)
        assertFalse("the same one again", has())
        s.calls.clear(); runBlocking { p.publish(s.item(), "he") }; assertEquals("nor does it go back up", emptyList<String>(), s.calls)
        // A better one came there; not over the user's own choice here
        s.put("OpusSubPilot Zeus", srt("OpusSubPilot Zeus")); assertTrue(has())
        p.pickMachine(s.item(), "he"); assertFalse(has())
        p.dropMachine(s.item(), "he"); assertTrue(has())
        // The user took other English to translate from: what was made of the old one does not come back from there
        runBlocking { assertTrue(p.useEnglish(s.item(), s.item().version!!, "other", srt("x"))) }; assertFalse(has())
        s.put("OpusSubPilot Zeus", srt("OpusSubPilot Zeus")); assertTrue("one made since", has())
    }

    /** A kept one by a weaker model than this device's is made again; with no English for it, it is still the answer. */
    @Test fun aWeakerKeptOneIsMadeAgain() {
        model("he2")
        val s = Server(); val p = uploading(s); val m = s.item()
        fun go(human: Boolean) = runBlocking { p.run(m, m.version!!, "he", { st, _, _, _ -> check(st != SubPilot.Stage.Translate) { "translating" } }, human = human) }
        for (by in listOf("OpusSubPilot Dracula", "OpusSubPilot 2", "OpusSubPilot Zeus")) {
            keep(by); assertNull(p.weaker(m, "he"))
            assertEquals(srt(by), (go(human = false) as Outcome.Machine).srt); assertFalse("search en" in s.calls)
        }
        keep("OpusSubPilot Alice"); assertNotNull(p.weaker(m, "he"))
        for (human in listOf(false, true)) {
            s.calls.clear()
            assertEquals(srt("OpusSubPilot Alice"), (go(human) as Outcome.Machine).srt); assertEquals(1, s.calls.count { it == "search en" })
        }
        // English that can be read: on to the translation (the model here can't run)
        s.inside["full"] = 300
        val n = s.item()
        assertTrue(runCatching { runBlocking { p.run(n, n.version!!, "he", { _, _, _, _ -> }, human = false) } }.isFailure)
        assertNotNull("kept until there is a better one", p.savedMachine(n, "he"))
    }

    /** A finished translation goes up as the run ends, after the server is back as it was. */
    @Test fun aRunEndsWithTheUpload() {
        model("he2"); keep("OpusSubPilot Dracula")
        val s = Server(); s.add("he", "h1", name("WEB.NF"), other); s.inside["full"] = 300
        val p = uploading(s); val m = s.item()
        runBlocking { p.run(m, m.version!!, "he", { _, _, _, _ -> }, force = true) }
        assertEquals(listOf(up("OpusSubPilot Dracula")), titles(s)); assertNull(s.download)
        // The episode's reset takes it too
        assertTrue(s.item().version!!.subtitles.filter { SubPilot.added(it) }.single().title == up("OpusSubPilot Dracula"))
        p.forget(m); assertFalse(store.has("mtup", "e3-he"))
    }

    /** One run into Hebrew, without translation unless [mt]; the previews it showed. */
    private fun run(s: Server, mt: Boolean = false, preview: Boolean = true, wrong: Boolean = false): Pair<Outcome, List<String>> {
        val shown = mutableListOf<String>()
        val m = s.item()
        val out = runBlocking {
            pilot(s).run(m, m.version!!, "he", { _, _, _, _ -> }, mt = mt,
                preview = if (preview) { h: Outcome.Human -> shown += h.name } else null, wrong = wrong)
        }
        return out to shown
    }

    @Test fun withAReferenceTheOneThatAlignsIsShiftedAndStays() {
        val s = Server(inFile = film)
        s.add("he", "h1", name("WEB.NF"), other)
        s.add("he", "h2", name("HDTV.KILLERS"), shifted(2000))
        val (out, shown) = run(s)
        out as Outcome.Human
        assertEquals(name("HDTV.KILLERS"), out.name)
        assertTrue(out.checked)
        assertFalse(RefSync.inSync(out.offsets!!))
        // The file had a reference: nothing to preview, and no English
        assertEquals(emptyList<String>(), shown)
        assertFalse("search en" in s.calls)
        assertEquals("h2", s.download?.id)
    }

    @Test fun withAReferenceNoneThatFitsIsNoHuman() {
        val s = Server(inFile = film)
        s.add("he", "h1", name("WEB.NF"), other)
        val (out, _) = run(s)
        assertEquals(Outcome.NoHuman, out)
        // Put back: the try removed, and no "off" saved (nothing was selected)
        assertNull(s.download)
        assertFalse(s.calls.any { it.startsWith("remember") })
    }

    @Test fun aHashMatchEndsTheChainAtOnce() {
        val s = Server()
        s.add("he", "h1", name("WEB.NF"), film, hash = true)
        s.add("en", "e1", name("WEB.NF"), film)
        val (out, shown) = run(s)
        out as Outcome.Human
        assertTrue(out.checked)
        assertEquals(listOf(name("WEB.NF")), shown)
        assertEquals(listOf("search he", "download h1"), s.calls)
    }

    @Test fun theSameTimesAsEnglishConfirmTheShownOne() {
        val s = Server()
        s.add("he", "h1", name("WEB.NF"), film)
        // One English release: not confirmed itself, but it confirms the Hebrew
        s.add("en", "e1", name("WEB.AMZN"), film)
        val (out, shown) = run(s)
        out as Outcome.Human
        assertTrue(out.checked)
        assertEquals(name("WEB.NF"), out.name)
        assertEquals(listOf(name("WEB.NF")), shown)
        // The English replaced it on the server: downloaded again to stay
        assertEquals("h1", s.download?.id)
        assertEquals(listOf("download h1", "download e1", "download h1"), s.calls.filter { it.startsWith("download") })
    }

    @Test fun nothingConfirmsTheSureNameStaysUnchecked() {
        val s = Server()
        s.add("he", "h1", name("WEB.NF"), film)
        s.add("en", "e1", name("WEB.AMZN"), other)
        val (out, shown) = run(s)
        out as Outcome.Human
        assertFalse(out.checked)
        assertNull(out.offsets)
        assertEquals(name("WEB.NF"), out.name)
        assertEquals(listOf(name("WEB.NF")), shown)
        assertEquals("h1", s.download?.id)
    }

    @Test fun anotherHumanReleaseConfirmsTheSecond() {
        val s = Server()
        s.add("he", "h1", name("WEB.NF"), other)
        s.add("he", "h2", name("HDTV.KILLERS"), film)
        s.add("he", "h3", name("BluRay.SPARKS"), film)
        val (out, _) = run(s)
        out as Outcome.Human
        assertTrue(out.checked)
        // h3 agrees with h2 (another release): h3 is the one found agreeing
        assertEquals(name("BluRay.SPARKS"), out.name)
        assertEquals("h3", s.download?.id)
    }

    @Test fun confirmedEnglishIsTheReferenceAndShiftsTheHuman() {
        val s = Server()
        s.add("he", "h1", name("WEB.NF"), other)
        s.add("he", "h2", name("HDTV.KILLERS"), shifted(3000))
        // Two English releases with the same times: confirmed, so the film's times
        s.add("en", "e1", name("WEB.AMZN"), film)
        s.add("en", "e2", name("BluRay.SPARKS"), film)
        val (out, shown) = run(s)
        out as Outcome.Human
        assertEquals(name("HDTV.KILLERS"), out.name)
        assertTrue(out.checked)
        assertFalse(RefSync.inSync(out.offsets!!))
        // The preview was the first sure name, replaced by the outcome
        assertEquals(listOf(name("WEB.NF")), shown)
    }

    @Test fun aNameThatSaysNothingIsNotTakenUnchecked() {
        val s = Server()
        s.add("he", "h1", "hebrew subs", film)
        val (out, shown) = run(s)
        assertEquals(Outcome.NoHuman, out)
        assertEquals(emptyList<String>(), shown)
        assertFalse(s.calls.any { it == "download h1" })
    }

    @Test fun aLowScoreIsNotTriedUnlessAHashMatch() {
        val s = Server(inFile = film)
        // The list knows this episode's files, and this one is not among them
        s.add("he", "h1", "hebrew subs", film, listed = false)
        s.add("he", "h2", name("WEB.NF"), other, listed = true)
        assertEquals(Outcome.NoHuman, run(s).first)
        assertFalse("download h1" in s.calls)
        val t = Server(inFile = film)
        // (uploads tagged with the wrong file are not under the film's id: SubMatchTest.aHashMatchOfAnotherTitle)
        t.add("he", "h1", "hebrew subs", film, hash = true)
        t.add("he", "h2", name("WEB.NF"), other, listed = true)
        assertEquals("hebrew subs", (run(t).first as Outcome.Human).name)
    }

    /** What a run looked for, tried and why it ended goes into the next report ([SubTries]). */
    @Test fun aRunTellsTheReportWhatItDid() {
        SubTries.start(dir)
        try {
            // Its server brings another show for this episode: nothing is tried
            val none = Server(); none.add("en", "e1", "Vampire Diaries - 103 - Friday", film)
            assertEquals(Outcome.NoEnglish, run(none, mt = true).first)
            val a = SubTries.text()
            assertTrue(a, "The Quiet Harbor · S1E3 · The Third" in a)
            assertTrue(a, "SubPilot he: started, a human subtitle first" in a)
            assertTrue(a, "SubPilot he: results in he: 0 of 0 to try" in a)
            assertTrue(a, "SubPilot he: English results: 0 of 1 to try" in a)
            assertTrue(a, a.endsWith("SubPilot he: ended at English: no English to translate from"))
            SubTries.clear()

            val s = Server(inFile = film)
            s.add("he", "h1", name("WEB.NF"), other, listed = true); s.add("he", "h2", name("WEB.AMZN"), film, listed = true)
            assertTrue((run(s).first as Outcome.Human).checked)
            val b = SubTries.text()
            assertTrue(b, "a subtitle in the file gives the film's times" in b)
            assertTrue(b, "results in he: 2 of 2 to try\n" in b)
            assertTrue(b, "ended at Human: human subtitle, times confirmed: ${name("WEB.AMZN")}" in b)
            assertTrue(b, "times do not fit the file: ${name("WEB.NF")}" in b); assertTrue(b, "chosen: ${name("WEB.AMZN")}" in b)
            SubTries.clear()

            // Stopped half way: the end is told all the same
            val m = s.item()
            runCatching { runBlocking { pilot(s).run(m, m.version!!, "he", { st, _, _, _ -> if (st == SubPilot.Stage.Human) throw kotlinx.coroutines.CancellationException("left") }) } }
            assertTrue(SubTries.text(), "ended at Human: stopped from outside" in SubTries.text())
        } finally { SubTries.clear() }
    }

    @Test fun aListWithNoneOfTheResultsDoesNotRuleThemOut() {
        val s = Server(inFile = film)
        s.add("he", "h1", name("HDTV.KILLERS"), film, listed = false)
        assertTrue((run(s).first as Outcome.Human).checked)
    }

    /** English inside the file, found by a run; the English kept from it. */
    private fun insideRun(s: Server): Pair<SubPilot, Item> {
        val m = s.item(); val p = pilot(s)
        // Stopped where the translation model would be downloaded: the English is kept by then
        runCatching { runBlocking { p.run(m, m.version!!, "he", { st, _, _, _ -> check(st != SubPilot.Stage.Model) }, mt = true) } }
        return p to m
    }

    @Test fun theFullEnglishInTheFileIsReadNotAShortOneBeforeIt() {
        val s = Server()
        s.inside["short"] = 40; s.inside["full"] = 300
        val (p, m) = insideRun(s)
        assertEquals(300, p.keptEnglishTimes(m)!!.second.size)
        assertFalse("search en" in s.calls)
    }

    /** Reading one may take the whole file: a failed one is not read again, and of those not in the index only one is. */
    @Test fun englishInTheFileIsNotReadTwice() {
        val s = Server().apply { failReads = 99 }
        s.inside["full"] = 300
        insideRun(s)
        assertEquals(1, s.calls.count { it.startsWith("read") })
        val t = Server().apply { failReads = 99; noIndex = true }
        t.inside["a"] = 300; t.inside["b"] = 300; t.inside["c"] = 300
        insideRun(t)
        assertEquals(1, t.calls.count { it.startsWith("read") })
    }

    @Test fun aKeptDownloadPickedByHandStaysBeforeEnglishInTheFile() {
        val s = Server().apply { failReads = 1 }; s.inside["full"] = 300
        s.add("en", "e1", name("WEB.NF"), film)
        insideRun(s)
        pilot(s).pickKept(s.item())
        assertEquals(name("WEB.NF"), insideRun(s).let { (p, m) -> p.englishName(m) })
        assertEquals(SubPilot.From.Download, pilot(s).let { p -> s.item().let { p.englishFrom(it, it.version!!, name("WEB.NF")) } })
    }

    @Test fun englishInTheFileThatCannotBeReadIsSaid() {
        val s = Server().apply { failReads = 99 }
        s.inside["full"] = 300
        s.add("en", "e1", name("WEB.NF"), film)
        val (p, m) = insideRun(s)
        assertEquals(SubPilot.InsideIssue.Unreadable, p.insideIssue(m, m.version!!))
        assertTrue("download e1" in s.calls)
        assertEquals(SubPilot.InsideIssue.Container, p.insideIssue(m, m.version!!.copy(container = "mp4")))
    }

    @Test fun englishInTheFileChosenByHandReplacesAKeptDownload() {
        val s = Server(); s.inside["full"] = 300
        val p = pilot(s); val m = s.item(); val v = m.version!!
        val text = SubText.toSrt(film.mapIndexed { i, t -> SubText.Cue(t.first, t.last, "line $i") })
        runBlocking { assertTrue(p.useEnglish(m, v, "download", text)) }
        assertEquals("download", p.englishName(m))
        assertEquals(SubPilot.From.Download, p.englishFrom(m, v, "download"))
        assertFalse(p.englishUnverified(m)) // checked by the times of the one inside
        val t = v.subtitles.first { it.id == "full" }
        assertTrue(p.canUseInside(v, t))
        runBlocking { assertTrue(p.useInside(m, v, t)) }
        assertEquals("English", p.englishName(m))
        assertEquals(SubPilot.From.Inside, p.englishFrom(m, v, "English"))
        assertFalse(p.englishUnverified(m))
        assertEquals(listOf("read full"), s.calls)
    }

    @Test fun englishChosenWithNothingToCheckItByIsUnverified() {
        val s = Server(); val p = pilot(s); val m = s.item()
        val text = SubText.toSrt(film.mapIndexed { i, t -> SubText.Cue(t.first, t.last, "line $i") })
        runBlocking { assertTrue(p.useEnglish(m, m.version!!, "download", text)) }
        assertTrue(p.englishUnverified(m))
        assertNull(p.englishShift(m))
    }

    @Test fun theOrderIsHumanThenEnglishInTheFileThenDownloads() {
        val s = Server(); s.inside["full"] = 300
        s.add("he", "h1", name("HDTV.KILLERS"), other)
        s.add("en", "e1", name("WEB.NF"), film)
        val m = s.item(); val v = m.version!!; val p = pilot(s)
        val plan = runBlocking { p.plan(m, v, "he", mt = true) }
        assertEquals(listOf("h1", "e1"), plan.cands.map { it.result.id })
        assertEquals(listOf("full"), plan.ready.map { it.inside?.id })
        assertEquals(listOf(1, 3), plan.cands.indices.map { plan.number(it) })
        // The run: the Hebrew does not fit, the English in the file is taken, nothing in English is downloaded
        val (q, _) = insideRun(s)
        assertEquals("English", q.englishName(m))
        assertEquals(listOf("download h1"), s.calls.filter { it.startsWith("download") })
    }

    @Test fun aDownloadKeptOnItsOwnGivesWayToEnglishInTheFileAHandPickDoesNot() {
        val s = Server().apply { failReads = 1 }; s.inside["full"] = 300
        s.add("en", "e1", name("WEB.NF"), film)
        assertEquals(name("WEB.NF"), insideRun(s).let { (p, m) -> p.englishName(m) })
        // Another session: readable now
        assertEquals("English", insideRun(s).let { (p, m) -> p.englishName(m) })
        val m = s.item(); val p = pilot(s)
        runBlocking { p.useEnglish(m, m.version!!, "mine", SubText.toSrt(film.map { SubText.Cue(it.first, it.last, "x") })) }
        assertEquals("mine", insideRun(s).let { (q, i) -> q.englishName(i) })
        assertEquals(listOf("mine", "English"), runBlocking { p.plan(m, m.version!!, "he", mt = true) }.ready.map { it.name })
    }

    @Test fun aTranslationChosenByHandIsRememberedUntilDropped() {
        val s = Server(); val p = pilot(s); val m = s.item()
        p.pickMachine(m, "he")
        p.dropMachine(m, "es")
        assertTrue(p.machinePicked(m, "he"))
        p.dropMachine(m, "he")
        assertFalse(p.machinePicked(m, "he"))
    }

    @Test fun refusedDownloadsAreNotNoEnglish() {
        val s = Server().apply { refuse = true }
        s.add("en", "e1", name("WEB.NF"), film)
        val (out, _) = run(s, mt = true)
        assertEquals(Outcome.Refused(name("WEB.NF")), out)
    }

    @Test fun englishIsLookedForOnce() {
        val s = Server()
        val (out, _) = run(s, mt = true)
        assertEquals(Outcome.NoEnglish, out)
        assertEquals(1, s.calls.count { it == "search en" })
    }

    @Test fun aWrongDownloadIsNotPutBack() {
        val s = Server()
        s.holds("t1", "he") // another show's, found wrong by the player
        val (out, _) = run(s, wrong = true)
        assertEquals(Outcome.NoHuman, out)
        assertNull(s.download)
        assertFalse(s.calls.any { it.startsWith("download") || it.startsWith("remember") })
    }

    @Test fun theUsersDownloadComesBackWhenNothingBetter() {
        val s = Server()
        s.add("en", "e1", name("WEB.AMZN"), other)
        s.add("en", "e0", name("WEB.NF"), film)
        s.holds("e0", "en")
        val (out, _) = run(s)
        assertEquals(Outcome.NoHuman, out)
        // The English tries replaced it; it is on screen, so it is downloaded again to stay
        assertEquals("e0", s.download?.id)
        assertEquals("download e0", s.calls.last())
    }

    @Test fun withoutAPlayerTheSameOutcome() {
        val s = Server()
        s.add("he", "h1", name("WEB.NF"), film)
        s.add("en", "e1", name("WEB.AMZN"), film)
        val (out, shown) = run(s, preview = false)
        out as Outcome.Human
        assertTrue(out.checked)
        assertEquals(emptyList<String>(), shown)
        assertNotNull(s.download)
    }
}
