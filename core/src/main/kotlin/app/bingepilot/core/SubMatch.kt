package app.bingepilot.core

/**
 * Whether a subtitle search result belongs to this movie or episode, from its release name. Providers
 * return results tagged to the wrong title, same-name shows, or loose matches when nothing fits.
 */
object SubMatch {
    enum class Fit { Yes, Other, Unknown }

    private val YEAR = Regex("""\b(19|20)\d{2}\b""")
    private val STOP = setOf("the", "and", "you", "are", "for", "with")

    private fun words(t: String) = t.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length >= 3 || it.any(Char::isDigit) }

    /** A word of 3+ letters (or digits) from the title appears in the name. Null: the title has none. */
    fun mentionsTitle(name: String, title: String): Boolean? {
        val all = words(title)
        val want = all.filter { it !in STOP }.ifEmpty { all }
        if (want.isEmpty()) return null
        val have = words(name).toSet()
        return want.any { it in have }
    }

    /**
     * [title]: the show for an episode, else the movie. [season]/[episode]: null for a movie.
     * Other: the name says another episode, a series for a movie, or is a release name (episode mark or
     * year) without a word of the title. A file-hash match is always Yes. Names that say little (often
     * Hebrew titles with no mark) are Unknown and are never hidden.
     */
    fun fit(item: Item, r: SubtitleResult, file: String? = fileOf(item)): Fit = fit(r.name, names(item, file), r.perfectMatch)

    /** One way to name the title: the show or movie, and an episode's numbers. */
    data class Name(val title: String?, val season: Int?, val episode: Int?)

    /**
     * The generic names of [item]: the server's title and numbers, and what the file's path says (the show's
     * folder; "Season 02 ... Episode 01"). A server can number or name a show unlike the subtitles: a friend's
     * Slime S2E1 got 1% for every English result (2026-12-13).
     */
    fun names(item: Item, file: String? = fileOf(item)): List<Name> {
        val ep = item.type == ItemType.Episode
        val titles = mutableListOf(if (ep) item.showTitle else item.title)
        if (!ep) titles += item.originalTitle
        val numbers = mutableListOf(if (ep) item.parentIndex to item.index else null to null)
        val parts = file?.split('/', '\\')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (ep && parts.isNotEmpty()) {
            // The show's folder: the first above the file that is not a season folder
            parts.dropLast(1).asReversed().firstOrNull { !SEASON_DIR.matches(it) }?.let { titles += FOLDER_EXTRA.replace(it, " ").trim() }
            (RefPick.episode(parts.last()) ?: PATH_NUMBERS.find(parts.takeLast(2).joinToString(" "))
                ?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() })?.let { numbers += it }
        }
        val ts = titles.filterNotNull().filter { it.isNotBlank() }.distinct().ifEmpty { listOf(null) }
        return ts.flatMap { t -> numbers.distinct().map { (s, e) -> Name(t, s, e) } }
    }

    /** The best fit by any of [names]. */
    fun fit(name: String, names: List<Name>, perfectMatch: Boolean = false): Fit {
        val fits = names.map { fit(name, it.title, it.season, it.episode, perfectMatch) }
        return when { fits.isEmpty() -> Fit.Unknown; Fit.Yes in fits -> Fit.Yes; Fit.Unknown in fits -> Fit.Unknown; else -> Fit.Other }
    }

    /**
     * The results of another title. None when every result would be: then it is the server's names that are
     * off, not the results (the order and the audio referee decide).
     */
    fun others(item: Item, results: List<SubtitleResult>, file: String? = fileOf(item)): Set<SubtitleResult> {
        val n = names(item, file)
        val other = results.filter { fit(it.name, n, it.perfectMatch) == Fit.Other }.toSet()
        return if (other.size == results.size) emptySet() else other
    }

    /** Results per the setting: "hide" drops other titles' results, "dim" moves them to the end. */
    fun arrange(item: Item, results: List<SubtitleResult>, mode: String): List<Pair<SubtitleResult, Boolean>> {
        val other = others(item, results)
        val tagged = results.map { it to (it in other) }
        return if (mode == "hide") tagged.filter { !it.second } else tagged.filter { !it.second } + tagged.filter { it.second }
    }

    private fun fileOf(item: Item) = item.versions.firstNotNullOfOrNull { it.file }

    private val SEASON_DIR = Regex("""(?i)(season|series|staffel|saison|temporada|stagione)?\s*\d{1,3}|s\d{1,3}|specials?""")
    private val FOLDER_EXTRA = Regex("""\(\d{4}\)|\[[^\]]*]|\{[^}]*\}""")
    private val PATH_NUMBERS = Regex("""(?i)\bseason\s*(\d{1,2})\b.*?\b(?:episode|ep)\.?\s*(\d{1,3})\b""")

    fun fit(name: String, title: String?, season: Int?, episode: Int?, perfectMatch: Boolean = false): Fit {
        if (perfectMatch) return Fit.Yes
        val ep = RefPick.episode(name)
        val isEpisode = season != null && episode != null
        if (ep != null && isEpisode && ep != season to episode) return Fit.Other
        if (ep != null && !isEpisode) return Fit.Other
        // Release names start with the show: the words before the episode mark must be mostly the title's
        // ("Killing.Eve.S01E04" is no "I've Been Killing Slimes...", "Secret.Level" no "Solo Leveling")
        val mark = ep?.let { RefPick.EPISODE.find(name)?.range?.first }
        if (mark != null && title != null) {
            val t = words(title).toSet()
            val p = words(name.substring(0, mark)).filter { it !in STOP && !YEAR.matches(it) }
            if (p.isEmpty()) return Fit.Unknown
            return if (p.count { it in t } * 10 >= p.size * 6) Fit.Yes else Fit.Other
        }
        val mentions = title?.let { mentionsTitle(name, it) }
        val releaseName = ep != null || YEAR.containsMatchIn(name)
        return when {
            mentions == true -> if (ep != null || !isEpisode) Fit.Yes else Fit.Unknown
            mentions == false && releaseName -> Fit.Other
            else -> Fit.Unknown
        }
    }
}
