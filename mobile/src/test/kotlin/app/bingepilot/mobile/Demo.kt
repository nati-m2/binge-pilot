package app.bingepilot.mobile

import app.bingepilot.core.*
import java.io.File
import java.security.KeyStoreSpi
import java.security.Provider

/** A small server of Blender's open films, with no network. Pictures come from [art] when given (-PbpArt=<dir>), else plain. */
class DemoServer(private val art: File?) : MediaServer {
    override val id = "demo"
    override val name = "Home"
    override val kind = ServerKind.Plex
    override val features = Features(themeMusic = true, markers = true, delete = true, refresh = true, rememberTracks = true, subtitleSearch = true)
    /** Not reachable: a page or a player asking gets what a phone with no network gets. */
    var gone = false
    private val listed = mutableSetOf("tears-of-steel")
    override val personalList = object : PersonalList {
        override val kind = ListKind.Watchlist
        override suspend fun entries() = films.filter { it.id in listed } + Item("away", ItemType.Movie, "Agent 327", year = 2017, thumb = "p-agent-327")
        override suspend fun localFor(entry: Item) = films.firstOrNull { it.id == entry.id }
        override fun keyOf(item: Item) = item.id.takeIf { item.type == ItemType.Movie || item.type == ItemType.Show }
        override suspend fun add(key: String) { listed += key }
        override suspend fun remove(key: String) { listed -= key }
    }

    private val movies = Library("1", "סרטים", LibraryType.Movies)
    private val shows = Library("2", "סדרות", LibraryType.Shows)
    private val kids = Library("3", "ילדים", LibraryType.Movies)

    private fun film(id: String, title: String, year: Int, min: Double, seen: Boolean = false, at: Double = 0.0, art: String? = null) = Item(id, ItemType.Movie, title,
        year = year, thumb = "p-$id", art = art, durationMs = (min * 60_000).toLong(), resumeMs = (at * 60_000).toLong().takeIf { it > 0 }, playCount = if (seen) 1 else 0, libraryId = "1", libraryTitle = "סרטים")

    val films = listOf(film("charge", "Charge", 2022, 4.0), film("coffee-run", "Coffee Run", 2020, 3.0, seen = true),
        film("cosmos-laundromat-first-cycle", "Cosmos Laundromat", 2015, 12.0), film("cowboi", "Cowboi", 2025, 3.0),
        film("elephants-dream", "Elephants Dream", 2006, 11.0, at = 7.7, art = "ed"), film("glass-half", "Glass Half", 2015, 3.0),
        film("hero", "Hero", 2018, 4.0, seen = true), film("overgrown", "Overgrown", 2025, 6.0), film("singularity", "Singularity", 2025, 5.0),
        film("sintel", "Sintel", 2010, 14.8, at = 5.67, art = "sintel-sunset"), film("spring", "Spring", 2019, 7.7, seen = true),
        film("sprite-fright", "Sprite Fright", 2021, 10.0), film("tears-of-steel", "Tears of Steel", 2012, 12.2, at = 4.17, art = "tos-holo"),
        film("the-daily-dweebs", "The Daily Dweebs", 2017, 1.0), film("wing-it", "Wing It!", 2023, 4.0))

    val show = Item("caminandes", ItemType.Show, "Caminandes", year = 2013, thumb = "p-caminandes-llamigos", art = "cam-030", leafCount = 3, viewedLeafCount = 1,
        summary = "קורו הלמה מנסה לחצות את פטגוניה, וכל גדר, כביש ופינגווין עומדים לו בדרך.", genres = listOf(Tag("9", "קומדיה")), libraryId = "2", libraryTitle = "סדרות")
    private val seasons = listOf(1 to "s1", 2 to "s2").map { (n, i) -> Item(i, ItemType.Season, "Season $n", index = n, parentId = show.id, leafCount = 3, viewedLeafCount = 1) }
    private fun ep(n: Int, title: String, still: String, sec: Int, seen: Boolean = false, at: Int = 0) = Item("e$n", ItemType.Episode, title, thumb = still, art = show.art, showId = show.id,
        showTitle = show.title, showThumb = show.thumb, parentId = "s1", parentIndex = 1, index = n, durationMs = sec * 1000L, resumeMs = (at * 1000L).takeIf { it > 0 },
        playCount = if (seen) 1 else 0, libraryId = "2", libraryTitle = "סדרות", releaseDate = "2013-11-22")
    var eps = listOf(ep(1, "Llama Drama", "cam-045", 90, seen = true), ep(2, "Gran Dillama", "cam-105", 146, at = 66), ep(3, "Llamigos", "p-caminandes-llamigos", 150))

    private val people = listOf("Derek de Lint", "Sergio Hasselbaink", "Vanja Rukavina", "Denise Rebergen", "Rogier Schippers")
        .mapIndexed { i, n -> Tag("p$i", n, thumb = "cast${i + 1}") }
    private val streams = listOf(
        Track("v", TrackType.Video, "h264", colorTransfer = "bt709"),
        Track("a", TrackType.Audio, "mp3", "English", "eng", channels = 2, selected = true, label = "English (MP3 Stereo)"),
        Track("t1", TrackType.Subtitle, "srt", "עברית", "heb", label = "עברית (SRT External)", external = true, selected = true),
        Track("t2", TrackType.Subtitle, "srt", "English", "eng", label = "English (SRT)"))
    private fun full(m: Item): Item {
        val chapters = if (m.id != "sintel") emptyList() else listOf(0.0, 103.1, 148.7, 349.8, 437.2, 472.1, 678.8, 744.1, 888.0).zipWithNext()
            .mapIndexed { i, t -> Chapter(i, null, (t.first * 1000).toLong(), (t.second * 1000).toLong(), listOf("ch-15", "ch-95", "sintel-tent", "ch-232", "sintel-748", "ch-470", "ch-700", "sintel-cave")[i]) }
        return m.copy(genres = listOf(Tag("7", "מדע בדיוני")), cast = if (m.type == ItemType.Movie) people else emptyList(), chapters = chapters,
            summary = "תום רצה להיות אסטרונאוט, וסיליה רצתה לבנות רובוטים. הפרידה ביניהם נגמרה בזעם שלה על האנושות כולה. ארבעים שנה אחר כך, הדרך היחידה לתקן היא לשכתב את הזיכרון שלה.",
            versions = listOf(MediaVersion("v1", durationMs = m.durationMs, width = 1920, height = if (m.id == "sintel") 818 else 1080, container = "mkv", videoCodec = "h264", videoResolution = "1080",
                audioCodec = "mp3", audioChannels = 2, tracks = streams, file = "/films/${m.title}.mkv", sizeBytes = 580_000_000, bitrate = 6300)))
    }

    override suspend fun libraries() = listOf(movies, shows, kids)
    override suspend fun browse(library: Library, start: Int, size: Int, sort: SortBy, filter: Filter): Page<Item> {
        val all = if (library.id == "2") listOf(show) else if (library.id == "3") films.take(4) else if (filter is Filter.Person) films.filter { it.id == "tears-of-steel" } else films
        return Page(all.drop(start).take(size), all.size)
    }
    override suspend fun letters(library: Library, filter: Filter) = if (library.id != "1") emptyList()
        else films.groupBy { it.title.take(1) }.map { it.key to it.value.size }
    override suspend fun genres(library: Library) = listOf(Tag("7", "מדע בדיוני"), Tag("9", "קומדיה"))
    override suspend fun continueWatching(limit: Int) = listOf(films.first { it.id == "sintel" }, eps[1], films.first { it.id == "tears-of-steel" }, films.first { it.id == "elephants-dream" })
    override suspend fun recentlyAdded(library: Library, limit: Int) = when (library.id) {
        "1" -> listOf("sprite-fright", "charge", "spring", "wing-it").map { i -> films.first { it.id == i } }
        "2" -> listOf(show) + listOf("the-daily-dweebs", "hero", "cowboi").map { i -> films.first { it.id == i } }
        else -> emptyList()
    }
    override suspend fun item(id: String) = if (gone) throw java.io.IOException("no network") else when (id) { show.id -> show; else -> (films + eps).firstOrNull { it.id == id }?.let { full(it) } }
    override suspend fun children(id: String) = when (id) { show.id -> seasons; "s1", "s2" -> eps.filter { it.parentId == id }; else -> emptyList() }
    override suspend fun episodes(showId: String) = eps.map { it.copy(versions = full(it).versions) }
    override suspend fun search(query: String, limit: Int) = SearchResults(listOf("sintel", "elephants-dream", "tears-of-steel").map { i -> films.first { it.id == i } }, people = listOf(people[1]))
    override suspend fun setWatched(id: String, watched: Boolean) {}
    override suspend fun refresh(id: String) {}
    override suspend fun delete(id: String) {}
    override suspend fun rememberAudio(version: MediaVersion, track: Track) {}
    override suspend fun rememberSubtitle(version: MediaVersion, track: Track?) {}
    override fun imageUrl(ref: String?, width: Int, height: Int, blur: Int) = ref?.let { r -> art?.let { File(it, "$r.jpg") }?.takeIf { it.exists() }?.let { f -> "file://${f.path}" } }
    override fun themeUrl(item: Item): String? = null
    override suspend fun stream(item: Item, request: StreamRequest) = StreamSource("file:///none")
    override suspend fun stopStream(session: String) {}
    override suspend fun report(item: Item, state: PlayState, positionMs: Long, durationMs: Long) {}
}

/** The JVM has no Android key store; this one keeps the keys in memory, so saved sign-ins work in a test. */
class MemoryKeys : Provider("AndroidKeyStore", 1.0, "test") {
    init {
        put("KeyStore.AndroidKeyStore", Store::class.java.name)
        put("KeyGenerator.AES", Gen::class.java.name)
    }
    class Store : KeyStoreSpi() {
        override fun engineGetKey(alias: String, password: CharArray?) = keys[alias]
        override fun engineContainsAlias(alias: String) = alias in keys
        override fun engineLoad(s: java.io.InputStream?, p: CharArray?) {}
        override fun engineGetCertificateChain(a: String?) = null
        override fun engineGetCertificate(a: String?) = null
        override fun engineGetCreationDate(a: String?) = null
        override fun engineSetKeyEntry(a: String?, k: java.security.Key?, p: CharArray?, c: Array<out java.security.cert.Certificate>?) {}
        override fun engineSetKeyEntry(a: String?, k: ByteArray?, c: Array<out java.security.cert.Certificate>?) {}
        override fun engineSetCertificateEntry(a: String?, c: java.security.cert.Certificate?) {}
        override fun engineDeleteEntry(a: String?) {}
        override fun engineAliases() = java.util.Collections.enumeration(keys.keys)
        override fun engineSize() = keys.size
        override fun engineIsKeyEntry(a: String?) = true
        override fun engineIsCertificateEntry(a: String?) = false
        override fun engineGetCertificateAlias(c: java.security.cert.Certificate?) = null
        override fun engineStore(s: java.io.OutputStream?, p: CharArray?) {}
    }
    class Gen : javax.crypto.KeyGeneratorSpi() {
        private var alias = ""
        override fun engineInit(r: java.security.SecureRandom?) {}
        override fun engineInit(size: Int, r: java.security.SecureRandom?) {}
        override fun engineInit(p: java.security.spec.AlgorithmParameterSpec?, r: java.security.SecureRandom?) {
            alias = (p as android.security.keystore.KeyGenParameterSpec).keystoreAlias
        }
        override fun engineGenerateKey(): javax.crypto.SecretKey =
            javax.crypto.spec.SecretKeySpec(ByteArray(16) { it.toByte() }, "AES").also { keys[alias] = it }
    }
    private companion object { val keys = HashMap<String, java.security.Key>() }
}
