package app.bingepilot.offline

import app.bingepilot.AppContainer
import app.bingepilot.app
import app.bingepilot.core.*
import app.bingepilot.mobile.MemoryKeys
import app.bingepilot.plex.PlexException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** Downloading over HTTP, watching with no server, and the window moving when it is back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OfflineTest {
    private val web = MockWebServer()
    private lateinit var app: AppContainer
    private lateinit var off: Offline
    private val home = Home()

    /** The files by path; [cut]: the first answer for each ends in the middle. */
    private val files = HashMap<String, ByteArray>()
    @Volatile private var cut = false
    private val asked = CopyOnWriteArrayList<String>()

    @Before fun start() {
        java.security.Security.addProvider(MemoryKeys())
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val data = files[request.path] ?: return MockResponse().setResponseCode(404)
                val from = request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
                asked += request.path + (from?.let { "@$it" } ?: "")
                val body = Buffer().write(data, from ?: 0, data.size - (from ?: 0))
                val r = MockResponse().setBody(body)
                if (from != null) r.setResponseCode(206).setHeader("Content-Range", "bytes $from-${data.size - 1}/${data.size}")
                if (cut && from == null) r.setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                return r
            }
        }
        web.start()
        app = RuntimeEnvironment.getApplication().app
        app.prefs.serverId = "home"; app.prefs.profileId = "me"
        app.prefs.autoDownloadSub = false
        off = Offline.of(RuntimeEnvironment.getApplication())
        off.mobileData = true
        for (n in 1..8) files["/e$n"] = ByteArray(300_000 + n) { (it * n).toByte() }
        app.around(home)
    }
    @After fun stop() { off.paused = true; web.shutdown() }

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!ok()) { if (System.currentTimeMillis() > end) fail("Not in time: $what. Here: ${off.store.saved.value.map { "${it.id} ${it.done} ${it.error}" }}, ${off.halt.value}, asked $asked"); Thread.sleep(20) }
    }
    private fun here() = off.store.saved.value.filter { it.done }.map { it.id }

    /** A server that can go away. */
    private inner class Home : MediaServer {
        @Volatile var there = true
        val seen = CopyOnWriteArrayList<String>()
        /** This many more questions about a title are answered with an error. */
        val troubles = java.util.concurrent.atomic.AtomicInteger()
        /** The eight episodes in one season, or in two of four. */
        @Volatile var seasons = 1
        val at = HashMap<String, Long>()
        val told = CopyOnWriteArrayList<String>()
        override val id = "home"; override val name = "Home"; override val kind = ServerKind.Plex
        override val features = Features(rememberTracks = true)
        override val personalList: PersonalList? = null
        private fun <T> up(v: () -> T): T { if (!there) throw IOException("no route"); return v() }
        private fun of(n: Int) = if (seasons == 2 && n > 4) 2 else 1
        val eps get() = (1..8).map { n -> Item("e$n", ItemType.Episode, "Episode $n", showId = "s", showTitle = "Show", parentId = "s${of(n)}", parentIndex = of(n), index = n, durationMs = 100_000,
            playCount = if ("e$n" in seen) 1 else 0, resumeMs = at["e$n"], versions = listOf(MediaVersion("v$n", container = "mkv", file = "/films/$n.mkv", sizeBytes = files["/e$n"]!!.size.toLong(),
                tracks = listOf(Track("a", TrackType.Audio, selected = true), Track("x", TrackType.Subtitle, "srt", languageCode = "heb", external = true))))) }
        override suspend fun libraries() = up { emptyList<Library>() }
        override suspend fun browse(library: Library, start: Int, size: Int, sort: SortBy, filter: Filter) = up { Page(eps, 8) }
        override suspend fun genres(library: Library) = up { emptyList<Tag>() }
        override suspend fun continueWatching(limit: Int) = up { eps }
        override suspend fun recentlyAdded(library: Library, limit: Int) = up { eps }
        override suspend fun item(id: String) = up { if (troubles.getAndUpdate { maxOf(0, it - 1) } > 0) throw PlexException(503, "starting"); if (id == "s") Item("s", ItemType.Show, "Show", leafCount = 8) else eps.firstOrNull { it.id == id } }
        override suspend fun children(id: String) = up { (1..seasons).map { Item("s$it", ItemType.Season, "Season $it", index = it, parentId = "s") } }
        override suspend fun episodes(showId: String) = up { eps }
        override suspend fun setWatched(id: String, watched: Boolean) = up { told += "$id $watched"; if (watched) seen += id else seen -= id; at.remove(id); Unit }
        override suspend fun refresh(id: String) {}
        override suspend fun delete(id: String) {}
        override suspend fun rememberAudio(version: MediaVersion, track: Track) = up { }
        override suspend fun rememberSubtitle(version: MediaVersion, track: Track?) = up { }
        override fun fileUrl(version: MediaVersion) = web.url("/e" + version.id.drop(1)).toString()
        override fun subtitleUrl(track: Track) = web.url("/sub").toString()
        override fun imageUrl(ref: String?, width: Int, height: Int, blur: Int): String? = null
        override fun themeUrl(item: Item): String? = null
        override suspend fun stream(item: Item, request: StreamRequest) = up { StreamSource("http://server/" + item.id) }
        override suspend fun stopStream(session: String) {}
        override suspend fun report(item: Item, state: PlayState, positionMs: Long, durationMs: Long) = up { told += "${item.id} $state $positionMs"; at[item.id] = positionMs }
    }

    @Test fun window() = runBlocking {
        files["/sub"] = "1\n00:00:01,000 --> 00:00:02,000\nשלום\n".toByteArray()
        app.prefs.subLang = "he"
        assertTrue(off.keep(home.item("s")!!, 3))
        until("three episodes") { here() == listOf("e1", "e2", "e3") }
        off.store.saved.value.forEach { assertArrayEquals(files["/" + it.id], off.store.fileOf(it).readBytes()) }
        until("their subtitles") { off.store.saved.value.all { it.subs.size == 1 && it.subsFor != null } }

        // Also with the server there a downloaded file plays from here
        val s = off.server
        val e1 = s.item("e1")!!
        assertTrue(s.stream(e1, StreamRequest(e1.version!!, 0, session = "x")).url.startsWith("file:"))
        assertEquals("http://server/e5", s.item("e5")!!.let { s.stream(it, StreamRequest(it.version!!, 0, session = "x")).url })

        // Away: what is here, and no more
        home.there = false
        try { s.libraries(); fail() } catch (e: IOException) { }
        assertFalse(off.online.value)
        assertEquals(listOf("e1", "e2", "e3"), s.episodes("s").map { it.id })
        assertEquals(listOf("s1"), s.children("s").map { it.id })
        assertEquals(3, s.item("s")!!.leafCount)
        try { s.item("e5"); fail() } catch (e: IOException) { }
        val away = s.item("e1")!!
        assertEquals("e2", s.adjacentEpisodes(away).second!!.id); assertNull(s.adjacentEpisodes(s.item("e3")!!).second)
        val source = s.stream(away, StreamRequest(away.version!!, 0, session = "x"))
        assertTrue(source.url.startsWith("file:"))
        assertTrue(File(java.net.URI(source.subtitleUrls["x"]!!)).readText().contains("שלום"))
        s.report(away, PlayState.Playing, 50_000, 100_000); assertEquals(50_000L, s.item("e1")!!.resumeMs)
        s.report(away, PlayState.Stopped, 95_000, 100_000); assertTrue(s.item("e1")!!.isWatched)
        s.setWatched("e2", true); assertTrue(s.item("e2")!!.isWatched)
        s.report(s.item("e3")!!, PlayState.Stopped, 30_000, 100_000)
        assertEquals(2, s.item("s")!!.viewedLeafCount); assertTrue(home.told.isEmpty())

        // Back: the server hears of it, two go and two come
        home.there = true
        app.around(home)
        until("the window to move") { here() == listOf("e3", "e4", "e5") }
        assertEquals(setOf("e1", "e2"), home.seen.toSet()); assertEquals(30_000L, home.at["e3"])
        assertTrue(off.store.owed.isEmpty()); assertFalse(off.store.usedBytes() > 3 * 310_000)

        // Watched on another device
        home.seen += "e3"; off.kick()
        until("the next one") { here() == listOf("e4", "e5", "e6") }

        // No rule any more: they stay, and nothing new comes
        off.keep(home.item("s")!!, 0); home.seen += "e4"; off.kick(); Thread.sleep(400)
        assertEquals(listOf("e4", "e5", "e6"), here())
        // On again: it goes on from where it was
        off.keep(home.item("s")!!, 2); until("two") { here() == listOf("e5", "e6") }
        off.removeShow("s"); assertTrue(off.store.saved.value.isEmpty() && off.store.shows.value.isEmpty()); assertEquals(0L, off.store.usedBytes())
    }

    /** As many as the setting says, also when it changes; a show with a number of its own keeps it. */
    @Test fun bySetting() = runBlocking {
        assertEquals(5, off.keepCount)
        assertTrue(off.keep(home.item("s")!!, Kept.BY_SETTING)); until("five") { here() == listOf("e1", "e2", "e3", "e4", "e5") }
        off.keepCount = 2; until("two") { here() == listOf("e1", "e2") }
        home.seen += "e1"; off.kick(); until("the next") { here() == listOf("e2", "e3") }
        assertEquals(Kept.BY_SETTING, off.show("s")!!.keep)
        off.keep(home.item("s")!!, 3); until("its own three") { here() == listOf("e2", "e3", "e4") }
        off.keepCount = 1; Thread.sleep(400); assertEquals(listOf("e2", "e3", "e4"), here())
    }

    /** One season only: at its end nothing of the next one comes, until the whole show is chosen. */
    @Test fun oneSeason() = runBlocking {
        home.seasons = 2
        val s = home.item("s")!!
        off.keep(s, 3, "s2"); until("the second season") { here() == listOf("e5", "e6", "e7") }
        home.seen += listOf("e5", "e6"); off.kick(); until("its last two") { here() == listOf("e7", "e8") }
        off.keep(s, 3, "s1"); until("the first season") { here() == listOf("e1", "e2", "e3") }
        home.seen += listOf("e1", "e2", "e3"); off.kick(); until("its last") { here() == listOf("e4") }
        home.seen -= listOf("e5", "e6"); off.keep(s, 3); until("on to the next season") { here() == listOf("e4", "e5", "e6") }
        assertNull(off.show("s")!!.season)
    }

    /** A whole show by hand: offline mode on and off again takes none of it. */
    @Test fun wholeShow() = runBlocking {
        val s = home.item("s")!!
        off.keep(s, 1); until("one") { here() == listOf("e1") }
        assertTrue(off.addAll(s, home.eps)); until("all") { here().size == 8 }
        assertTrue(off.store.saved.value.all { it.byHand })
        home.seen += listOf("e1", "e2"); off.kick(); until("seen") { off.saved("e2")!!.item.isWatched }
        off.keep(s, 0); off.keep(s, Kept.BY_SETTING); off.kick(); Thread.sleep(400)
        assertEquals(8, here().size)
        home.there = false; assertFalse(off.addAll(Item("other", ItemType.Show, "Other"), listOf(Item("o1", ItemType.Episode, "One"))))
    }

    /** Watched further elsewhere meanwhile: the server's position stays. */
    @Test fun notBackwards() = runBlocking {
        off.add(home.item("e1")!!); until("it") { here() == listOf("e1") }
        home.there = false
        runCatching { off.server.libraries() }
        off.server.report(off.server.item("e1")!!, PlayState.Stopped, 20_000, 100_000)
        home.at["e1"] = 60_000; home.there = true; app.around(home)
        until("told") { off.store.owed.isEmpty() }
        assertEquals(60_000L, home.at["e1"])
        until("known here") { off.saved("e1")!!.item.resumeMs == 60_000L }
        // By hand: it stays when watched
        home.seen += "e1"; off.kick(); until("seen") { off.saved("e1")!!.item.isWatched }; assertEquals(listOf("e1"), here())
    }

    /** Cut in the middle: goes on from there, to the same file. */
    @Test fun goesOn() = runBlocking {
        cut = true
        off.add(home.item("e2")!!); until("it") { here() == listOf("e2") }
        assertArrayEquals(files["/e2"], off.store.fileOf(off.saved("e2")!!).readBytes())
        assertEquals("/e2", asked.first()); assertTrue(asked.toString(), asked.any { it.startsWith("/e2@") })
    }

    @Test fun refusedAndPaused() = runBlocking {
        val gone = files.getValue("/e4"); val m = home.item("e4")!!
        off.paused = true
        off.add(m); until("the halt") { off.halt.value == Halt.Paused }; assertTrue(here().isEmpty())
        files.remove("/e4"); val real = home
        // The file is gone from the server's disk, and still in its list
        files["/e4"] = ByteArray(0); off.paused = false
        until("an answer") { off.saved("e4")!!.let { it.error != null || it.done } }
        files["/e4"] = gone; if (!off.saved("e4")!!.done) off.retry("e4")
        real.told.clear(); off.remove("e4"); assertNull(off.saved("e4"))
        off.add(m); until("it, after all") { here() == listOf("e4") }
        assertArrayEquals(gone, off.store.fileOf(off.saved("e4")!!).readBytes())
    }

    /** A server that is starting: asked again; given up only for now, and never taken for "no such title". */
    @Test fun serverStarting() = runBlocking {
        Fetcher.RETRY_MS = 10
        val e1 = home.item("e1")!!; val e2 = home.item("e2")!!
        off.paused = true; off.add(e1); off.add(e2)
        home.troubles.set(3); off.paused = false
        until("both, after a few errors") { here() == listOf("e1", "e2") }
        off.paused = true; off.add(home.item("e3")!!)
        home.troubles.set(6); off.paused = false
        until("given up") { off.saved("e3")!!.error == "503" }
        off.kick(); until("it, the next time") { here() == listOf("e1", "e2", "e3") }
        Fetcher.RETRY_MS = 2_000
    }

    /** What was watched without the server goes to the account of who watched it, also when another profile comes next. */
    @Test fun toldForTheRightProfile() = runBlocking {
        off.add(home.item("e1")!!); until("it") { here() == listOf("e1") }
        home.there = false; runCatching { off.server.libraries() }
        off.server.report(off.server.item("e1")!!, PlayState.Stopped, 95_000, 100_000)
        assertEquals("home/me", off.store.owed.single().scope)
        home.there = true
        val other = Home(); app.prefs.profileId = "kid"; app.around(other)
        off.kick(); Thread.sleep(500)
        assertTrue(other.told.isEmpty()); assertEquals(1, off.store.owed.size); assertEquals("home/kid", off.server.linked!!.second)
        app.prefs.profileId = "me"; app.around(home)
        until("told") { off.store.owed.isEmpty() }; assertEquals(listOf("e1 true"), home.told.toList())
    }

    /** Replaced on the server after it came down: the file here keeps its own tracks. */
    @Test fun replacedOnTheServer() = runBlocking {
        app.prefs.subLang = "he"; files["/sub"] = ByteArray(3)
        off.add(home.item("e1")!!); until("it, prepared") { off.saved("e1")!!.subsFor != null }
        val had = off.saved("e1")!!.item.version!!
        files["/e1"] = ByteArray(500_000)
        app.prefs.autoDownloadSub = true; off.kick()
        until("looked at again") { off.saved("e1")!!.subsFor!!.endsWith("+") }
        assertEquals(had.sizeBytes, off.saved("e1")!!.item.version!!.sizeBytes); assertEquals(1, off.saved("e1")!!.subs.size)
    }

    /** A film played from the server has the connection for itself; one played from here doesn't mind. */
    @Test fun givesWay() = runBlocking {
        off.playing = "e8"
        off.add(home.item("e1")!!); Thread.sleep(400); assertTrue(asked.isEmpty())
        off.playing = null; until("it") { here() == listOf("e1") }
        off.playing = "e1"; off.add(home.item("e2")!!); until("the other") { here() == listOf("e1", "e2") }
        off.playing = null
    }

    @Test fun signOut() = runBlocking {
        off.keep(home.item("s")!!, 2); until("two") { here().size == 2 }
        app.prefs.serverUri = "http://192.0.2.1"; app.tokens.serverToken = "t"
        val c = app.activeConnection()!!
        assertEquals(2, off.count(c)); assertEquals(0, off.count(c.copy(serverId = "other")))
        off.signedOut(c, active = true)
        assertTrue(off.store.saved.value.isEmpty() && off.store.shows.value.isEmpty()); assertEquals(0L, off.store.usedBytes()); assertFalse(off.online.value)
    }
}
