package app.bingepilot.data

import java.io.File

/**
 * Data kept on the device between plays (filesDir/store, survives updates, gone with the app). One size cap
 * for everything in it ([limitMb], a setting): past it, the files least recently used go first.
 * Files are small text, grouped by kind ("enref", "subdelay", ...), one per item: "<key>.txt", or, for the [NAMED]
 * kinds, "<what it is>.<key>.txt", so a file can be told without the server's database. The key alone finds it.
 */
class LocalStore(filesDir: File, cacheDir: File, private val limitMb: () -> Int) {
    private val root = File(filesDir, "store")

    init {
        // English sync choices lived in the cache in older versions, where Android may clear them
        File(cacheDir, "enref").listFiles()?.forEach { f ->
            val to = File(root, "enref/" + f.name)
            runCatching { to.parentFile?.mkdirs(); if (!to.exists()) f.copyTo(to); f.delete() }
        }
        // A lower cap set meanwhile, or files written past it: checked once per start, off the main thread
        Thread({ trim() }, "store-trim").start()
    }

    /** A file is not read while it gets its name. */
    private val naming = Any()

    private fun end(key: String) = key.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".txt"

    /** The file of [key], under its name if it has one (a key has no dot, so only its own file ends so). */
    private fun file(kind: String, key: String): File {
        val dir = File(root, kind); val plain = File(dir, end(key))
        if (kind !in NAMED || plain.exists()) return plain
        return dir.list()?.firstOrNull { it.endsWith("." + plain.name) }?.let { File(dir, it) } ?: plain
    }

    /** The text, marking it as used (it is kept longer). */
    fun read(kind: String, key: String): String? = synchronized(naming) { runCatching {
        file(kind, key).takeIf { it.exists() }?.let { it.setLastModified(System.currentTimeMillis()); it.readText() }
    }.getOrNull() }

    /** [name]: what the file holds, for the [NAMED] kinds; fit for a file name. */
    fun write(kind: String, key: String, text: String, name: String? = null) {
        synchronized(naming) {
            runCatching { file(kind, key).apply { parentFile?.mkdirs() }.writeText(text) }
            name?.let { name(kind, key, it) }
        }
        trim()
    }

    /** Gives the file of [key] its name, in place of the one it has; where that can't be, it stays as it was. */
    fun name(kind: String, key: String, name: String) = synchronized(naming) {
        val f = file(kind, key); val to = File(f.parentFile, name + "." + end(key))
        if (kind in NAMED && f != to && f.exists()) f.renameTo(to)
    }

    fun delete(kind: String, key: String) { synchronized(naming) { runCatching { file(kind, key).delete() } } }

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

    private companion object {
        /** Kinds whose files say what they are: the AI translations. */
        val NAMED = setOf("mt")
    }
}
