package app.bingepilot.core

import java.text.Normalizer

/**
 * SentencePiece unigram tokenizer, enough for opus-mt (Marian): nmt_nfkc-like normalization,
 * a "▁" before each word, best split by piece scores (Viterbi). No byte fallback.
 * [pieces]: piece -> (score, id). Unknown characters become [unk].
 */
class SentencePiece(private val pieces: Map<String, Pair<Float, Int>>, private val unk: Int) {
    private val maxLen = pieces.keys.maxOf { it.length }
    // SentencePiece scores an unknown character below every piece (kUnkPenalty = 10)
    private val unkScore = pieces.values.minOf { it.first } - 10f

    fun encode(text: String): List<Int> {
        val s = normalize(text)
        if (s.isEmpty()) return emptyList()
        val n = s.length
        val best = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }.also { it[0] = 0f }
        val from = IntArray(n + 1); val id = IntArray(n + 1)
        for (i in 0 until n) {
            if (best[i] == Float.NEGATIVE_INFINITY) continue
            var any = false
            for (len in 1..minOf(maxLen, n - i)) {
                val p = pieces[s.substring(i, i + len)] ?: continue
                if (len == 1) any = true
                val sc = best[i] + p.first
                if (sc > best[i + len]) { best[i + len] = sc; from[i + len] = i; id[i + len] = p.second }
            }
            // A character no piece starts with: one unknown
            if (!any) {
                val sc = best[i] + unkScore
                if (sc > best[i + 1]) { best[i + 1] = sc; from[i + 1] = i; id[i + 1] = unk }
            }
        }
        val out = ArrayList<Int>()
        var j = n
        while (j > 0) { out += id[j]; j = from[j] }
        out.reverse()
        // Consecutive unknowns are one piece, as in SentencePiece
        return out.filterIndexed { k, t -> !(t == unk && k > 0 && out[k - 1] == unk) }
    }

    companion object {
        const val SPACE = '▁'

        /** NFKC, control characters out, whitespace runs to one space, "▁" for spaces and at the start. */
        fun normalize(text: String): String {
            val t = Normalizer.normalize(text, Normalizer.Form.NFKC)
                .map { c -> if (c.isWhitespace()) ' ' else c }
                .filter { c -> c == ' ' || !(c.isISOControl() || c == '​' || c == '﻿') }
                .joinToString("")
                .trim().replace(Regex(" +"), " ")
            return if (t.isEmpty()) "" else SPACE + t.replace(' ', SPACE)
        }

        /** Pieces back to text: "▁" is a space. */
        fun decode(pieces: List<String>): String =
            pieces.joinToString("").replace(SPACE, ' ').trim()

        /** Reads "piece\tscore\tid" lines; a ">>xx<<" line is the target-language token, not a piece (see [prefix]). */
        fun load(lines: Sequence<String>, unk: Int): SentencePiece = SentencePiece(lines.filter { it.isNotEmpty() && !it.startsWith(">>") }
            .associate { l -> l.split('\t').let { it[0] to (it[1].toFloat() to it[2].toInt()) } }, unk)

        /** Id of the ">>xx<<" token a multi-target model needs before every input, or null. */
        fun prefix(lines: Sequence<String>): Int? = lines.firstOrNull { it.startsWith(">>") }?.split('\t')?.get(2)?.toInt()
    }
}
