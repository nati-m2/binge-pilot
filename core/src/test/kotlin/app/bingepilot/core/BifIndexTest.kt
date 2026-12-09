package app.bingepilot.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BifIndexTest {
    /** Builds a BIF with [frames] one-byte "images" every [unitMs]*2 ms. */
    private fun bif(frames: Int, unitMs: Int = 1000): ByteArray {
        val head = ByteArray(64)
        byteArrayOf(0x89.toByte(), 0x42, 0x49, 0x46, 0x0d, 0x0a, 0x1a, 0x0a).copyInto(head)
        fun put(b: ByteArray, at: Int, v: Int) { for (k in 0..3) b[at + k] = (v ushr (8 * k)).toByte() }
        put(head, 12, frames); put(head, 16, unitMs)
        val table = ByteArray((frames + 1) * 8)
        val dataStart = 64 + table.size
        for (i in 0..frames) {
            put(table, i * 8, if (i == frames) -1 else i * 2)
            put(table, i * 8 + 4, dataStart + i)
        }
        return head + table + ByteArray(frames) { (it + 10).toByte() }
    }

    @Test fun findsFrameForTime() {
        val idx = BifIndex.parse(bif(5))!!
        assertEquals(5, idx.frames)
        assertEquals(0, idx.keyAt(0))
        assertEquals(0, idx.keyAt(1_999))
        assertEquals(1, idx.keyAt(2_000))
        assertEquals(4, idx.keyAt(60_000)) // past the end -> last frame
        assertArrayEquals(byteArrayOf(12), idx.frameAt(4_500))
    }

    @Test fun rejectsOtherData() {
        assertNull(BifIndex.parse(ByteArray(100)))
        assertNull(BifIndex.parse(bif(5).copyOf(70)))
    }
}
