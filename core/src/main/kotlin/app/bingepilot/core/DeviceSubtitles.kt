package app.bingepilot.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Subtitles from the user's own OpenSubtitles account ([os]), ahead of the server's, on any server. Kept on this
 * device only, and acting like a download on Plex (what the player and SubPilot expect): one download per item,
 * listed as an external [Track.temporary] subtitle and selected, kept only while it stays selected.
 * Files stay in [dir] by file id, so the same subtitle again (SubPilot putting the user's back) costs no download.
 * With no result from the account, or with today's downloads used up, the server's own search is used.
 */
class DeviceSubtitles(private val real: MediaServer, private val os: OpenSubtitles, private val dir: File) : MediaServer by real {

    override val features = real.features.copy(subtitleSearch = true, subtitleIssue = null)

    private val files = File(dir, "files")
    private val items = File(dir, "items")
    private val hashes = ConcurrentHashMap<String, String>()
    private val showImdb = ConcurrentHashMap<String, String>()

    /** The download attached to an item ([selected]: the subtitle in use). */
    private data class Attached(val fileId: Long, val lang: String, val selected: Boolean, val name: String)

    // Searching

    override suspend fun searchSubtitles(item: Item, language: String): List<SubtitleResult> {
        val own = if (os.usedUp) null else runCatching { SubTries.search(item, language, "the user's OpenSubtitles account") { how -> searchOwn(item, language, how) } }.getOrNull()
        if (os.usedUp) SubTries.note(item, USED_UP)
        if (!own.isNullOrEmpty()) return own
        return if (real.features.subtitleSearch) real.searchSubtitles(item, language) else own.orEmpty()
    }

    private suspend fun searchOwn(item: Item, language: String, how: (String) -> Unit): List<SubtitleResult> = withContext(Dispatchers.IO) {
        val lang = language.lowercase().take(2)
        val episode = item.type == ItemType.Episode
        val show = if (episode && item.imdbId == null) item.showId?.let { showImdb(it) } else null
        val byId = item.imdbId != null || show != null
        how(item.imdbId?.let { "IMDb id $it" } ?: show?.let { "the show's IMDb id $it" } ?: "by words, with no IMDb id for it on the server")
        val q = OpenSubtitles.Query(
            language = lang,
            imdbId = item.imdbId,
            parentImdbId = show,
            season = if (episode) item.parentIndex else null,
            episode = if (episode) item.index else null,
            text = if (byId) null else (if (episode) item.showTitle else item.title),
            movieHash = item.version?.let { hashOf(it) },
        )
        os.search(q).map { f ->
            SubtitleResult(
                id = "$PREFIX${f.fileId}", name = f.release, languageCode = f.language ?: lang, provider = "OpenSubtitles",
                score = f.downloads, hearingImpaired = f.hearingImpaired, sourceKey = "$SOURCE${f.fileId}",
                perfectMatch = f.hashMatch, listed = if (byId) true else null,
            )
        }
    }

    private suspend fun showImdb(showId: String): String? =
        showImdb[showId] ?: real.item(showId)?.imdbId?.also { showImdb[showId] = it }

    /** The file's OpenSubtitles hash, read from the server with two small range requests; null: not readable. */
    private fun hashOf(v: MediaVersion): String? {
        hashes[v.id]?.let { return it }
        val size = v.sizeBytes ?: return null
        val url = real.fileUrl(v) ?: return null
        return runCatching { MovieHash.of(size) { at, n -> range(url, at, n) } }.getOrNull()?.also { hashes[v.id] = it }
    }

    private fun range(url: String, at: Long, n: Int): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 5_000; c.readTimeout = 8_000
            c.setRequestProperty("Range", "bytes=$at-${at + n - 1}")
            // A server that ignores the range would send the whole file
            if (c.responseCode != 206) return ByteArray(0)
            // Not readNBytes: Android has it only from 13 (the Shield runs 11)
            val out = ByteArray(n)
            var got = 0
            c.inputStream.use { s -> while (got < n) { val r = s.read(out, got, n - got); if (r < 0) break; got += r } }
            return if (got == n) out else out.copyOf(got)
        } finally { c.disconnect() }
    }

    // Downloading

    override suspend fun downloadSubtitle(item: Item, result: SubtitleResult): Track? {
        val fileId = ownId(result.id) ?: run {
            // The server's download replaces this device's, as one download replaces another
            withContext(Dispatchers.IO) { File(items, key(item.id)).delete() }
            return real.downloadSubtitle(item, result)
        }
        return SubTries.download(item, result) { downloadOwn(item, result, fileId) }
            .also { if (it == null && os.usedUp) SubTries.note(item, USED_UP) }
    }

    private suspend fun downloadOwn(item: Item, result: SubtitleResult, fileId: Long): Track? {
        val lang = (result.languageCode ?: "").lowercase().take(2)
        val ok = withContext(Dispatchers.IO) {
            val f = fileOf(fileId)
            if (f.isFile) { f.setLastModified(System.currentTimeMillis()); return@withContext true }
            val bytes = os.download(fileId) ?: return@withContext false
            files.mkdirs()
            val tmp = File(files, "$fileId.tmp")
            tmp.writeBytes(bytes)
            tmp.renameTo(f).also { trim() }
        }
        if (!ok) return null
        val a = Attached(fileId, lang, true, result.name)
        withContext(Dispatchers.IO) { save(item.id, a) }
        return a.track(item.id)
    }

    override suspend fun removeSubtitle(item: Item, track: Track): Boolean {
        val (itemId, _) = ownTrack(track.id) ?: return real.removeSubtitle(item, track)
        withContext(Dispatchers.IO) { File(items, key(itemId)).delete() }
        return true
    }

    override suspend fun rememberSubtitle(version: MediaVersion, track: Track?) {
        val own = track?.let { ownTrack(it.id) }
        val itemId = own?.first ?: version.tracks.firstNotNullOfOrNull { t -> ownTrack(t.id)?.first }
        if (own != null) {
            withContext(Dispatchers.IO) { load(own.first)?.let { save(own.first, it.copy(selected = true)) } }
            return
        }
        // Another subtitle chosen: like on Plex, the download is gone
        if (itemId != null) withContext(Dispatchers.IO) { File(items, key(itemId)).delete() }
        real.rememberSubtitle(version, track)
    }

    override fun subtitleUrl(track: Track): String? {
        val (_, fileId) = ownTrack(track.id) ?: return real.subtitleUrl(track)
        return fileOf(fileId).takeIf { it.isFile }?.toURI()?.toString()
    }

    // The item as the server has it, with this device's download added

    override suspend fun item(id: String): Item? {
        val it = real.item(id) ?: return null
        val a = withContext(Dispatchers.IO) { load(id) }?.takeIf { fileOf(it.fileId).isFile } ?: return it
        val v = it.version ?: return it
        val others = v.tracks.filter { t -> ownTrack(t.id) == null }
            .map { t -> if (a.selected && t.type == TrackType.Subtitle) t.copy(selected = false) else t }
        return it.copy(versions = listOf(v.copy(tracks = others + a.track(id))) + it.versions.drop(1))
    }

    override suspend fun stream(item: Item, request: StreamRequest): StreamSource {
        val s = real.stream(item, request)
        val own = request.version.tracks.mapNotNull { t -> subtitleUrl(t)?.takeIf { ownTrack(t.id) != null }?.let { t.id to it } }
        return if (own.isEmpty()) s else s.copy(subtitleUrls = s.subtitleUrls + own)
    }

    private fun Attached.track(itemId: String) = Track(
        id = "$PREFIX$itemId:$fileId", type = TrackType.Subtitle, codec = "srt",
        language = runCatching { Locale(lang).getDisplayLanguage(Locale.ENGLISH) }.getOrNull()?.takeIf { it.isNotEmpty() },
        languageCode = lang.ifEmpty { null }, title = name, external = true, temporary = true, selected = selected,
        sourceKey = "$SOURCE$fileId",
    )

    // Files

    private fun fileOf(fileId: Long) = File(files, "$fileId.srt")

    private fun save(itemId: String, a: Attached) {
        items.mkdirs()
        File(items, key(itemId)).writeText(listOf(a.fileId, a.lang, a.selected, a.name.replace('\n', ' ')).joinToString("\t"))
    }

    private fun load(itemId: String): Attached? = runCatching {
        val p = File(items, key(itemId)).takeIf { it.isFile }?.readText()?.split('\t', limit = 4) ?: return null
        Attached(p[0].toLong(), p[1], p[2].toBoolean(), p.getOrElse(3) { "" })
    }.getOrNull()

    /** Keeps the newest [KEEP] files and item records. */
    private fun trim() {
        for (d in listOf(files, items)) {
            val all = d.listFiles()?.sortedByDescending { it.lastModified() } ?: continue
            all.drop(KEEP).forEach { it.delete() }
        }
    }

    companion object {
        const val PREFIX = "os:"
        /** Like a Plex stream key, so [SubtitleIndex.fileId] reads the file number from it. */
        private const val SOURCE = "opensubtitles/"
        private const val KEEP = 300
        private const val USED_UP = "the user's OpenSubtitles account: today's downloads are used up"

        private fun ownId(id: String): Long? = id.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.toLongOrNull()

        /** (item id, file id) of a track this class made: "os:<item>:<file>". */
        fun ownTrack(id: String): Pair<String, Long>? {
            if (!id.startsWith(PREFIX)) return null
            val rest = id.removePrefix(PREFIX)
            val file = rest.substringAfterLast(':', "").toLongOrNull() ?: return null
            return rest.substringBeforeLast(':') to file
        }

        /** A file name for an item id (ids may hold '/'). */
        private fun key(itemId: String) = itemId.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }.joinToString("") +
            "-" + Integer.toHexString(itemId.hashCode())
    }
}
