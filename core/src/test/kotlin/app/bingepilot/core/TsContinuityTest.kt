package app.bingepilot.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class TsContinuityTest {
    private val P = TsContinuity.PACKET

    private fun packet(pid: Int, cc: Int, fill: Int, payload: Boolean = true) = ByteArray(P) { fill.toByte() }.also {
        it[0] = 0x47; it[1] = (pid shr 8).toByte(); it[2] = pid.toByte()
        it[3] = ((if (payload) 0x10 else 0x20) or cc).toByte()
    }

    private fun ccs(b: ByteArray, pid: Int) = (0 until b.size / P).map { b.copyOfRange(it * P, it * P + P) }
        .filter { ((it[1].toInt() and 0x1f) shl 8 or (it[2].toInt() and 0xff)) == pid }.map { it[3].toInt() and 0x0f }

    /** Through the Reader in random upstream and caller chunk sizes, like the player would. */
    private fun run(input: ByteArray, start: Long = 0, seed: Int = 1): Pair<ByteArray, Int> {
        val rnd = Random(seed)
        var at = 0
        val r = TsContinuity.Reader(start) { b, o, l ->
            if (at == input.size) -1 else { val n = minOf(l, input.size - at, 1 + rnd.nextInt(700)); input.copyInto(b, o, at, at + n); at += n; n }
        }
        val out = java.io.ByteArrayOutputStream()
        val tmp = ByteArray(1000)
        while (true) { val n = r.read(tmp, 0, 1 + rnd.nextInt(999)); if (n < 0) break; out.write(tmp, 0, n) }
        return out.toByteArray() to r.ts.fixed
    }

    @Test fun seamWithRepeatedZeroIsRenumbered() {
        // Segment 1 ends on CC 0 for pid 256, segment 2 restarts at 0: different content
        val cc = listOf(14, 15, 0, 0, 1, 2)
        val input = cc.mapIndexed { i, c -> packet(256, c, i) }.reduce { a, b -> a + b }
        val (out, fixed) = run(input)
        assertEquals(1, fixed)
        assertEquals(listOf(14, 15, 0, 1, 2, 3), ccs(out, 256))
        // Only CC nibbles change
        for (i in input.indices) if (i % P != 3) assertEquals(input[i], out[i])
    }

    @Test fun trueDuplicateStaysADuplicate() {
        val a = packet(256, 5, 1)
        val input = packet(256, 4, 0) + a + a.copyOf() + packet(256, 6, 2)
        val (out, fixed) = run(input)
        assertEquals(0, fixed)
        assertArrayEquals(input, out)
    }

    @Test fun ordinaryJumpsAndOtherPidsUntouched() {
        val input = packet(256, 7, 0) + packet(257, 3, 1) + packet(256, 0, 2) + packet(257, 3, 3) +
            packet(256, 1, 4, payload = false) + packet(256, 1, 5)
        val (out, fixed) = run(input)
        assertEquals(1, fixed) // only pid 257's repeat; 256's 7->0 jump and the no-payload packet stay
        assertEquals(listOf(7, 0, 1, 1), ccs(out, 256))
        assertEquals(listOf(3, 4), ccs(out, 257))
    }

    @Test fun midFileStartAndCutEndPassThrough() {
        val whole = listOf(0, 0, 1).mapIndexed { i, c -> packet(256, c, i) }.reduce { a, b -> a + b }
        // Opened 100 bytes into the file, and the last packet cut short
        val input = whole.copyOfRange(100, whole.size - 50)
        val (out, fixed) = run(input, start = 100)
        assertEquals(input.size, out.size)
        assertEquals(0, fixed) // the first partial packet is not parsed, so no repeat is seen
        val (out2, fixed2) = run(whole.copyOfRange(0, whole.size - 50))
        assertEquals(1, fixed2)
        assertEquals(1, out2[P + 3].toInt() and 0x0f)
        assertEquals(1, out2[2 * P + 3].toInt() and 0x0f) // cut packet: as it was
        assertTrue(out.isNotEmpty())
    }

    @Test fun appliesToDirectTsOnly() {
        assertTrue(TsContinuity.applies("/library/parts/12/1700000000/file.ts"))
        assertTrue(TsContinuity.applies("/library/parts/12/1/File.TS"))
        assertFalse(TsContinuity.applies("/library/parts/12/1/Movie.m2ts")) // 192-byte packets
        assertFalse(TsContinuity.applies("/library/parts/12/1/file.mkv"))
        assertFalse(TsContinuity.applies("/video/:/transcode/universal/session/x/base/00001.ts"))
        assertFalse(TsContinuity.applies(null))
    }
}
