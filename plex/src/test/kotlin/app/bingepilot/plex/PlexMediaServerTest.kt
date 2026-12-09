package app.bingepilot.plex

import app.bingepilot.core.*
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** The adapter maps Plex JSON to the neutral model the app uses. */
class PlexMediaServerTest {
    private val web = MockWebServer()
    private lateinit var server: PlexMediaServer

    @Before fun setUp() {
        web.start()
        val api = PlexServer(OkHttpClient(), ClientInfo(clientId = "test-client"), web.url("/").toString(), "tok")
        server = PlexMediaServer(api, "srv", "vault", watchlist = null)
    }

    @After fun tearDown() = web.shutdown()

    @Test fun mapsEpisodeVersionsTracksAndMarkers() = runTest {
        web.enqueue(MockResponse().setBody("""{"MediaContainer":{"size":1,"Metadata":[{
            "ratingKey":"100","type":"episode","title":"Pilot","grandparentRatingKey":"9",
            "grandparentTitle":"Show","grandparentThumb":"/gp.jpg","index":1,"parentIndex":1,
            "duration":3600000,"viewOffset":900000,"librarySectionID":2,
            "Marker":[{"type":"intro","startTimeOffset":1000,"endTimeOffset":5000}],
            "Role":[{"id":44,"tag":"Actor","role":"Hero"}],
            "Media":[{"id":5,"videoCodec":"hevc","Part":[{"id":7,"key":"/library/parts/7/file.mkv",
              "Stream":[{"id":1,"streamType":1,"codec":"hevc","DOVIPresent":true},
                        {"id":2,"streamType":2,"codec":"eac3","channels":6,"selected":true,"displayTitle":"English"},
                        {"id":3,"streamType":3,"codec":"srt","key":"/library/streams/3"},
                        {"id":4,"streamType":4,"codec":"lyrics"}]}]}]}]}}"""))
        val m = server.item("100")!!
        assertEquals(ItemType.Episode, m.type)
        assertEquals("9", m.showId)
        assertEquals("2", m.libraryId)
        assertEquals("/gp.jpg", m.posterPath)
        assertEquals(0.25f, m.progress!!, 0.001f)
        assertEquals(listOf(Marker(MarkerType.Intro, 1000, 5000)), m.markers)
        assertEquals(Tag("44", "Actor", "Hero"), m.cast.single())
        val v = m.version!!
        assertEquals("7", v.id)
        assertEquals(3, v.tracks.size) // unknown stream types are dropped
        assertTrue(v.video!!.dolbyVision)
        assertEquals("English", v.audio.single().displayName)
        assertTrue(v.subtitles.single().external)
        assertTrue(web.takeRequest().path!!.contains("includeMarkers=1"))
    }

    @Test fun streamPicksDirectOrConverted() = runTest {
        val v = MediaVersion(id = "7", ref = "/library/parts/7/file.mkv",
            tracks = listOf(Track("3", TrackType.Subtitle, external = true)))
        val item = Item("100", ItemType.Movie, "M", versions = listOf(v))
        val direct = server.stream(item, StreamRequest(v, 0, session = "s"))
        assertFalse(direct.converted)
        assertTrue(direct.url.contains("/library/parts/7/file.mkv"))
        assertTrue(direct.subtitleUrls["3"]!!.contains("/library/streams/3"))
        web.enqueue(MockResponse().setBody("""{"MediaContainer":{"size":0}}"""))
        val conv = server.stream(item, StreamRequest(v, 60_000, convertAudio = true, session = "s"))
        // The decision call comes first (start.m3u8 alone is refused with HTTP 400)
        assertTrue(web.takeRequest().path!!.contains("/transcode/universal/decision"))
        assertTrue(conv.converted)
        assertTrue(conv.url.contains("start.m3u8"))
        assertTrue(conv.url.contains("offset=60"))
    }

    @Test fun sortAndFilterQueries() {
        assertEquals("titleSort", PlexMediaServer.sortKey(SortBy.Title))
        assertEquals(mapOf("unwatchedLeaves" to "1"), PlexMediaServer.filterQuery(Filter.Unwatched, isShow = true))
        assertEquals(mapOf("unwatched" to "1"), PlexMediaServer.filterQuery(Filter.Unwatched, isShow = false))
        assertEquals(mapOf("actor" to "44"), PlexMediaServer.filterQuery(Filter.Person("44"), isShow = false))
    }
}
