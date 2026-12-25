package app.bingepilot.plex

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class PlexServerTest {
    private val web = MockWebServer()
    private val info = ClientInfo(clientId = "test-client")
    private lateinit var server: PlexServer

    @Before fun setUp() {
        web.start()
        server = PlexServer(OkHttpClient(), info, web.url("/").toString(), "tok")
    }

    @After fun tearDown() = web.shutdown()

    @Test fun sectionsFilterAndHeaders() = runTest {
        web.enqueue(MockResponse().setBody("""
            {"MediaContainer":{"size":3,"Directory":[
              {"key":"1","title":"Movies","type":"movie"},
              {"key":"2","title":"TV","type":"show"},
              {"key":"3","title":"Music","type":"artist"}]}}
        """))
        val s = server.sections()
        assertEquals(listOf("Movies", "TV"), s.map { it.title })
        val req = web.takeRequest()
        assertEquals("/library/sections", req.path)
        assertEquals("tok", req.getHeader("X-Plex-Token"))
        assertEquals("test-client", req.getHeader("X-Plex-Client-Identifier"))
        assertEquals("application/json", req.getHeader("Accept"))
    }

    @Test fun pagingHeaders() = runTest {
        web.enqueue(MockResponse().setBody("""{"MediaContainer":{"size":1,"totalSize":120,"offset":50,
            "Metadata":[{"ratingKey":"9","title":"Dune","type":"movie","year":2021,"unknownField":true}]}}"""))
        val page = server.sectionItems("1", start = 50)
        assertEquals(120, page.totalSize)
        assertEquals("Dune", page.metadata.single().title)
        val req = web.takeRequest()
        assertEquals("50", req.getHeader("X-Plex-Container-Start"))
        assertEquals("50", req.getHeader("X-Plex-Container-Size"))
        assertTrue(req.path!!.startsWith("/library/sections/1/all?"))
    }

    @Test fun parsesEpisodeWithStreams() = runTest {
        web.enqueue(MockResponse().setBody("""{"MediaContainer":{"size":1,"Metadata":[{
            "ratingKey":"100","key":"/library/metadata/100","type":"episode","title":"Pilot",
            "grandparentTitle":"Show","grandparentThumb":"/gp.jpg","thumb":"/ep.jpg","index":1,"parentIndex":1,
            "duration":3600000,"viewOffset":900000,
            "Media":[{"id":5,"videoCodec":"hevc","audioCodec":"eac3","Part":[{"id":7,"key":"/library/parts/7/file.mkv",
              "Stream":[{"id":1,"streamType":1,"codec":"hevc","DOVIPresent":true},
                        {"id":2,"streamType":2,"codec":"eac3","channels":6,"selected":true},
                        {"id":3,"streamType":3,"codec":"srt","key":"/library/streams/3","languageCode":"heb"}]}]}]}]}}"""))
        val m = server.metadata("100")!!
        assertEquals("/gp.jpg", m.posterPath)
        assertEquals(0.25f, m.progress!!, 0.001f)
        val part = m.media.single().parts.single()
        assertTrue(part.videoStream!!.doviPresent)
        assertEquals(6, part.audioStreams.single().channels)
        assertTrue(part.subtitleStreams.single().isExternal)
        assertTrue(server.directPlayUrl(part.key).endsWith("/library/parts/7/file.mkv?X-Plex-Token=tok"))
    }

    @Test fun imageUrlIsServerResized() {
        val u = server.imageUrl("/library/metadata/1/thumb/123", 300, 450)!!
        assertTrue(u.contains("/photo/:/transcode?"))
        assertTrue(u.contains("width=300") && u.contains("height=450"))
        assertTrue(u.contains("url=%2Flibrary%2Fmetadata%2F1%2Fthumb%2F123"))
        assertFalse(u.contains("blur="))
        assertNull(server.imageUrl(null, 1, 1))
    }

    @Test fun actionsUseRightMethods() = runTest {
        repeat(3) { web.enqueue(MockResponse()) }
        server.refresh("5"); server.delete("5"); server.markWatched("5")
        assertEquals("PUT /library/metadata/5/refresh", web.takeRequest().let { "${it.method} ${it.path}" })
        assertEquals("DELETE /library/metadata/5", web.takeRequest().let { "${it.method} ${it.path}" })
        assertTrue(web.takeRequest().path!!.startsWith("/:/scrobble?key=5"))
    }

    @Test fun aSubtitleOfOursGoesUpAsAFile() = runTest {
        web.enqueue(MockResponse())
        server.uploadSubtitle("100", "OpusSubPilot Nemo", "he", "1\n00:00:01,000 --> 00:00:02,000\nשלום\n")
        val r = web.takeRequest()
        assertEquals("POST", r.method)
        assertEquals("/library/metadata/100/subtitles?title=OpusSubPilot%20Nemo.srt&format=srt&language=he", r.path)
        assertEquals("1\n00:00:01,000 --> 00:00:02,000\nשלום\n", r.body.readUtf8())
    }

    @Test(expected = PlexException::class)
    fun httpErrorThrows() = runTest {
        web.enqueue(MockResponse().setResponseCode(401))
        server.sections()
    }
}
