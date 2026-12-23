package app.bingepilot.offline

import app.bingepilot.core.Item
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.security.MessageDigest

/**
 * The downloads on disk: a small JSON file per title and per show, the files themselves, their subtitles and
 * pictures. All of it goes with the app. No sign-ins in here.
 */
class Store(private val dir: File) {
    val saved = MutableStateFlow<List<Saved>>(emptyList())
    val shows = MutableStateFlow<List<Kept>>(emptyList())
    @Volatile var owed: List<Owed> = emptyList(); private set

    private val titles = File(dir, "items")
    private val rules = File(dir, "shows")
    private val files = File(dir, "files")
    private val subs = File(dir, "subs")
    private val pics = File(dir, "img")
    private val journal = File(dir, "journal.json")

    init { load() }

    private fun load() {
        fun read(f: File): JsonObject? = runCatching { Json.parseToJsonElement(f.readText()).jsonObject }.getOrNull()
        saved.value = titles.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f -> read(f)?.let { runCatching { saved(it) }.getOrNull() } }
            // The file may have been cleaned away from outside
            .map { if (it.done && !File(files, it.file).isFile) it.copy(done = false) else it }.sortedWith(BY_ORDER)
        shows.value = rules.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull { f -> read(f)?.let { runCatching { kept(it) }.getOrNull() } }.sortedBy { it.show.title }
        owed = runCatching { Json.parseToJsonElement(journal.readText()).jsonArray.map { owed(it.jsonObject) } }.getOrDefault(emptyList())
    }

    // Titles

    fun find(scope: String, id: String) = saved.value.firstOrNull { it.scope == scope && it.id == id }

    @Synchronized fun put(s: Saved) {
        write(File(titles, name(s.scope, s.id) + ".json"), s.json().toString())
        saved.value = (saved.value.filter { it.scope != s.scope || it.id != s.id } + s).sortedWith(BY_ORDER)
    }

    @Synchronized fun putAll(all: List<Saved>) {
        val new = all.filter { find(it.scope, it.id) == null }
        new.forEach { write(File(titles, name(it.scope, it.id) + ".json"), it.json().toString()) }
        saved.value = (saved.value + new).sortedWith(BY_ORDER)
    }

    /** Changes the record as it is now; one removed meanwhile stays removed. */
    @Synchronized fun change(scope: String, id: String, with: (Saved) -> Saved) {
        val old = find(scope, id) ?: return
        val new = with(old)
        if (new != old) put(new)
    }

    /** The record, its file and its subtitles. */
    @Synchronized fun erase(s: Saved) {
        saved.value = saved.value.filter { it.scope != s.scope || it.id != s.id }
        File(titles, name(s.scope, s.id) + ".json").delete()
        fileOf(s).delete(); partOf(s).delete()
        s.subs.forEach { subOf(it).delete() }
        trimPictures()
    }

    fun fileOf(s: Saved) = File(files, s.file)
    fun partOf(s: Saved) = File(files, s.file + ".part").also { files.mkdirs() }
    fun subOf(s: SavedSub) = File(subs, s.file).also { subs.mkdirs() }
    fun nameFor(scope: String, id: String, ext: String) = name(scope, id) + "." + ext

    /** On disk now, a part still coming included. */
    fun has(s: Saved): Long = if (s.done) fileOf(s).length() else partOf(s).length()
    fun usedBytes(): Long = files.listFiles().orEmpty().sumOf { it.length() }
    fun freeBytes(): Long = generateSequence(dir) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace ?: 0L

    // Shows

    fun show(scope: String, id: String) = shows.value.firstOrNull { it.scope == scope && it.id == id }

    @Synchronized fun put(k: Kept) {
        write(File(rules, name(k.scope, k.id) + ".json"), k.json().toString())
        shows.value = (shows.value.filter { it.scope != k.scope || it.id != k.id } + k).sortedBy { it.show.title }
    }

    @Synchronized fun erase(k: Kept) {
        shows.value = shows.value.filter { it.scope != k.scope || it.id != k.id }
        File(rules, name(k.scope, k.id) + ".json").delete()
        trimPictures()
    }

    // What the server has to be told

    /** Changes what is owed about [id]; null from [with]: nothing any more. */
    @Synchronized fun owe(scope: String, id: String, with: (Owed) -> Owed?) {
        val old = owed.firstOrNull { it.scope == scope && it.id == id }
        val new = with(old ?: Owed(scope, id))
        if (new == old) return
        owed = owed.filter { it !== old } + listOfNotNull(new)
        write(journal, JsonArray(owed.map { it.json() }).toString())
    }

    // Pictures, by the server's own name for them

    fun picture(ref: String) = File(pics, hash(ref) + ".jpg")
    fun savePicture(ref: String, bytes: ByteArray) { pics.mkdirs(); writeBytes(picture(ref), bytes) }

    private fun trimPictures() {
        val used = (saved.value.flatMap { picturesOf(it.item) } + shows.value.flatMap { picturesOf(it.show) }).map { picture(it.first).name }.toSet()
        pics.listFiles().orEmpty().filter { it.name !in used }.forEach { it.delete() }
    }

    private fun write(f: File, text: String) = writeBytes(f, text.toByteArray())

    /** Whole or not at all: the app can be ended at any moment. */
    private fun writeBytes(f: File, bytes: ByteArray) {
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    companion object {
        private val BY_ORDER = compareBy<Saved>({ it.item.showTitle ?: it.item.title }, { it.item.parentIndex ?: 0 }, { it.item.index ?: 0 })

        private fun hash(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).take(10).joinToString("") { "%02x".format(it) }
        private fun name(scope: String, id: String) = hash("$scope|$id")

        /** The pictures a title's page and cards show, with the size to keep them in. */
        fun picturesOf(m: Item): List<Pair<String, Pair<Int, Int>>> {
            val still = m.type == app.bingepilot.core.ItemType.Episode
            return listOfNotNull(m.thumb?.let { it to if (still) WIDE else POSTER }, m.showThumb?.let { it to POSTER }, m.backdropPath?.let { it to BIG })
                .distinctBy { it.first }
        }
        private val WIDE = 640 to 360
        private val POSTER = 400 to 600
        private val BIG = 1080 to 720
    }
}
