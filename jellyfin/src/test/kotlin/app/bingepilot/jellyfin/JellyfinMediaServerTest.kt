package app.bingepilot.jellyfin

import app.bingepilot.core.*
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class JellyfinMediaServerTest {
    private lateinit var web: MockWebServer
    private lateinit var server: JellyfinMediaServer
    private val client = JellyfinClient("dev-1", version = "1.2")

    @Before fun setUp() {
        web = MockWebServer().apply { start() }
        val api = JellyfinApi(OkHttpClient(), client, web.url("/").toString(), "tok", "u1")
        server = JellyfinMediaServer(api, "srv", "Home", admin = true)
    }

    @After fun tearDown() = web.shutdown()

    private fun json(body: String) = web.enqueue(MockResponse().setBody(body).setHeader("Content-Type", "application/json"))

    @Test fun librariesKeepMoviesAndShows() = runTest {
        json("""{"Items":[{"Id":"a","Name":"Movies","CollectionType":"movies"},
            {"Id":"b","Name":"Shows","CollectionType":"tvshows"},{"Id":"c","Name":"Music","CollectionType":"music"}]}""")
        val libs = server.libraries()
        assertEquals(listOf("Movies" to LibraryType.Movies, "Shows" to LibraryType.Shows), libs.map { it.title to it.type })
        val r = web.takeRequest()
        assertEquals("/UserViews", r.requestUrl!!.encodedPath)
        assertEquals("u1", r.requestUrl!!.queryParameter("userId"))
        val auth = r.getHeader("Authorization")!!
        assertTrue(auth, auth.startsWith("MediaBrowser ") && "DeviceId=\"dev-1\"" in auth && "Token=\"tok\"" in auth)
    }

    @Test fun browseSendsSortFilterAndPage() = runTest {
        json("""{"Items":[{"Id":"m1","Name":"Alien","Type":"Movie","ProductionYear":1979,"RunTimeTicks":69600000000,
            "ImageTags":{"Primary":"t1"},"BackdropImageTags":["b1"],"UserData":{"PlaybackPositionTicks":6000000000,"Played":false}}],
            "TotalRecordCount":120}""")
        val p = server.browse(Library("L", "Movies", LibraryType.Movies), 50, 25, SortBy.Year, Filter.Unwatched)
        assertEquals(120, p.total)
        val m = p.items.single()
        assertEquals(ItemType.Movie, m.type)
        assertEquals(6_960_000L, m.durationMs)
        assertEquals(600_000L, m.resumeMs)
        assertEquals(0, m.playCount)
        val q = web.takeRequest().requestUrl!!
        assertEquals("L", q.queryParameter("ParentId"))
        assertEquals("Movie", q.queryParameter("IncludeItemTypes"))
        assertEquals("50", q.queryParameter("StartIndex"))
        assertEquals("25", q.queryParameter("Limit"))
        assertEquals("ProductionYear,SortName", q.queryParameter("SortBy"))
        assertEquals("Descending", q.queryParameter("SortOrder"))
        assertEquals("IsUnplayed", q.queryParameter("Filters"))
        // Images: server-resized, refs only this module reads
        val poster = server.imageUrl(m.thumb, 300, 450)!!
        assertTrue(poster, poster.contains("/Items/m1/Images/Primary?fillWidth=300&fillHeight=450&quality=80&tag=t1"))
        assertTrue(server.imageUrl(m.art, 960, 540, blur = 20)!!.contains("/Items/m1/Images/Backdrop/0?"))
    }

    @Test fun episodeMapsShowSeasonStreamsAndSegments() = runTest {
        json("""{"Id":"e1","Name":"Pilot","Type":"Episode","IndexNumber":1,"ParentIndexNumber":2,
            "SeasonId":"s2","SeasonName":"Season 2","SeriesId":"sh","SeriesName":"Show","SeriesPrimaryImageTag":"sp",
            "ParentBackdropItemId":"sh","ParentBackdropImageTags":["bk"],"ProviderIds":{"Imdb":"tt123"},
            "RunTimeTicks":26000000000,"PremiereDate":"2020-05-04T00:00:00.0000000Z","DateCreated":"2024-01-02T03:04:05.0000000Z",
            "Chapters":[{"StartPositionTicks":0,"Name":"Start"},{"StartPositionTicks":3000000000,"Name":"Middle"}],
            "People":[{"Id":"p1","Name":"Ann","Role":"Kate","Type":"Actor","PrimaryImageTag":"pt"},{"Id":"p2","Name":"Bo","Type":"Director"}],
            "MediaSources":[{"Id":"ms1","Path":"/media/Show/S02E01.ts","Container":"mpegts","Size":1000,"Bitrate":8000000,
              "MediaStreams":[
                {"Index":0,"Type":"Video","Codec":"hevc","Width":3840,"Height":2160,"BitDepth":10,"VideoRangeType":"DOVIWithHDR10","DvProfile":8,"DvBlSignalCompatibilityId":1},
                {"Index":1,"Type":"Audio","Codec":"eac3","Language":"eng","Channels":6,"IsDefault":true,"DisplayTitle":"English - Dolby Digital+ - 5.1"},
                {"Index":2,"Type":"Subtitle","Codec":"subrip","Language":"heb","IsDefault":false},
                {"Index":3,"Type":"Subtitle","Codec":"subrip","Language":"eng","IsExternal":true}]}]}""")
        json("""{"Items":[{"Type":"Intro","StartTicks":10000000,"EndTicks":900000000},{"Type":"Recap","StartTicks":0,"EndTicks":1}]}""")
        json("""{"Items":[]}""")
        val e = server.item("e1")!!
        assertEquals(ItemType.Episode, e.type)
        assertEquals("sh", e.showId)
        assertEquals("s2", e.parentId)
        assertEquals(2, e.parentIndex)
        assertEquals("tt123", e.imdbId)
        assertEquals("2020-05-04", e.releaseDate)
        assertEquals(listOf(Marker(MarkerType.Intro, 1000, 90_000)), e.markers)
        assertEquals(listOf(0L to 300_000L, 300_000L to 2_600_000L), e.chapters.map { it.startMs to it.endMs })
        assertEquals("Kate", e.cast.single().role)
        assertEquals("Bo", e.directors.single().name)
        val v = e.version!!
        assertEquals("4k", v.videoResolution)
        assertEquals("eac3", v.audioCodec)
        assertTrue(v.video!!.dolbyVision)
        assertEquals("smpte2084", v.video!!.colorTransfer)
        assertEquals("English", v.audio.single().language)
        assertEquals("Hebrew", v.subtitles.first().language)
        assertEquals(2, v.subtitles.first().streamIndex)

        val s = server.stream(e, StreamRequest(v, 0, session = "x"))
        assertTrue(s.url, s.url.contains("/Videos/e1/stream.ts?static=true&mediaSourceId=ms1&ApiKey=tok"))
        // The TS fix keys off the path's extension
        assertTrue(TsContinuity.applies(s.url.toHttpUrl().encodedPath))
        assertTrue(s.headers["Authorization"]!!.contains("Token=\"tok\""))
        // A file beside the video carries where it lives, so it can be fetched (and deleted) alone
        assertTrue(s.subtitleUrls["x:e1:ms1:3"]!!.contains("/Videos/e1/ms1/Subtitles/3/0/Stream.srt"))
        assertEquals(s.subtitleUrls["x:e1:ms1:3"], server.subtitleUrl(v.subtitles.first { it.external }))
        // No subtitle plugin on the server: no downloads, and the reason for the subtitle window
        assertEquals(SubtitleIssue.NoProvider, server.features.subtitleIssue)
        assertFalse(server.features.subtitleSearch)
    }

    @Test fun reportStartsThenProgressesThenStops() = runTest {
        repeat(3) { web.enqueue(MockResponse().setResponseCode(204)) }
        val item = Item("i", ItemType.Movie, "M", versions = listOf(MediaVersion("ms")))
        server.report(item, PlayState.Playing, 1000, 5000)
        server.report(item, PlayState.Paused, 2000, 5000)
        server.report(item, PlayState.Stopped, 3000, 5000)
        val a = web.takeRequest(); val b = web.takeRequest(); val c = web.takeRequest()
        assertEquals(listOf("/Sessions/Playing", "/Sessions/Playing/Progress", "/Sessions/Playing/Stopped"),
            listOf(a, b, c).map { it.requestUrl!!.encodedPath })
        val body = b.body.readUtf8()
        assertTrue(body, "\"PositionTicks\":20000000" in body && "\"IsPaused\":true" in body && "\"MediaSourceId\":\"ms\"" in body)
        val session = Regex("\"PlaySessionId\":\"(\\w+)\"")
        assertEquals(session.find(a.body.readUtf8())!!.groupValues[1], session.find(c.body.readUtf8())!!.groupValues[1])
    }

    @Test fun continueWatchingPutsResumeFirstAndSkipsItsShows() = runTest {
        json("""{"Items":[{"Id":"e5","Name":"E5","Type":"Episode","SeriesId":"A"}]}""")
        json("""{"Items":[{"Id":"e6","Name":"E6","Type":"Episode","SeriesId":"A"},{"Id":"x1","Name":"X1","Type":"Episode","SeriesId":"B"}]}""")
        assertEquals(listOf("e5", "x1"), server.continueWatching(10).map { it.id })
    }

    @Test fun favoritesAreThePersonalList() = runTest {
        web.enqueue(MockResponse().setResponseCode(204))
        val list = server.personalList
        assertEquals(ListKind.Favorites, list.kind)
        assertEquals("m", list.keyOf(Item("m", ItemType.Movie, "M")))
        assertNull(list.keyOf(Item("e", ItemType.Episode, "E")))
        list.add("m")
        val r = web.takeRequest()
        assertEquals("POST", r.method)
        assertEquals("/UserFavoriteItems/m", r.requestUrl!!.encodedPath)
    }

    @Test fun watchedUsesPlayedItems() = runTest {
        web.enqueue(MockResponse().setResponseCode(204))
        server.setWatched("m", false)
        val r = web.takeRequest()
        assertEquals("DELETE", r.method)
        assertEquals("/UserPlayedItems/m", r.requestUrl!!.encodedPath)
    }

    @Test fun lettersCountSortNames() {
        assertEquals(listOf("#" to 2, "A" to 2, "B" to 1),
            JellyfinMediaServer.firstLetters(listOf("10 Things", "2001", "alien", "Aliens", "Batman")))
    }

    @Test fun showCountsWatchedEpisodes() {
        val i = BaseItem("s", "S", type = "Series", recursiveItemCount = 10, userData = UserData(unplayedItemCount = 3)).toItem()
        assertEquals(10, i.leafCount)
        assertEquals(7, i.viewedLeafCount)
    }

    @Test fun discoveryParsesReply() {
        val s = JellyfinDiscovery.parse("""{"Address":"http://192.168.1.20:8096/","Id":"abc","Name":"Den","EndpointAddress":null}""", "192.168.1.20")!!
        assertEquals(FoundServer("abc", "Den", "http://192.168.1.20:8096"), s)
        assertNull(JellyfinDiscovery.parse("garbage", "1.2.3.4"))
    }

    @Test fun discoveryReplacesLoopbackAddressWithSender() {
        fun addr(a: String, from: String = "192.168.1.20") =
            JellyfinDiscovery.parse("""{"Address":"$a","Id":"abc","Name":"media"}""", from)!!.address
        assertEquals("http://192.168.1.20:8096", addr("http://[::1]:8096"))
        assertEquals("http://192.168.1.20:8096", addr("http://127.0.0.1:8096/"))
        assertEquals("http://192.168.1.20:8096", addr("http://localhost:8096"))
        assertEquals("http://192.168.1.20:8096/jf", addr("http://0.0.0.0:8096/jf"))
        assertEquals("https://192.168.1.20:8920", addr("https://[fe80::1]:8920"))
        assertEquals("http://[fd00::7]:8096", addr("http://[::1]:8096", from = "fd00::7"))
        // A real address or a host name is kept as the server gave it
        assertEquals("http://192.168.1.22:8096", addr("http://192.168.1.22:8096"))
        assertEquals("https://jf.example.com", addr("https://jf.example.com/"))
    }

    @Test fun quickConnectFlow() = runTest {
        val auth = JellyfinAuth(OkHttpClient(), client, web.url("/").toString())
        json("true")
        json("""{"Secret":"sec","Code":"123456","Authenticated":false}""")
        json("""{"Secret":"sec","Code":"123456","Authenticated":true}""")
        json("""{"User":{"Id":"u9","Name":"alex"},"AccessToken":"T","ServerId":"srv"}""")
        assertTrue(auth.quickConnectEnabled())
        val qc = auth.quickConnectStart()
        assertEquals("123456", qc.code)
        assertTrue(auth.quickConnectState(qc.secret).authenticated)
        val r = auth.quickConnectFinish(qc.secret)
        assertEquals("T", r.accessToken)
        assertEquals("u9", r.user!!.id)
        web.takeRequest()
        assertEquals("POST", web.takeRequest().method)
        assertEquals("sec", web.takeRequest().requestUrl!!.queryParameter("secret"))
        val fin = web.takeRequest()
        assertEquals("/Users/AuthenticateWithQuickConnect", fin.requestUrl!!.encodedPath)
        assertEquals("""{"Secret":"sec"}""", fin.body.readUtf8())
        assertFalse(fin.getHeader("Authorization")!!.contains("Token="))
    }
}
