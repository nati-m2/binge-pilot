package app.bingepilot.offline

import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.Marker
import app.bingepilot.core.MarkerType
import app.bingepilot.core.Track
import app.bingepilot.core.TrackType
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type

/** The window of episodes, and the records on disk. */
class StoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun ep(n: Int, season: Int = 1, seen: Boolean = false, at: Long? = null) =
        Item("e$season-$n", ItemType.Episode, "Episode $n", showId = "s", parentIndex = season, index = n, durationMs = 100_000, resumeMs = at, playCount = if (seen) 1 else 0)
    private fun saved(m: Item, byHand: Boolean = false, done: Boolean = true) = Saved("srv/me", m, byHand, 0, "${m.id}.mkv", 10, done)
    private fun ids(all: List<Item>) = all.joinToString(" ") { it.id.removePrefix("e1-") }

    @Test fun nextOnes() {
        val fresh = (1..6).map { ep(it) }
        assertEquals("1 2 3", ids(window(fresh, 3)))
        assertEquals("3 4 5", ids(window((1..6).map { ep(it, seen = it < 3) }, 3)))
        // In the middle of one: from it
        assertEquals("4 5", ids(window((1..6).map { ep(it, seen = it < 3, at = if (it == 4) 5_000 else null) }, 2)))
        // An old one missed is not the next one
        assertEquals("5 6", ids(window((1..6).map { ep(it, seen = it != 2 && it < 5) }, 5)))
        // The last was watched: what was left behind
        assertEquals("2", ids(window((1..6).map { ep(it, seen = it != 2) }, 5)))
        assertEquals("", ids(window((1..6).map { ep(it, seen = true) }, 5)))
        assertEquals("", ids(window(fresh, 0)))
        // Into the next season; specials stay out while there is anything else
        val two = listOf(ep(1, season = 0), ep(1, seen = true), ep(2), ep(1, season = 2))
        assertEquals(listOf("e1-2", "e2-1"), window(two, 5).map { it.id })
        assertEquals(listOf("e0-1"), window(two.take(1), 5).map { it.id })
    }

    @Test fun moving() {
        val before = (1..8).map { ep(it) }
        val have = before.take(5).map { saved(it) }
        assertTrue(steps(before, have, 5, null).run { fetch.isEmpty() && drop.isEmpty() })
        // Two watched: two go, two come
        val after = (1..8).map { ep(it, seen = it <= 2) }
        val s = steps(after, have, 5, null)
        assertEquals("6 7", ids(s.fetch)); assertEquals("1 2", ids(s.drop.map { it.item }))
        // The one on screen and those asked for by hand stay
        assertEquals("2", ids(steps(after, have, 5, "e1-1").drop.map { it.item }))
        assertEquals("2", ids(steps(after, listOf(saved(before[0], byHand = true)) + have.drop(1), 5, null).drop.map { it.item }))
        // A smaller window lets go of the far end
        assertEquals("3 4 5", ids(steps(before, have, 2, null).drop.map { it.item }))
        // The server said nothing, or no longer has an unwatched one: nothing is lost
        assertTrue(steps(emptyList(), have, 5, null).run { fetch.isEmpty() && drop.isEmpty() })
        assertTrue(steps(before.drop(1), have, 5, null).drop.isEmpty())
        assertTrue(steps(before, have, 0, null).run { fetch.isEmpty() && drop.isEmpty() })
    }

    @Test fun over() {
        val m = ep(1).copy(durationMs = null)
        assertFalse(isOver(m, 89_000, 100_000)); assertTrue(isOver(m, 90_000, 100_000)); assertFalse(isOver(m, 90_000, 0))
        val credits = m.copy(markers = listOf(Marker(MarkerType.Credits, 5_000, 9_000), Marker(MarkerType.Credits, 80_000, 99_000)))
        assertFalse(isOver(credits, 79_000, 100_000)); assertTrue(isOver(credits, 80_000, 100_000))
        assertTrue(watchedTo(m, 95_000, 100_000).isWatched)
        assertEquals(40_000L, watchedTo(m, 40_000, 100_000).resumeMs)
        assertEquals(m, watchedTo(m, 3_000, 100_000))
        assertTrue(marked(m, true).isWatched); assertFalse(marked(m.copy(playCount = 2, resumeMs = 5), false).run { isWatched || resumeMs != null })
    }

    // Every field different from its default, so one left out of the JSON or put in another's place is seen
    private var n = 0
    private fun value(t: Type): Any? = when {
        t == String::class.java -> "text ${++n} \"שלום\""
        t == Int::class.java || t == Int::class.javaObjectType -> ++n
        t == Long::class.java || t == Long::class.javaObjectType -> (++n).toLong() shl 33
        t == Double::class.java || t == Double::class.javaObjectType -> ++n + 0.5
        t == Boolean::class.java || t == Boolean::class.javaObjectType -> true
        t is ParameterizedType -> listOf(value(t.actualTypeArguments[0]), value(t.actualTypeArguments[0]))
        t is java.lang.reflect.WildcardType -> value(t.upperBounds[0])
        (t as Class<*>).isEnum -> t.enumConstants!!.last()
        else -> full(t)
    }
    private fun full(c: Class<*>): Any {
        val f = c.declaredFields.filter { !Modifier.isStatic(it.modifiers) }
        val make = c.constructors.first { it.parameterCount == f.size }
        return make.newInstance(*f.map { value(it.genericType) }.toTypedArray())
    }

    @Test fun nothingLost() {
        repeat(2) {
            val s = full(Saved::class.java) as Saved
            assertEquals(s, saved(kotlinx.serialization.json.Json.parseToJsonElement(s.json().toString()) as kotlinx.serialization.json.JsonObject))
            val k = full(Kept::class.java) as Kept
            assertEquals(k, kept(kotlinx.serialization.json.Json.parseToJsonElement(k.json().toString()) as kotlinx.serialization.json.JsonObject))
            val o = full(Owed::class.java) as Owed
            assertEquals(o, owed(o.json())); assertEquals(o.copy(mark = false), owed(o.copy(mark = false).json())); assertEquals(null, owed(Owed("a", "b").json()).mark)
        }
        assertEquals(saved(ep(1)), saved(saved(ep(1)).json()))
    }

    @Test fun onDisk() {
        val dir = tmp.newFolder()
        val a = Store(dir)
        val one = saved(ep(1).copy(thumb = "/pic/1")).copy(subs = listOf(SavedSub(Track("t", TrackType.Subtitle), "t.srt")))
        a.put(one); a.put(saved(ep(2), done = false)); a.put(Kept("srv/me", Item("s", ItemType.Show, "Show"), emptyList(), listOf(ep(1)), 5))
        a.partOf(one).renameTo(a.fileOf(one)); a.fileOf(one).also { it.parentFile!!.mkdirs(); it.writeText("film") }; a.subOf(one.subs[0]).writeText("sub")
        a.savePicture("/pic/1", ByteArray(3)); a.savePicture("/pic/none", ByteArray(3))
        a.owe("srv/me", "e1-1") { it.copy(posMs = 5) }; a.owe("srv/me", "x") { it.copy(over = true) }; a.owe("srv/me", "x") { null }

        val b = Store(dir)
        assertEquals(a.saved.value, b.saved.value); assertEquals(a.shows.value, b.shows.value)
        assertEquals(listOf(Owed("srv/me", "e1-1", posMs = 5)), b.owed); assertEquals(4L, b.usedBytes())
        // A change to one that was removed meanwhile brings nothing back
        b.erase(one); b.change("srv/me", one.id) { it.copy(done = true) }
        assertEquals(listOf("e1-2"), b.saved.value.map { it.id })
        assertFalse(b.fileOf(one).exists()); assertFalse(b.subOf(one.subs[0]).exists()); assertFalse(b.picture("/pic/1").exists()); assertFalse(b.picture("/pic/none").exists())
        assertEquals(1, Store(dir).saved.value.size)
    }

    /** Cleaned away from outside, or a broken record: the rest stays, and the missing file is brought again. */
    @Test fun damaged() {
        val dir = tmp.newFolder()
        val a = Store(dir); a.put(saved(ep(1))); a.put(saved(ep(2)))
        dir.resolve("items").listFiles()!!.first { "e1-2" in it.readText() }.writeText("{")
        val b = Store(dir)
        assertEquals(listOf("e1-1"), b.saved.value.map { it.id }); assertFalse(b.saved.value[0].done)
    }
}
