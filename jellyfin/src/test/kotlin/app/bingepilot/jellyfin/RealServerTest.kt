package app.bingepilot.jellyfin

import app.bingepilot.core.*
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Against a real server, only with -PjfUrl (see build.gradle.kts). Reads, plus one progress report
 * that is stopped at 0 and a favorite that is added and removed again.
 */
class RealServerTest {
    private val url = System.getProperty("jfUrl").orEmpty()
    private val http = OkHttpClient()
    private val client = JellyfinClient("bp-real-test", version = "test")

    @Test fun browseAndPlay() = runBlocking {
        assumeTrue(url.isNotEmpty())
        val auth = JellyfinAuth(http, client, url)
        assertNotNull(auth.publicInfo().id)
        assertTrue(auth.quickConnectEnabled())
        assertTrue(auth.quickConnectStart().code.length >= 6)
        val signed = auth.signIn(System.getProperty("jfUser"), System.getProperty("jfPass"))
        val api = JellyfinApi(http, client, url, signed.accessToken, signed.user!!.id)
        assertTrue(api.me().policy!!.isAdministrator)
        val s = JellyfinMediaServer(api, "real", "Real", admin = true)

        val libs = s.libraries()
        println("libraries: $libs")
        val movies = libs.first { it.type == LibraryType.Movies }
        val shows = libs.first { it.type == LibraryType.Shows }
        for (sort in SortBy.entries) assertTrue(sort.name, s.browse(movies, 0, 50, sort, Filter.All).total >= 1)
        for (f in listOf(Filter.All, Filter.Unwatched, Filter.InProgress)) s.browse(shows, 0, 50, SortBy.Title, f)
        val page = s.browse(movies, 0, 50, SortBy.Title, Filter.All)
        println("movies: ${page.items.map { it.title }} total ${page.total}")
        println("letters: ${s.letters(movies, Filter.All)}")
        println("genres: ${s.genres(movies)}")
        println("recent: ${s.recentlyAdded(shows).map { it.title + "/" + it.type }}")
        println("search: ${s.search("sint")}")

        // Sintel when the server has it (any library), else the first movie
        val pick = s.search("sint").movies.firstOrNull { it.title.startsWith("Sintel") } ?: page.items.first()
        val movie = s.item(pick.id)!!
        val v = movie.version!!
        println("movie: ${movie.title} ${movie.year} ${movie.durationMs} ${v.container} ${v.videoCodec} ${v.videoResolution} chapters=${movie.chapters.size}")
        v.tracks.forEach { println("  track ${it.id} ${it.type} ${it.codec} ${it.language}/${it.languageCode} '${it.label}' idx=${it.streamIndex} ext=${it.external}") }
        assertNotNull(s.imageUrl(movie.posterPath, 300, 450))

        val src = s.stream(movie, StreamRequest(v, 0, session = "t"))
        // Range on the file, as Media3, MkvCues and the audio referee read it
        http.newCall(Request.Builder().url(src.url).header("Range", "bytes=0-1023").build()).execute().use {
            assertEquals(206, it.code)
            assertEquals(1024, it.body!!.bytes().size)
        }
        v.subtitles.firstOrNull { !it.external && it.codec == "subrip" }?.let { t ->
            val times = s.subtitleTimes(v, t)
            println("mkv cues for ${t.language}: ${times?.size} lines")
        }
        src.subtitleUrls.forEach { (id, u) ->
            http.newCall(Request.Builder().url(u).build()).execute().use { assertTrue("sub $id ${it.code}", it.isSuccessful) }
        }

        val show = s.browse(shows, 0, 10, SortBy.Title, Filter.All).items.first()
        val seasons = s.children(show.id)
        val eps = s.children(seasons.first().id)
        println("show: ${show.title} leaves=${show.leafCount} seasons=${seasons.map { it.title }} eps=${eps.map { "${it.parentIndex}x${it.index} ${it.title}" }}")
        // The whole show, in order; its first season must match the season's own list
        assertEquals(eps.map { it.id }, s.episodes(show.id).filter { it.parentId == seasons.first().id }.map { it.id })
        val ep = s.item(eps.last().id)!!
        assertEquals(show.id, ep.showId)
        val tsUrl = s.stream(ep, StreamRequest(ep.version!!, 0, session = "t")).url
        println("ts url path: ${tsUrl.toHttpUrl().encodedPath}")
        // A .ts file must reach the CC fix (the demo show is .ts); other containers must not
        assertEquals(ep.version!!.container == "ts", TsContinuity.applies(tsUrl.toHttpUrl().encodedPath))
        assertEquals(ep.id, s.adjacentEpisodes(ep).first?.let { s.adjacentEpisodes(it).second?.id })

        // Progress: start, pause, stop at 0, so nothing is left as resume point
        s.report(movie, PlayState.Playing, 5000, movie.durationMs ?: 0)
        s.report(movie, PlayState.Paused, 6000, movie.durationMs ?: 0)
        s.report(movie, PlayState.Stopped, 0, movie.durationMs ?: 0)

        val fav = s.personalList
        fav.add(movie.id)
        assertTrue(fav.entries().any { it.id == movie.id })
        fav.remove(movie.id)
        assertFalse(fav.entries().any { it.id == movie.id })
        println("continue: ${s.continueWatching().map { it.title }}")
    }
}
