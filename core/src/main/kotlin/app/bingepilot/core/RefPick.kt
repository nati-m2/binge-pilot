package app.bingepilot.core

/**
 * Sync to a downloaded English subtitle (for files with no text subtitle inside): which online results
 * to try as the timing reference, and which alignment to trust. Typically
 * at least one of the first five English results is timed to the file; others are another cut or release.
 */
object RefPick {
    /** Results tried at most (each one is a download on the server, ~1-3 s). */
    const val MAX_TRIES = 3

    private val SOURCES = setOf("AMZN", "NF", "DSNP", "HMAX", "MAX", "ATVP", "HULU", "PCOK", "PMTP", "STAN", "CRAV",
        "SHO", "HBO", "DSCP", "ROKU", "CR", "FUNI", "IP", "APTV", "PMNT", "SKST", "NOW", "BCORE")

    internal val EPISODE = Regex("""(?i)S(\d{1,2})\s*E(\d{1,3})|\b(\d{1,2})x(\d{2,3})\b""")

    /** Anime names: "3rd Season - 09", "Season 3 - 09", "S3 - 09" (an anime episode got a season-3 file). */
    private val SEASON_DASH = Regex("""(?i)\b(?:(\d{1,2})(?:st|nd|rd|th)\s+season|season\s*(\d{1,2})|S(\d{1,2}))\s*-\s*(\d{1,3})\b""")

    /** Release kind; WEB-DL and WEBRip of one service share their timing more often than not. */
    internal fun kind(name: String): String? {
        val n = name.uppercase()
        return when {
            Regex("WEB[-. ]?DL").containsMatchIn(n) -> "WEBDL"
            "WEBRIP" in n -> "WEBRIP"
            Regex("""\bWEB\b""").containsMatchIn(n) -> "WEBDL"
            "HDTV" in n || "PDTV" in n -> "HDTV"
            Regex("BLU[-. ]?RAY|BDRIP|BRRIP|\\bBD\\b|REMUX").containsMatchIn(n) -> "BLURAY"
            "DVD" in n -> "DVD"
            else -> null
        }
    }

    internal fun source(name: String): String? =
        name.uppercase().split(Regex("[^A-Z0-9]+")).firstOrNull { it in SOURCES }

    /** Release group: the part after the last '-' ("...H.264-NTG" -> NTG). */
    internal fun group(name: String): String? {
        val base = name.substringAfterLast('/').replace(Regex("""\.(mkv|mp4|avi|ts|m2ts|srt|ass|vtt)$""", RegexOption.IGNORE_CASE), "")
        // Anime names start with it: "[Erai-raws] Show - 01 [720p]"
        Regex("""^\s*\[([^\]]{2,30})]""").find(base)?.let { m ->
            m.groupValues[1].uppercase().filter(Char::isLetterOrDigit).takeIf { it.length >= 2 }?.let { return it }
        }
        val g = base.substringAfterLast('-', "").substringBefore(' ').substringBefore('[').trim()
        return g.uppercase().takeIf { it.length in 2..20 && it.all { c -> c.isLetterOrDigit() } }
    }

    internal fun episode(name: String): Pair<Int, Int>? = EPISODE.find(name)?.let { m ->
        val (s, e) = if (m.groupValues[1].isNotEmpty()) m.groupValues[1] to m.groupValues[2] else m.groupValues[3] to m.groupValues[4]
        s.toInt() to e.toInt()
    } ?: SEASON_DASH.find(name)?.let { m ->
        m.groupValues.subList(1, 4).first { it.isNotEmpty() }.toInt() to m.groupValues[4].toInt()
    }

    /** How close a result's release name is to the video file's name; negative: another episode. */
    fun nameScore(result: String, file: String?, season: Int? = null, episode: Int? = null): Int {
        val ep = episode(result)
        if (ep != null && season != null && episode != null && ep != season to episode) return -100
        if (file == null) return 0
        var s = 0
        group(result)?.let { if (it == group(file)) s += 4 }
        source(result)?.let { if (it == source(file)) s += 3 }
        val k = kind(result); val fk = kind(file)
        if (k != null && k == fk) s += 2
        else if (k != null && fk != null && k.startsWith("WEB") && fk.startsWith("WEB")) s += 1
        return s
    }

    /**
     * Order to try, by our score ([SubScore]: a file-hash match, the closest release name, the show's
     * family, then the server's score). SDH only when nothing else; another episode only on a hash match.
     * One copy of each release: a second can't confirm the first, so downloading it wastes a try.
     */
    fun rank(results: List<SubtitleResult>, file: String?, season: Int? = null, episode: Int? = null,
             title: String? = null, family: String? = null): List<SubtitleResult> =
        rank(results, file, listOf(SubMatch.Name(title, season, episode)), family)

    /** [names]: the title's generic names ([SubMatch.names]). */
    fun rank(results: List<SubtitleResult>, file: String?, names: List<SubMatch.Name>, family: String? = null): List<SubtitleResult> {
        // Another show's is no reference either, whatever its numbers
        val mine = results.filterNot { SubMatch.otherTitle(it, names) }
        val scored = SubScore.score(mine.filter { !it.hearingImpaired || mine.all { r -> r.hearingImpaired } }, file, names, family)
        // A file-hash match stays even when its name says another episode: one file named E08 was E07
        val episode = scored.filter { s -> s.result.perfectMatch ||
            names.ifEmpty { listOf(SubMatch.Name(null, null, null)) }.any { nameScore(s.result.name, file, it.season, it.episode) > -100 } }
        // Every one of another episode: the server's numbers are off, not the results
        return episode.ifEmpty { scored }.map { it.result }.distinctBy { release(it.name) }
    }

    /** Two alignments of the same lines agree: most lines get the same shift (within [tolMs]). */
    fun agree(a: LongArray, b: LongArray, tolMs: Long = 300): Boolean =
        a.size == b.size && a.isNotEmpty() && a.indices.count { kotlin.math.abs(a[it] - b[it]) <= tolMs } >= a.size * 0.8

    /** Same release (group, else the whole name): two copies of one release agreeing prove nothing. */
    fun release(name: String): String = group(name) ?: name.uppercase().replace(Regex("[^A-Z0-9]"), "")

    /** One tried result: [offsets] null when it did not match the subtitle at all. */
    class Trial(val perfectMatch: Boolean, val offsets: LongArray?, val release: String? = null)

    private fun agreeing(a: Trial, b: Trial): Boolean {
        val x = a.offsets ?: return false; val y = b.offsets ?: return false
        return (a.release == null || a.release != b.release) && agree(x, y)
    }

    /**
     * Index of the trial to use, in the order tried, or null: two that agree win (the earlier one), then
     * a hash match, then the first that matched. Each wrong one seen so far was another release or cut.
     */
    fun choose(trials: List<Trial>): Int? {
        for (i in trials.indices) for (j in i + 1 until trials.size) if (agreeing(trials[i], trials[j])) return i
        trials.indexOfFirst { it.perfectMatch && it.offsets != null }.takeIf { it >= 0 }?.let { return it }
        return trials.indexOfFirst { it.offsets != null }.takeIf { it >= 0 }
    }

    /** Enough tried: a hash match that matched, two that agree, or [MAX_TRIES]. */
    fun done(trials: List<Trial>): Boolean {
        if (trials.size >= MAX_TRIES) return true
        if (trials.size == 1 && trials[0].perfectMatch && trials[0].offsets != null) return true
        return trials.size >= 2 && choose(trials)?.let { i -> trials.indices.any { j -> j != i && agreeing(trials[i], trials[j]) } } == true
    }
}
