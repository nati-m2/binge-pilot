package app.bingepilot.core

import kotlin.math.exp
import kotlin.math.log10

/**
 * Our guess, before any download, of how likely a subtitle search result is the one timed to this file
 * (SPEC 1, "our own score, with a probability"). Features from the name and the provider are added as
 * log-odds and turned into a probability. The weights are set by hand; they are to be fitted on SYNC_BENCH.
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
    const val NAME_POINT = 0.6
    const val FAMILY = 1.5
    const val OTHER_FAMILY = -0.5
    const val NUMBER = 0.5
    const val DUPLICATE = -1.0
    const val SDH = -0.5
    const val PARTIAL = -3.0
    /** Per factor of 10 below the most downloaded result. */
    const val POPULARITY = 0.3

    private val PARTIAL_NAME = Regex("""(?i)foreign[ ._-]*parts|\bforced\b|\bsigns?\b""")
    private val NUMBER_MARK = Regex("""\s-\s(\d{1,3})(?:v\d)?\b""")

    /** Groups that copy one service's subtitles with its timing (Slime: the WCOStream dub fit Erai-raws and HorribleSubs). */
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
        val fits = results.associateWith { SubMatch.fit(it, names) }
        // All of another title or episode: the server's numbers may be off (SubMatch.others); another show is still other
        val allOther = fits.isNotEmpty() && fits.values.all { it == SubMatch.Fit.Other }
        val season = names.firstOrNull()?.season
        val episode = names.firstOrNull()?.episode
        val top = results.filter { !partial(it.name) }.maxOfOrNull { it.score } ?: 0
        val seen = mutableSetOf<String>()
        // Copies are judged in the server's order: the first of a release keeps its place
        return results.sortedByDescending { it.score }.map { r ->
            var x = 0.0
            val why = mutableListOf<String>()
            fun add(w: Double, tag: String) { x += w; why += tag }
            if (r.perfectMatch) add(HASH, "hash")
            when (r.listed) { true -> add(LISTED, "listed"); false -> add(NOT_LISTED, "unlisted"); null -> {} }
            when (fits[r]) {
                SubMatch.Fit.Yes -> add(FIT_YES, "title")
                SubMatch.Fit.Other -> if (!allOther || SubMatch.anotherTitle(r.name, names, r.perfectMatch)) add(FIT_OTHER, "other")
                else -> {}
            }
            RefPick.nameScore(r.name, file, season, episode).takeIf { it > 0 }?.let { add(it * NAME_POINT, "name+$it") }
            if (RefPick.episode(r.name) == null && names.any { it.season == 1 && it.episode != null &&
                    NUMBER_MARK.find(r.name)?.groupValues?.get(1)?.toInt() == it.episode }) add(NUMBER, "number")
            val fam = family(r.name)
            if (family != null && fam != null) { if (fam == family) add(FAMILY, "family") else add(OTHER_FAMILY, "family-") }
            if (!seen.add(RefPick.release(r.name))) add(DUPLICATE, "copy")
            if (r.hearingImpaired) add(SDH, "sdh")
            if (partial(r.name)) add(PARTIAL, "partial")
            if (top > 0) add(POPULARITY * (log10(r.score + 1.0) - log10(top + 1.0)).coerceAtMost(0.0), "pop")
            Scored(r, 1 / (1 + exp(-x)), why)
        }.sortedByDescending { it.p }
    }

    /** At or above this percent a guess is trusted without the audio referee. */
    const val SURE = 80

    /** Whole percent for the screen. */
    fun percent(p: Double) = (p * 100).toInt().coerceIn(1, 99)
}
