package app.bingepilot.offline

import app.bingepilot.core.Item
import app.bingepilot.core.MarkerType

// The sliding window of a show, and when an episode counts as watched. Plain functions, tested on their own.

private val Item.started get() = (resumeMs ?: 0) > 0 && !isWatched

/**
 * The next [n] unwatched episodes of a show, given [all] of them in order: from the one in the middle of being
 * watched, else after the last one watched, else from the first. Specials (season 0) only where there is nothing else.
 */
fun window(all: List<Item>, n: Int): List<Item> {
    val eps = all.filter { it.parentIndex != 0 }.ifEmpty { all }
    val from = eps.indexOfFirst { it.started }.takeIf { it >= 0 } ?: (eps.indexOfLast { it.isWatched } + 1)
    // The last one was watched, but not everything before it
    return eps.drop(from).filter { !it.isWatched }.ifEmpty { eps.filter { !it.isWatched } }.take(n.coerceAtLeast(0))
}

fun ofSeason(all: List<Item>, s: Item) = all.filter { it.parentId == s.id }.ifEmpty { all.filter { it.parentId == null && it.parentIndex != null && it.parentIndex == s.index } }

class Steps(val fetch: List<Item>, val drop: List<Saved>)

/**
 * What a show's rule does now: [all] its episodes as the server has them (none: it said nothing, so nothing is done),
 * [have] what is here, [playing] the one on screen, [among] the episodes the rule goes through (a season, or all). Never removes what the user downloaded by hand, nor an unwatched
 * episode the server no longer has.
 */
fun steps(all: List<Item>, have: List<Saved>, keep: Int, playing: String?, among: List<Item> = all): Steps {
    if (among.isEmpty() || keep <= 0) return Steps(emptyList(), emptyList())
    val want = window(among, keep).map { it.id }.toSet()
    val onServer = all.associateBy { it.id }
    return Steps(
        fetch = all.filter { e -> e.id in want && have.none { it.id == e.id } },
        drop = have.filter { !it.byHand && it.id != playing && it.id !in want && (it.id in onServer || it.item.isWatched) },
    )
}

/** Watched to its end: 90% of it, as the servers count, or into its closing credits. */
fun isOver(m: Item, posMs: Long, durMs: Long): Boolean {
    val len = durMs.takeIf { it > 0 } ?: m.durationMs ?: return false
    if (len <= 0) return false
    val credits = m.markers.filter { it.type == MarkerType.Credits && it.startMs > len / 2 }.minOfOrNull { it.startMs }
    return posMs >= len * 9 / 10 || credits != null && posMs >= credits
}

/** [m] after watching to [posMs]. */
fun watchedTo(m: Item, posMs: Long, durMs: Long): Item = when {
    isOver(m, posMs, durMs) -> m.copy(playCount = maxOf(1, m.playCount ?: 0), resumeMs = null)
    posMs >= FROM_START -> m.copy(resumeMs = posMs)
    else -> m
}

fun marked(m: Item, watched: Boolean): Item = m.copy(playCount = if (watched) maxOf(1, m.playCount ?: 0) else 0, resumeMs = null)

/** Less than this is a look at its beginning, not watching. */
internal const val FROM_START = 10_000L
