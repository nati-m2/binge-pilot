package app.bingepilot.core

import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * The last subtitle searches, kept on the device until the next report is sent, to tell whether the app looked for
 * what it should have: the title as the server names it, what was asked and by which id, every result with what became
 * of it, and the steps of each SubPilot run. It holds titles and release names (the send screen says so), and no file path.
 */
object SubTries {
    /** Titles kept, notes of each, results of a search. */
    private const val TITLES = 10
    private const val NOTES = 40
    private const val RESULTS = 15

    private class Note(val at: Long, val text: String)
    private class Case(var head: String, val notes: MutableList<Note> = mutableListOf())

    private var file: File? = null
    /** By item, the last one touched at the end; null: not read from [file] yet. */
    private var cases: LinkedHashMap<String, Case>? = null

    fun start(dir: File) = synchronized(this) { file = File(dir, "subtitle-tries.tsv"); cases = null }

    fun clear() = synchronized(this) { cases = null; file?.delete(); Unit }

    /** One line about [item] (more lines: indented under it). Never fails: nothing depends on it. */
    fun note(item: Item, text: String) { runCatching { synchronized(this) { add(item, flat(text)) } } }

    private fun add(item: Item, text: String) {
        val f = file ?: return
        val all = cases ?: load(f).also { cases = it }
        // Two servers may use one id
        val key = line("${item.id}|${item.showTitle}|${item.title}")
        val c = all.remove(key) ?: Case("")
        all[key] = c
        // An item from a list knows less than the full one
        flat(head(item)).let { if (it.length > c.head.length) c.head = it }
        // The window, SubPilot and sync each search: the same results are listed once
        val again = '\n' in text && c.notes.any { it.text == text }
        c.notes += Note(System.currentTimeMillis(), if (again) text.substringBefore('\n') + " (the same as before)" else text)
        while (c.notes.size > NOTES) c.notes.removeAt(0)
        while (all.size > TITLES) all.remove(all.keys.first())
        f.writeText(buildString {
            all.forEach { (k, v) ->
                append("#\t").append(k).append('\t').append(line(v.head)).append('\n')
                v.notes.forEach { n -> append(n.at).append('\t').append(line(n.text)).append('\n') }
            }
        })
    }

    private fun flat(s: String) = s.replace('\t', ' ').replace('\r', ' ')

    /** One line of the file: a new line inside is kept as [NEWLINE]. */
    private fun line(s: String) = flat(s).replace('\n', NEWLINE)
    private const val NEWLINE = '\u0001'

    private fun load(f: File): LinkedHashMap<String, Case> {
        val all = LinkedHashMap<String, Case>()
        var c: Case? = null
        runCatching { f.readLines() }.getOrDefault(emptyList()).forEach { l ->
            val p = l.replace(NEWLINE, '\n').split('\t')
            if (p[0] == "#" && p.size == 3) c = Case(p[2]).also { all[l.split('\t')[1]] = it }
            else if (p.size == 2) p[0].toLongOrNull()?.let { at -> c?.notes?.add(Note(at, p[1])) }
        }
        return all
    }

    /**
     * Runs [block], one search at [where], and notes it. The block tells how the title was looked up (by which id);
     * a failure is noted and goes on to the caller.
     */
    suspend fun search(item: Item, language: String, where: String,
                       block: suspend (how: (String) -> Unit) -> List<SubtitleResult>): List<SubtitleResult> {
        var how = ""
        val found = noted(item, { "search $language at $where$how" }) { block { how = ", $it" } }
        runCatching { results(item, found) }.onSuccess { note(item, "search $language at $where$how: $it") }
        return found
    }

    /** Runs [block], the download of [r], and notes what came of it. */
    suspend fun download(item: Item, r: SubtitleResult, block: suspend () -> Track?): Track? {
        val t = noted(item, { "download ${short(r.name)}" }, block)
        note(item, "download ${short(r.name)}: ${if (t != null) "done" else "nothing came"}")
        return t
    }

    private suspend fun <T> noted(item: Item, what: () -> String, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        note(item, "${what()}: failed, ${why(e)}")
        throw e
    }

    fun why(e: Throwable) = short(e.toString().substringAfterLast("Exception: ").replace('\n', ' '))

    fun short(name: String) = name.trim().let { if (it.length > 120) it.take(119) + "…" else it }

    /** Every result as the app takes it: shown or hidden and why, listed under the title's id or not, our score. */
    private fun results(item: Item, found: List<SubtitleResult>): String {
        if (found.isEmpty()) return "no results"
        val file = item.version?.file
        val names = SubMatch.names(item, file)
        val another = found.filter { SubMatch.otherTitle(it, names) }.toSet()
        val others = SubMatch.others(item, found, file)
        val score = SubScore.score(found, file, names).associate { it.result to SubScore.percent(it.p) }
        fun state(r: SubtitleResult) = when (r) { in another -> "hidden, another title"; in others -> "another episode"; else -> "ours" }
        val lines = found.sortedBy { if (it in another) 2 else if (it in others) 1 else 0 }.take(RESULTS).map { r ->
            "\n" + listOfNotNull(state(r), "${score[r]}%".takeIf { r !in another },
                when (r.listed) { true -> "under the id"; false -> "not under the id"; null -> null },
                "file hash".takeIf { r.perfectMatch }, "SDH".takeIf { r.hearingImpaired }).joinToString(" · ") + ": " + short(r.name)
        }
        return "${found.size} result${if (found.size == 1) "" else "s"}, ${another.size} of another title" + lines.joinToString("") +
            (if (found.size > RESULTS) "\n… and ${found.size - RESULTS} more" else "")
    }

    /** The title as the server names it, its id there, and the names results are compared with. */
    private fun head(m: Item): String {
        val ep = m.type == ItemType.Episode
        fun number(s: Int?, e: Int?) = "S${s ?: "?"}E${e ?: "?"}"
        val title = if (ep) listOf(m.showTitle ?: "?", number(m.parentIndex, m.index), m.title).joinToString(" · ")
            else m.title + (m.year?.let { " ($it)" } ?: "")
        // Not as an address: the report hides every host
        val id = m.externalId?.let { g ->
            "id on the server: " + short(g.replace("://", " ")) + if (g.startsWith("local://") || "agents.none" in g) " (not matched to any title)" else ""
        }
        val own = listOfNotNull(if (ep) m.showTitle else m.title, m.originalTitle)
        val names = SubMatch.names(m)
        // The folder's name may be anything (a person's): only one that shares a word with the title
        val (told, hidden) = names.mapNotNull { it.title }.distinct().partition { t -> t in own || own.any { SubMatch.mentionsTitle(t, it) == true } }
        val compared = "compared with: " + (told.map(::short) + listOfNotNull("the file's folder (another name, left out)".takeIf { hidden.isNotEmpty() })).joinToString(", ") +
            if (ep) " · " + names.map { number(it.season, it.episode) }.distinct().joinToString(" or ") else ""
        return listOfNotNull(short(title), id, compared).joinToString("\n")
    }

    /** The report's section. */
    fun text(): String = synchronized(this) {
        val all = cases ?: file?.let { f -> load(f).also { cases = it } }
        if (all.isNullOrEmpty()) return "None since the last report."
        val time = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.ROOT)
        buildString {
            appendLine("The last title first. \"Under the id\": OpenSubtitles lists the file for this title's IMDb id.")
            appendLine("A search or download outside a SubPilot run is the user's own, the window's or the sync's.")
            all.values.reversed().forEach { c ->
                appendLine()
                appendLine(c.head.replace("\n", "\n  "))
                c.notes.forEach { n -> appendLine("  ${time.format(java.util.Date(n.at))} ${n.text.replace("\n", "\n      ")}") }
            }
        }.trimEnd()
    }
}
