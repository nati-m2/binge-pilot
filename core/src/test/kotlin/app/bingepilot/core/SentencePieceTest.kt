package app.bingepilot.core

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class SentencePieceTest {
    private val toy = SentencePiece(mapOf(
        "▁he" to (-2f to 3), "llo" to (-2f to 4), "▁hello" to (-3f to 5), "▁" to (-4f to 6),
        "h" to (-5f to 7), "e" to (-5f to 8), "l" to (-5f to 9), "o" to (-5f to 10), "▁w" to (-3f to 11),
    ), unk = 1)

    @Test fun bestSplit() {
        assertEquals(listOf(5), toy.encode("hello"))          // one piece beats ▁he + llo
        assertEquals(listOf(5, 11, 10), toy.encode("  hello\n wo "))
        assertEquals(listOf(5, 6, 1), toy.encode("hello ש"))   // unknown character
        assertEquals(listOf(5, 6, 1), toy.encode("hello שש"))  // unknowns in a row are one
        assertEquals(emptyList<Int>(), toy.encode("  "))
    }

    @Test fun normalizeAndDecode() {
        assertEquals("▁a▁b", SentencePiece.normalize(" a\t​b "))
        assertEquals("▁a▁(1)", SentencePiece.normalize("a ⑴"))   // NFKC
        assertEquals("שלום עולם.", SentencePiece.decode(listOf("▁שלום", "▁עולם", ".")))
    }

    @Test fun languageToken() {
        val lines = listOf(">>pt<<\t0\t7", "▁a\t-1.5\t3", "b\t-2\t4")
        assertEquals(7, SentencePiece.prefix(lines.asSequence()))
        assertEquals(null, SentencePiece.prefix(lines.drop(1).asSequence()))
        assertEquals(listOf(3, 4), SentencePiece.load(lines.asSequence(), unk = 1).encode("ab"))
        assertEquals(listOf(1), SentencePiece.load(lines.asSequence(), unk = 1).encode(">>pt<<")) // not a piece
    }

    /**
     * The opus-mt source vocabulary against the ids Python's MarianTokenizer gives (EOS added).
     * Data stays outside the repo: OPUS_FIXTURE=<dir with src.vocab, texts.txt, ids.txt>.
     */
    @Test fun matchesMarian() {
        val dir = System.getenv("OPUS_FIXTURE")?.let(::File)
        assumeTrue(dir != null && File(dir, "texts.txt").exists())
        val sp = SentencePiece.load(File(dir, "src.vocab").readLines().asSequence(), unk = 1)
        // ids.txt is without the target-language token: the app puts it first
        File(dir, "src.vocab").useLines { SentencePiece.prefix(it) }?.let { println("prefix id $it") }
        val texts = File(dir, "texts.txt").readLines()
        val ids = File(dir, "ids.txt").readLines().map { l -> l.trim().split(' ').map { it.toInt() } }
        val bad = texts.indices.filter { (sp.encode(texts[it]).take(255) + 0) != ids[it] }
        bad.take(5).forEach { println("${texts[it]}\n  kt ${sp.encode(texts[it])}\n  py ${ids[it]}") }
        assertEquals("pieces that differ from Python, of ${texts.size}", 0, bad.size)
    }
}
