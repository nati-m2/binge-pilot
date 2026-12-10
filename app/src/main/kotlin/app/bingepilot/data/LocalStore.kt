package app.bingepilot.data

import java.io.File

/**
 * Data kept on the device between plays (filesDir/store, survives updates, gone with the app). One size cap
 * for everything in it ([limitMb], a setting): past it, the files least recently used go first.
 * Files are small text, grouped by kind ("enref", "subdelay", ...), one per item.
 */
class LocalStore(filesDir: File, cacheDir: File, private val limitMb: () -> Int) {
    private val root = File(filesDir, "store")

    init {
        // English sync choices lived in the cache before 2026-12-10, where Android may clear them
        File(cacheDir, "enref").listFiles()?.forEach { f ->
            val to = File(root, "enref/" + f.name)
            runCatching { to.parentFile?.mkdirs(); if (!to.exists()) f.copyTo(to); f.delete() }
        }
        // A lower cap set meanwhile, or files written past it: checked once per start, off the main thread
        Thread({ trim() }, "store-trim").start()
    }

    private fun file(kind: String, key: String) = File(root, kind + "/" + key.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".txt")

    /** The text, marking it as used (it is kept longer). */
    fun read(kind: String, key: String): String? = runCatching {
        file(kind, key).takeIf { it.exists() }?.let { it.setLastModified(System.currentTimeMillis()); it.readText() }
    }.getOrNull()

    fun write(kind: String, key: String, text: String) {
        runCatching { file(kind, key).apply { parentFile?.mkdirs() }.writeText(text) }
        trim()
    }

    fun delete(kind: String, key: String) { runCatching { file(kind, key).delete() } }

    fun has(kind: String, key: String) = file(kind, key).exists()

    /** Every file of one kind. */
    fun deleteKind(kind: String) { runCatching { File(root, kind).deleteRecursively() } }

    fun sizeBytes(): Long = root.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    fun clear() { root.deleteRecursively() }

    /** Down to the cap, oldest use first. */
    @Synchronized fun trim() = runCatching {
        val limit = limitMb() * 1024L * 1024L
        val files = root.walkBottomUp().filter { it.isFile }.toMutableList()
        var total = files.sumOf { it.length() }
        if (total <= limit) return@runCatching
        files.sortBy { it.lastModified() }
        for (f in files) { if (total <= limit) break; total -= f.length(); f.delete() }
    }
}
