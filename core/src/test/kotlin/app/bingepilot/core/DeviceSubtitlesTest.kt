package app.bingepilot.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files

class DeviceSubtitlesTest {
    private val none = Proxy.newProxyInstance(MediaServer::class.java.classLoader, arrayOf(MediaServer::class.java)) { _, _, _ -> null } as MediaServer

    private val embedded = Track(id = "s1", type = TrackType.Subtitle, codec = "subrip", languageCode = "eng", selected = true)
    private val movie = Item(id = "lib/7", type = ItemType.Movie, title = "Film",
        versions = listOf(MediaVersion(id = "v1", tracks = listOf(Track(id = "a1", type = TrackType.Audio), embedded))))

    /** A server with one movie; records what it was asked to remember. */
    private class Server(base: MediaServer, val movie: Item) : MediaServer by base {
        val remembered = mutableListOf<String?>()
        override val features = Features(subtitleIssue = SubtitleIssue.NoProvider)
        override suspend fun item(id: String) = movie.takeIf { it.id == id }
        override suspend fun rememberSubtitle(version: MediaVersion, track: Track?) { remembered += track?.id }
        override fun subtitleUrl(track: Track): String? = null
        override suspend fun stream(item: Item, request: StreamRequest) = StreamSource("http://server/file.mkv")
    }

    private object NoSaved : OpenSubtitles.Saved {
        override var osUser: String? = null
        override var osPassword: String? = null
        override var osToken: String? = null
        override var osHost: String? = null
    }

    @Test fun actsLikeAPlexDownload(): Unit = runBlocking {
        val dir = Files.createTempDirectory("subs").toFile()
        // Already on the device: no download (and no account) needed
        File(dir, "files").mkdirs()
        File(dir, "files/123.srt").writeText("1\n00:00:01,000 --> 00:00:02,000\nHi\n")
        val real = Server(none, movie)
        val d = DeviceSubtitles(real, OpenSubtitles("", "test", NoSaved), dir)
        assertTrue(d.features.subtitleSearch)
        assertNull(d.features.subtitleIssue)

        val r = SubtitleResult(id = "os:123", name = "Film.2020.1080p", languageCode = "en", sourceKey = "opensubtitles/123")
        val t = d.downloadSubtitle(movie, r)!!
        assertTrue(t.external && t.temporary && t.selected)
        assertEquals("opensubtitles/123", t.sourceKey)
        assertEquals("123", SubtitleIndex.fileId(t.sourceKey))
        assertTrue(d.subtitleUrl(t)!!.startsWith("file:"))

        // The item lists it, selected, and the server's subtitle is no longer the selected one
        val v = d.item(movie.id)!!.version!!
        val subs = v.subtitles
        assertEquals(listOf("s1", t.id), subs.map { it.id })
        assertFalse(subs[0].selected)
        assertTrue(subs[1].selected)
        val s = d.stream(movie, StreamRequest(v, 0, session = "x"))
        assertEquals(d.subtitleUrl(t), s.subtitleUrls[t.id])

        // Another subtitle chosen: the download is gone, and the choice goes to the server
        d.rememberSubtitle(v, subs[0])
        assertEquals(listOf<String?>("s1"), real.remembered)
        assertEquals(listOf("s1"), d.item(movie.id)!!.version!!.subtitles.map { it.id })

        // Removed by hand
        d.downloadSubtitle(movie, r)
        assertTrue(d.removeSubtitle(movie, t))
        assertEquals(listOf("s1"), d.item(movie.id)!!.version!!.subtitles.map { it.id })
        dir.deleteRecursively()
    }

    @Test fun ownTrackIds() {
        assertEquals("lib/7" to 123L, DeviceSubtitles.ownTrack("os:lib/7:123"))
        assertEquals("a:b" to 5L, DeviceSubtitles.ownTrack("os:a:b:5"))
        assertNull(DeviceSubtitles.ownTrack("x:e1:ms1:3"))
    }

    @Test fun movieHash() {
        // Size 131072 + the 64-bit words of both halves: all bytes 1 → each word 0x0101010101010101, 16384 words
        val size = 131072L
        val h = MovieHash.of(size) { _, n -> ByteArray(n) { 1 } }
        val expect = size + 0x0101010101010101L * 16384
        assertEquals("%016x".format(expect), h)
        assertNull(MovieHash.of(1000) { _, n -> ByteArray(n) })
    }
}
