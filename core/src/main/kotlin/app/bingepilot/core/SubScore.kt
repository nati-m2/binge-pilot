package app.bingepilot.core

import kotlin.math.exp

/**
 * Our guess, before any download, of how likely a subtitle search result is the one timed to this file
 * (our own score, with a probability). Features from the name and the provider are added as
 * log-odds and turned into a probability. The weights are set by hand; they are to be fitted on a test set.
 */
object SubScore {
    /** [p] 0..1; [why] the features that counted, for the log. */
    class Scored(val result: SubtitleResult, val p: Double, val why: List<String>)

    // Log-odds of each feature
    const val HASH = 3.0
    /** Listed under the title's IMDb id at OpenSubtitles ([SubtitleIndex]), or not when the list is known. */
    const val LISTED = 1.5
    const val NOT_LISTED = -1.5
    const val FIT_YES = 0.5
    const val FIT_OTHER = -4.0
    /** Its words (Latin letters) name no title of ours: often another show with the same numbers ("s03e09.Other . Show"). */
    const val NO_TITLE = -1.5
    const val NAME_POINT = 0.6
    const val FAMILY = 1.5
    const val OTHER_FAMILY = -0.5
    const val NUMBER = 0.5
    const val DUPLICATE = -1.0
    const val SDH = -0.5
    const val PARTIAL = -3.0

    private val PARTIAL_NAME = Regex("""(?i)foreign[ ._-]*parts|\bforced\b|\bsigns?\b""")
    private val NUMBER_MARK = Regex("""\s-\s(\d{1,3})(?:v\d)?\b""")

    /** Groups that copy one service's subtitles with its timing (e.g. Erai-raws and HorribleSubs). */
    private val FAMILIES = mapOf(
        "ERAIRAWS" to "CR", "HORRIBLESUBS" to "CR", "SUBSPLEASE" to "CR", "CRUNCHYROLL" to "CR", "CR" to "CR",
        "FUNIMATION" to "FUNI",
    )

    /** Where a release's timing comes from: a known family, the service, else the group. */
    fun family(name: String): String? {
        RefPick.group(name)?.let { g -> FAMILIES[g]?.let { return it } }
        RefPick.source(name)?.let { return FAMILIES[it] ?: it }
        return RefPick.group(name)
    }

    /** [name] has words in Latin letters, and none of [names]' titles in them; a Hebrew name can't tell. */
    private fun noTitle(name: String, names: List<SubMatch.Name>) = SubMatch.LATIN_WORD.containsMatchIn(name) &&
        names.mapNotNull { it.title }.filter { SubMatch.LATIN_WORD.containsMatchIn(it) }.let { t -> t.isNotEmpty() && t.all { SubMatch.mentionsTitle(name, it) == false } }

    /** Only signs or another language's parts: no source to translate a whole film from. */
    fun partial(name: String) = PARTIAL_NAME.containsMatchIn(name)

    /**
     * [results] scored, the most likely first. [title] the show for an episode, else the movie; [family] the one
     * this show's earlier episodes confirmed (the audio or the user's pick).
     */
    fun score(results: List<SubtitleResult>, file: String?, title: String?, season: Int?, episode: Int?,
              family: String? = null): List<Scored> = score(results, file, listOf(SubMatch.Name(title, season, episode)), family)

    /** [names]: the title's generic names ([SubMatch.names]); a result fits if it fits any. */
    fun score(results: List<SubtitleResult>, file: String?, names: List<SubMatch.Name>, family: String? = null): List<Scored> {
        // A list that has none of these files takes nothing off those that name the title (SubMatch.otherTitle has the rest).
        // Only here: SubMatch.fit still never takes an unlisted one unchecked
        val listKnows = results.any { it.listed == true }
        fun listed(r: SubtitleResult) = r.listed.takeIf { listKnows }
        val another = results.filter { SubMatch.otherTitle(it, names) }.toSet()
        val fits = results.associateWith { if (it in another) SubMatch.Fit.Other else SubMatch.fit(it.copy(listed = listed(it)), names) }
        // All of another title or episode: the server's numbers may be off (SubMatch.others); another show is still other
        val allOther = fits.isNotEmpty() && fits.values.all { it == SubMatch.Fit.Other }
        val season = names.firstOrNull()?.season
        val episode = names.firstOrNull()?.episode
        val seen = mutableSetOf<String>()
        // Copies are judged in the server's order: the first of a release keeps its place. No popularity: the
        // number of downloads says nothing of this file's timing
        return results.map { r ->
            var x = 0.0
            val why = mutableListOf<String>()
            fun add(w: Double, tag: String) { x += w; why += tag }
            if (r.perfectMatch && r !in another) add(HASH, "hash")
            when (listed(r)) { true -> add(LISTED, "listed"); false -> add(NOT_LISTED, "unlisted"); null -> {} }
            when (fits[r]) {
                SubMatch.Fit.Yes -> add(FIT_YES, "title")
                SubMatch.Fit.Other -> if (!allOther || r in another) add(FIT_OTHER, "other")
                else -> if (r.listed != true && !r.perfectMatch && noTitle(r.name, names)) add(NO_TITLE, "no title")
            }
            RefPick.nameScore(r.name, file, season, episode).takeIf { it > 0 }?.let { add(it * NAME_POINT, "name+$it") }
            if (RefPick.episode(r.name) == null && names.any { it.season == 1 && it.episode != null &&
                    NUMBER_MARK.find(r.name)?.groupValues?.get(1)?.toInt() == it.episode }) add(NUMBER, "number")
            val fam = family(r.name)
            if (family != null && fam != null) { if (fam == family) add(FAMILY, "family") else add(OTHER_FAMILY, "family-") }
            if (!seen.add(RefPick.release(r.name))) add(DUPLICATE, "copy")
            if (r.hearingImpaired) add(SDH, "sdh")
            if (partial(r.name)) add(PARTIAL, "partial")
            Scored(r, 1 / (1 + exp(-x)), why)
        }.sortedByDescending { it.p }
    }

    /** At or above this percent a guess is trusted without the audio referee. */
    const val SURE = 80

    /** Under this percent a human result is not tried on its own (a hash match always is); by hand it still can be. */
    const val TRY = 50

    /** Whole percent for the screen. */
    fun percent(p: Double) = (p * 100).toInt().coerceIn(1, 99)
}
