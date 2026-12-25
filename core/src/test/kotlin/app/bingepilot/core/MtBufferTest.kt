package app.bingepilot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MtBufferTest {
    /** [n] one-line cues, one every 5 s, 3 s long. */
    private fun buffer(n: Int, keep: Set<Int> = emptySet()): MtBuffer {
        val cues = List(n) { SubText.Cue(it * 5_000L, it * 5_000L + 3_000, "Line number $it" + ".".repeat(it % 7)) }
        val pieces = SubText.pieces(cues)
        return MtBuffer(cues, pieces, pieces.indices.map { it in keep })
    }

    private fun MtBuffer.fill(pos: Long): List<Int> = next(pos).also { b -> b.forEach { put(it, "t$it") } }

    @Test fun startsWhereTheViewerIsWithAFewLines() {
        val b = buffer(100)
        assertEquals(listOf(0, 1, 2, 3), b.fill(0))
        // A seek to 4:02 (cue 48 starts at 4:00; 47 ended at 3:58): from 48, a few
        assertEquals(listOf(48, 49, 50, 51), b.fill(242_000))
    }

    @Test fun keepsTheLeadInOrderThenSortsByLength() {
        val b = buffer(100)
        b.fill(0)
        // Lead not covered: a batch in time order
        assertEquals((4 until 4 + MtBuffer.BATCH).toList(), b.fill(0))
        // 20 lines are 100 s: 60 s ahead are ready: the most alike in length among the next window, not in order
        val far = b.next(0)
        val window = (20 until 20 + MtBuffer.WINDOW).toList()
        assertEquals(MtBuffer.BATCH, far.size)
        assertTrue(window.containsAll(far))
        assertTrue(far.toSet() != window.take(MtBuffer.BATCH).toSet())
        assertEquals(window.sortedBy { b.pieces[it].text.length }.take(MtBuffer.BATCH), far)
    }

    @Test fun aBatchIsFullBySentences() {
        // Every third line has three sentences: a row each
        val cues = List(100) { SubText.Cue(it * 5_000L, it * 5_000L + 3_000, if (it % 3 == 0) "Go on number $it. You heard me. Leave now." else "Line number $it here.") }
        val pieces = SubText.pieces(cues)
        val b = MtBuffer(cues, pieces, pieces.map { false })
        fun rows(batch: List<Int>) = batch.sumOf { SubText.sentences(pieces[it].text).size }
        b.fill(0)
        repeat(4) { assertTrue(rows(b.fill(0)) in MtBuffer.BATCH - 2..MtBuffer.BATCH) }
        // All of them in the end
        while (b.next(0).isNotEmpty()) b.fill(0)
        assertTrue(b.complete)
    }

    @Test fun tellsHowLongTheViewerHas() {
        val b = buffer(100)
        assertEquals(0L, b.lead(0))
        b.fill(0); b.fill(0) // 20 lines: the next starts at 1:40
        assertEquals(100_000L, b.lead(0)); assertEquals(70_000L, b.lead(30_000))
        // A jump to where nothing is ready: on screen now
        assertEquals(-1_000L, b.lead(241_000))
        while (!b.complete) b.fill(0)
        assertEquals(Long.MAX_VALUE, b.lead(0))
    }

    @Test fun afterTheEndGoesBackForWhatWasSkipped() {
        val b = buffer(40)
        while (b.next(150_000).isNotEmpty()) b.fill(150_000)
        assertTrue(b.complete)
        assertEquals(40, b.done)
    }

    @Test fun countsLinesAndKeepsCredits() {
        val b = buffer(10, keep = setOf(0))
        assertEquals(10, b.total)
        // The credit counts as ready from the start
        assertEquals(1, b.done)
        assertTrue(0 !in b.next(0))
    }

    @Test fun aRepeatedLineIsTranslatedOnce() {
        // A sign redrawn frame by frame: hundreds of cues with one text
        val cues = List(300) { SubText.Cue(it * 40L, it * 40L + 40, if (it % 3 == 0) "Lake Siss" else "Sealed Cave") } +
            SubText.Cue(20_000, 22_000, "Hello there.")
        val b = MtBuffer(cues, SubText.pieces(cues), List(SubText.pieces(cues).size) { false })
        val asked = mutableListOf<String>()
        while (true) {
            val batch = b.next(0)
            if (batch.isEmpty()) break
            batch.forEach { asked += b.pieces[it].text; b.put(it, "t:" + b.pieces[it].text) }
        }
        assertEquals(listOf("Hello there.", "Lake Siss", "Sealed Cave"), asked.sorted())
        assertTrue(b.complete)
        assertEquals(b.total, b.done)
    }

    @Test fun aStutterIsTheWordAlone() {
        assertEquals("Yes... Thank you so much.", SubText.unstutter("Y-Yes... Thank you so much."))
        assertEquals("Wait!", SubText.unstutter("W-W-Wait!"))
        assertEquals("I-don't know. Well-known", SubText.unstutter("I-don't know. Well-known"))
    }
}
