package app.bingepilot.core

/**
 * Whether a subtitle search result belongs to this movie or episode, from its release name. Providers
 * return results tagged to the wrong title, same-name shows, or loose matches when nothing fits.
 */
object SubMatch {
    enum class Fit { Yes, Other, Unknown }

    private val YEAR = Regex("""\b(19|20)\d{2}\b""")
    private val STOP = setOf("the", "and", "you", "are", "for", "with")

    private val MARKS = Regex("""\p{M}+""")
    /** Without accents: "Fiancée" is "Fiancee" in a release name. */
    private fun plain(t: String) = MARKS.replace(java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFD), "")

    private fun words(t: String) = plain(t).lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length >= 3 || it.any(Char::isDigit) }

    /** A word of 3+ letters (or digits) from the title appears in the name. Null: the title has none. */
    fun mentionsTitle(name: String, title: String): Boolean? {
        val all = words(title)
        val want = all.filter { it !in STOP }.ifEmpty { all }
        if (want.isEmpty()) return null
        val have = words(name).toSet()
        val hit = want.filter { it in have }
        // A long title needs two of its words, or one long one: "once.upon.a.time.407" is not "That Time I Got
        // Reincarnated as a Slime", "Tensei Shitara Slime Datta Ken - 09" is
        return if (want.size <= 2) hit.isNotEmpty() else hit.size >= 2 || hit.any { it.length >= 5 }
    }

    /**
     * [title]: the show for an episode, else the movie. [season]/[episode]: null for a movie.
     * Other: the name says another episode, a series for a movie, or is a release name (episode mark or
     * year) without a word of the title. A file-hash match is always Yes. Names that say little (often
     * Hebrew titles with no mark) are Unknown and are never hidden.
     */
    fun fit(item: Item, r: SubtitleResult, file: String? = fileOf(item)): Fit = fit(r, names(item, file))

    /**
     * [r] by [names], and by OpenSubtitles' list for the title ([SubtitleResult.listed]): listed is Yes unless
     * its name is another show's (uploaders tag by hand: "The.Last.of.Us.S01E05" was listed under Our Last
     * Crusade S1E5), then Unknown; not listed is at most Unknown, and Other unless it names the title ([otherTitle]).
     */
    fun fit(r: SubtitleResult, names: List<Name>): Fit = when {
        otherTitle(r, names) -> Fit.Other
        r.listed == true -> if (anotherTitle(r.name, names, r.perfectMatch)) Fit.Unknown else Fit.Yes
        r.listed == false -> fit(r.name, names, r.perfectMatch).let { if (it == Fit.Yes && !r.perfectMatch) Fit.Unknown else it }
        else -> fit(r.name, names, r.perfectMatch)
    }

    /**
     * [r] is another show's or movie's: never shown and never tried. With no subtitle under a title's id, the server
     * searches by words and brings "Vampire Diaries - 209" for The Lantern Diaries S2E9.
     * Listed under the title's id: ours. Not listed there: another's unless its name is the title's, even on a file-hash
     * match (uploads are tagged with the wrong file: "Ex.Machina" under another film). List unknown: the name must be the
     * title's, or an anime group's that shares a word with it ("[SubsPlease] Tensei Shitara Slime Datta Ken - 31");
     * one that can't tell (no Latin word in it, or none in our titles) stays.
     */
    fun otherTitle(r: SubtitleResult, names: List<Name>): Boolean {
        val titles = names.mapNotNull { it.title }.distinct()
        if (r.listed == true || titles.isEmpty() || titles.any { !anotherTitle(r.name, it) && coversTitle(r.name, it) }) return false
        return when {
            r.listed == false -> true
            r.perfectMatch || fit(r.name, names) == Fit.Yes -> false
            ANIME_GROUP.containsMatchIn(r.name) && !anotherTitle(r.name, names) && titles.any { mentionsTitle(r.name, it) == true } -> false
            else -> (LATIN_WORD.containsMatchIn(r.name) && titles.any { LATIN_WORD.containsMatchIn(it) }) || anotherTitle(r.name, names)
        }
    }

    private val ANIME_GROUP = Regex("""^\s*\[[^\]]{2,30}]""")
    internal val LATIN_WORD = Regex("""[A-Za-z]{3,}""")

    /** [name] has two thirds of [title]'s words, or its first two together ("[SubsPlease] Failure Frame - 01"). */
    private fun coversTitle(name: String, title: String): Boolean {
        fun own(t: String) = words(t).filter { it !in STOP && !YEAR.matches(it) }
        val want = own(title).distinct().ifEmpty { words(title).distinct() }
        val have = own(name).ifEmpty { words(name) }
        return want.count { it in have } * 3 >= want.size * 2 || (want.size > 2 && have.windowed(2).any { it == want.take(2) })
    }

    /** One way to name the title: the show or movie, and an episode's numbers. */
    data class Name(val title: String?, val season: Int?, val episode: Int?)

    /**
     * The generic names of [item]: the server's title and numbers, and what the file's path says (the show's
     * folder; "Season 02 ... Episode 01"). A server can number or name a show unlike the subtitles: one
     * an anime episode got 1% for every English result.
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
        // A title with no word to tell by ("TV", "x") would let everything through
        val ts = titles.filterNotNull().filter { words(it).isNotEmpty() }.distinct().ifEmpty { listOf(null) }
        return ts.flatMap { t -> numbers.distinct().map { (s, e) -> Name(t, s, e) } }
    }

    /** The best fit by any of [names]. */
    fun fit(name: String, names: List<Name>, perfectMatch: Boolean = false): Fit {
        val fits = names.map { fit(name, it.title, it.season, it.episode, perfectMatch) }
        return when { fits.isEmpty() -> Fit.Unknown; Fit.Yes in fits -> Fit.Yes; Fit.Unknown in fits -> Fit.Unknown; else -> Fit.Other }
    }

    /**
     * The results of another title or episode. When every result would be, the server's numbers may be what is
     * off: then only those of another show or movie are ([otherTitle]; the order and the audio referee
     * decide the rest). A lone result of another show stays out (Time 2021 for an anime episode).
     */
    fun others(item: Item, results: List<SubtitleResult>, file: String? = fileOf(item)): Set<SubtitleResult> {
        val n = names(item, file)
        val other = results.filter { fit(it, n) == Fit.Other }.toSet()
        return if (other.size < results.size) other else other.filter { otherTitle(it, n) }.toSet()
    }

    /** Another title's results are never here. This show's other episodes per the setting: "hide" drops them, "dim" moves them to the end. */
    fun arrange(item: Item, results: List<SubtitleResult>, mode: String): List<Pair<SubtitleResult, Boolean>> {
        val names = names(item)
        val mine = results.filterNot { otherTitle(it, names) }
        val other = others(item, mine)
        val tagged = mine.map { it to (it in other) }
        return if (mode == "hide") tagged.filter { !it.second } else tagged.filter { !it.second } + tagged.filter { it.second }
    }

    private fun fileOf(item: Item) = item.versions.firstNotNullOfOrNull { it.file }

    /** A release name: an episode mark, a year, an anime number (" - 09") or a short code ("mother.409"). */
    private fun releaseName(name: String) = RefPick.episode(name) != null || YEAR.containsMatchIn(name) ||
        ANIME_NUMBER.containsMatchIn(name) || CODE.containsMatchIn(name) || PATH_NUMBERS.containsMatchIn(name)

    /** Where a release name's title ends when it has no S01E01 mark: a bare episode ("E01") or a year. */
    private val LEAD_END = Regex("""(?i)(?<=[ ._\-])(?:E\d{1,3}|(?:19|20)\d{2})(?=[ ._\-)\]]|$)""")
    /** "S3", "Season 3": the season, not the title ("Overlord.S3.E02"). */
    private val SEASON_WORD = Regex("""(?i)\b(?:s\d{1,2}|season[ ._]?\d{1,2})\b""")
    private val ANIME_NUMBER = Regex("""\s-\s(\d{1,3})(v\d)?\b""")
    private fun animeNumber(name: String) = ANIME_NUMBER.find(name)?.groupValues?.get(1)?.toInt()
    /** "409" for S4E9, but not a resolution or codec. */
    private val CODE = Regex("""(?<![0-9])(?!480|576|720|264|265)\d{3}(?![0-9])""")
    private val SEASON_DIR = Regex("""(?i)(season|series|staffel|saison|temporada|stagione)?\s*\d{1,3}|s\d{1,3}|specials?""")
    private val FOLDER_EXTRA = Regex("""\(\d{4}\)|\[[^\]]*]|\{[^}]*\}""")
    private val PATH_NUMBERS = Regex("""(?i)\bseason\s*(\d{1,2})\b.*?\b(?:episode|ep)\.?\s*(\d{1,3})\b""")

    /**
     * The words of [part] (a release name before its episode mark) are the title's: mostly the title's words,
     * and covering enough of it. Null: no words to tell.
     */
    private fun namesTitle(part: String, title: String): Boolean? {
        val t = words(title).toSet()
        // "Show (2023) {tvdb-100001} - s02e09", "[Group] Show": the extras are not words of a title
        val p = listOf(FOLDER_EXTRA.replace(part, " "), part).map { x -> words(x).filter { it !in STOP && !YEAR.matches(it) } }
            .firstOrNull { it.isNotEmpty() }.orEmpty()
        if (p.isEmpty()) return null
        // Both ways: "Time.2021.S02E03" is all title words of "That Time I Got Reincarnated as a Slime",
        // but names one of them (a Hebrew subtitle of Time was taken for an anime episode)
        val order = words(title).filter { it !in STOP && !YEAR.matches(it) }.distinct().ifEmpty { t.toList() }
        val want = order.toSet()
        val covered = want.count { it in p }
        if (p.count { it in t } * 10 < p.size * 6) return false
        // Most of the title, or its start: short names keep the title's first words ("Failure.Frame" for "Failure
        // Frame: I Became the Strongest..."). Two words from elsewhere may be another show ("Brave.New.World"
        // for "Our Last Crusade or the Rise of a New World"): unknown, never taken unchecked
        // (two thirds, since a folder may cut the title: "Crusade or the Rise of a New World")
        if (covered * 3 >= want.size * 2 || (p.first() == order.first() && covered >= minOf(2, want.size))) return true
        return if (covered >= minOf(2, want.size)) null else false
    }

    /** [name] does not name [title], whatever its numbers say (another show or movie). */
    private fun anotherTitle(name: String, title: String?): Boolean {
        if (title == null) return false
        val mark = RefPick.EPISODE.find(name)?.range?.first
        return if (mark != null) namesTitle(name.substring(0, mark), title) == false
        else (mentionsTitle(name, title) == false && releaseName(name)) || leadIsAnother(name, title)
    }

    /** The words before [name]'s first bare episode or year (a season mark left out) are another title's. */
    private fun leadIsAnother(name: String, title: String): Boolean {
        val end = LEAD_END.find(name)?.range?.first?.takeIf { it > 0 } ?: return false
        val lead = SEASON_WORD.replace(name.substring(0, end), " ")
        return namesTitle(lead, title) == false
    }

    /** This episode's numbers as a short code ("209" for S2E9) after another title's words ("Vampire Diaries - 209"). */
    private fun codeOfAnother(name: String, title: String, season: Int?, episode: Int?): Boolean {
        if (season == null || episode == null) return false
        val at = CODE.findAll(name).firstOrNull { it.value.toInt() == season * 100 + episode }?.range?.first ?: return false
        return namesTitle(name.substring(0, at), title) == false
    }

    /** Another title by every one of [names]. */
    fun anotherTitle(name: String, names: List<Name>, perfectMatch: Boolean = false) =
        !perfectMatch && names.isNotEmpty() && names.all { anotherTitle(name, it.title) }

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
            return when (namesTitle(name.substring(0, mark), title)) { true -> Fit.Yes; false -> Fit.Other; null -> Fit.Unknown }
        }
        val mentions = title?.let { mentionsTitle(name, it) }
        val releaseName = releaseName(name)
        // One shared word is not the title when the words before the name's first mark ("E01", a year) are
        // another show's: "Arthdal.Chronicles.E01.2019" is not "Seirei Gensouki: Spirit Chronicles"
        return when {
            mentions == true && title != null && (leadIsAnother(name, title) || codeOfAnother(name, title, season, episode)) -> Fit.Other
            mentions == true -> if (ep != null || !isEpisode || animeNumber(name) == episode) Fit.Yes else Fit.Unknown
            mentions == false && releaseName -> Fit.Other
            else -> Fit.Unknown
        }
    }
}
