package app.bingepilot.core

import org.junit.Test
import java.io.File

/**
 * Our name check and score over real search results, when SUBS_CORPUS is set (a .tsv from the server:
 * "E id show season episode file" lines, each followed by "R lang score perfect sdh name [listed 1/0]" lines).
 * Writes a report next to it (.report.txt): every result's fit, score and reasons, what SubPilot would try,
 * and lines marked "!" to look at. Nothing is asserted: it is for finding where the matching is wrong.
 */
class SubCorpusTest {
    private class Ep(val id: String, val show: String, val season: Int?, val episode: Int?, val file: String?) {
        val results = mutableListOf<SubtitleResult>()
    }

    @Test fun report() {
        val path = System.getenv("SUBS_CORPUS") ?: return
        val eps = mutableListOf<Ep>()
        File(path).forEachLine { l ->
            val c = l.split('\t')
            when (c[0]) {
                "E" -> eps += Ep(c[1], c[2], c[3].toIntOrNull(), c[4].toIntOrNull(), c.getOrNull(5)?.ifEmpty { null })
                "R" -> eps.last().results += SubtitleResult(c[5] + "#" + eps.last().results.size, c[5], c[1], score = c[2].toInt(),
                    perfectMatch = c[3] == "1", hearingImpaired = c[4] == "1",
                    listed = when (c.getOrNull(6)) { "1" -> true; "0" -> false; else -> null })
            }
        }
        val out = StringBuilder()
        var flags = 0
        for (e in eps) {
            val item = Item(e.id, ItemType.Episode, "", showTitle = e.show, parentIndex = e.season, index = e.episode)
            val names = SubMatch.names(item, e.file)
            out.append("\n== ${e.id} S${e.season}E${e.episode}  ${e.file?.substringAfterLast('/')}\n")
            out.append("   names: ${names.joinToString { "${it.title} S${it.season}E${it.episode}" }}\n")
            for (lang in listOf("en", "he")) {
                val rs = e.results.filter { it.languageCode == lang }
                if (rs.isEmpty()) { out.append("   [$lang] none\n"); continue }
                val other = SubMatch.others(item, rs, e.file)
                val scored = SubScore.score(rs, e.file, names)
                for (s in scored) {
                    val r = s.result
                    val fit = SubMatch.fit(r.name, names, r.perfectMatch)
                    val ep = RefPick.episode(r.name)
                    // Worth a look: a fit with another number in the name, or one that is hidden though it names this episode
                    val odd = (fit == SubMatch.Fit.Yes && ep != null && names.none { it.season to it.episode == ep }) ||
                        (r in other && ep != null && names.any { it.season to it.episode == ep })
                    if (odd) flags++
                    out.append("   [$lang] ${if (odd) "!" else " "} %3d%% %-7s %-6s %-8s %5d  %s  %s\n".format(SubScore.percent(s.p), fit,
                        if (r in other) "hidden" else "", when (r.listed) { true -> "listed"; false -> "unlisted"; null -> "" },
                        r.score, r.name, s.why))
                }
                if (lang == "en") {
                    val tries = RefPick.rank(rs.filter { it !in other && !SubScore.partial(it.name) }, e.file, names).take(RefPick.MAX_TRIES)
                    out.append("   [en] SubPilot tries: ${tries.joinToString(" | ") { it.name }}\n")
                } else {
                    // Without a reference in the file, the first human result that fits by name is taken unchecked
                    val take = rs.firstOrNull { SubMatch.fit(item, it, e.file) == SubMatch.Fit.Yes }
                    out.append("   [he] taken without a reference: ${take?.name ?: "-"}\n")
                }
            }
        }
        out.insert(0, "${eps.size} episodes, $flags marked !\n")
        File(path.removeSuffix(".tsv") + ".report.txt").writeText(out.toString())
    }
}
