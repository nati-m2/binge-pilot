package app.bingepilot.core

import java.util.Locale

/** What a player engine knows about one of its tracks; any field may be unknown. */
data class TrackInfo(
    val language: String? = null,
    /** Codec name or MIME type ("ac3", "audio/vnd.dts", "application/x-subrip"...). */
    val codec: String? = null,
    val channels: Int? = null,
    val forced: Boolean? = null,
)

/**
 * Pairs the server's tracks with the engine's tracks of one type. Matches by language, codec,
 * channels and the forced flag; position in the list only breaks ties. An engine that knows
 * nothing (all fields null) gets the old "by order" mapping.
 */
object TrackMatcher {
    /** server index -> engine index, one-to-one; unmatched server tracks are left out. */
    fun match(server: List<Track>, engine: List<TrackInfo>): Map<Int, Int> {
        val pairs = buildList {
            for (s in server.indices) for (e in engine.indices) {
                val score = score(server[s], engine[e], s == e)
                if (score > 0) add(Triple(s, e, score))
            }
        }.sortedByDescending { it.third }
        val out = mutableMapOf<Int, Int>()
        val used = mutableSetOf<Int>()
        for ((s, e, _) in pairs) if (s !in out && e !in used) { out[s] = e; used += e }
        return out
    }

    private fun score(s: Track, e: TrackInfo, samePlace: Boolean): Double {
        var score = if (samePlace) 0.5 else 0.0
        val sl = language(s.languageCode ?: s.language)
        val el = language(e.language)
        if (sl != null && el != null) score += if (sl == el) 4.0 else -6.0
        val sc = codecFamily(s.codec)
        val ec = codecFamily(e.codec)
        if (sc != null && ec != null) score += if (sc == ec) 2.0 else -2.0
        if (s.channels != null && e.channels != null && s.channels > 0 && e.channels > 0)
            score += if (s.channels == e.channels) 1.0 else -0.5
        if (e.forced != null) score += if (e.forced == s.forced) 1.0 else -2.0
        return score
    }

    /** ISO 639-2 code ("eng", "heb") from any form: "en", "eng", "iw", "he", "en-US". Null when unknown. */
    fun language(code: String?): String? {
        val c = code?.trim()?.lowercase()?.substringBefore('-')?.substringBefore('_')
        if (c.isNullOrEmpty() || c == "und" || c == "unknown" || c == "zxx" || c == "mis") return null
        return runCatching { Locale.forLanguageTag(if (c == "iw") "he" else c).isO3Language }.getOrNull()
            ?.ifEmpty { null } ?: c.takeIf { it.length == 3 }
    }

    /** Same codec under its server name or its MIME type. */
    fun codecFamily(codec: String?): String? {
        val c = codec?.lowercase()?.substringAfter('/') ?: return null
        return when {
            c in setOf("ac3", "ac-3") -> "ac3"
            c in setOf("eac3", "e-ac3", "eac3-joc") -> "eac3"
            c.startsWith("vnd.dts") || c.startsWith("dca") || c.startsWith("dts") -> "dts"
            c in setOf("true-hd", "truehd") -> "truehd"
            c in setOf("aac", "mp4a-latm") -> "aac"
            c in setOf("mpeg", "mp3") -> "mp3"
            c in setOf("flac", "opus", "vorbis") -> c
            c in setOf("srt", "subrip", "x-subrip") -> "srt"
            c in setOf("ass", "ssa", "x-ssa") -> "ass"
            c in setOf("pgs", "hdmv_pgs_subtitle") -> "pgs"
            c in setOf("vobsub", "dvd_subtitle", "dvdsub") -> "vobsub"
            c in setOf("vtt", "webvtt") -> "vtt"
            c in setOf("mov_text", "tx3g") -> "tx3g"
            else -> c
        }
    }
}
