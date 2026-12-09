package app.bingepilot.data

import androidx.compose.runtime.mutableStateOf
import app.bingepilot.core.Item
import app.bingepilot.core.PersonalList
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** A list entry and, when the server has it, the local item. */
data class WatchItem(val remote: Item, val local: Item?)

/** Personal list cache plus add/remove; [keys] drives bookmark icons across screens. */
class WatchlistRepo(private val api: () -> PersonalList?) {
    /** List keys of the entries; null until first loaded. */
    val keys = mutableStateOf<Set<String>?>(null)

    val available get() = api() != null

    /** Forget the cache (another server was connected). */
    fun reset() { keys.value = null }

    suspend fun load(): List<WatchItem> {
        val list = api() ?: return emptyList()
        val remote = list.entries()
        keys.value = remote.map { it.id }.toSet()
        // Match each entry to the local library; a few requests at a time
        val gate = Semaphore(4)
        return coroutineScope {
            remote.map { r ->
                async { WatchItem(r, gate.withPermit { runCatching { list.localFor(r) }.getOrNull() }) }
            }.awaitAll()
        }
    }

    /** Whether a local item can be listed, and whether it is. */
    fun keyOf(m: Item): String? = api()?.keyOf(m)
    fun contains(m: Item): Boolean = keyOf(m)?.let { keys.value?.contains(it) } == true

    /** Adds or removes; returns the new state. */
    suspend fun toggle(m: Item): Boolean {
        val key = keyOf(m) ?: return false
        return setByKey(key, !contains(m))
    }

    suspend fun setByKey(key: String, on: Boolean): Boolean {
        val list = api() ?: return !on
        if (on) list.add(key) else list.remove(key)
        val cur = keys.value.orEmpty()
        keys.value = if (on) cur + key else cur - key
        return on
    }

    /** Fills [keys] once so bookmark icons are right without visiting Home first. */
    suspend fun ensureKeys() {
        if (keys.value != null) return
        val list = api() ?: return
        keys.value = runCatching { list.entries().map { it.id }.toSet() }.getOrNull()
    }
}
