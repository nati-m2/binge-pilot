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
    fun fit(item: Item, r: SubtitleResult): Fit = if (item.type == ItemType.Episode)
        fit(r.name, item.showTitle, item.parentIndex, item.index, r.perfectMatch)
        else fit(r.name, item.title, null, null, r.perfectMatch)

    /** Results per the setting: "hide" drops other titles' results, "dim" moves them to the end. */
    fun arrange(item: Item, results: List<SubtitleResult>, mode: String): List<Pair<SubtitleResult, Boolean>> {
        val tagged = results.map { it to (fit(item, it) == Fit.Other) }
        return if (mode == "hide") tagged.filter { !it.second } else tagged.filter { !it.second } + tagged.filter { it.second }
    }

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
