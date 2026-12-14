package app.bingepilot.core

/**
 * Fixes MPEG-TS continuity counters (CC) in a byte stream before Media3's TsExtractor reads it.
 *
 * Files stitched from HLS segments restart every PID's CC at 0 on each segment. When the last packet
 * before the seam also had CC 0, the next one looks like a duplicate and TsExtractor drops it; that
 * packet opens the segment's keyframe, so ~3s of picture come out blocky (FFmpeg/Kodi keep it).
 * Here a repeated CC with different content is renumbered (and the rest of that PID after it), so
 * only a true duplicate (an identical packet) is still dropped. Other jumps are left as they are.
 *
 * [startOffset] is the file offset of the first byte; packets start at file offset 0.
 * One instance per opened stream, fed in order.
 */
class TsContinuity(startOffset: Long) {
    /** Bytes before the first packet boundary: passed through untouched. */
    private var skip = ((PACKET - startOffset % PACKET) % PACKET).toInt()
    private val shift = IntArray(8192)
    private val lastCc = IntArray(8192) { -1 }
    private val lastPacket = HashMap<Int, ByteArray>()

    /** Packets renumbered so far (for the log). */
    var fixed = 0
        private set

    /**
     * Fixes whole packets in [buf] from [off], [len] bytes, in place. Returns how many bytes are done;
     * a cut packet at the end is not, and must be passed again with its rest.
     */
    fun process(buf: ByteArray, off: Int, len: Int): Int {
        var i = off
        val end = off + len
        if (skip > 0) { val n = minOf(skip, len); skip -= n; i += n }
        while (i + PACKET <= end) { fix(buf, i); i += PACKET }
        return i - off
    }

    private fun fix(b: ByteArray, at: Int) {
        if (b[at] != SYNC) return
        val pid = ((b[at + 1].toInt() and 0x1f) shl 8) or (b[at + 2].toInt() and 0xff)
        if (b[at + 3].toInt() and 0x10 == 0 || pid == 0x1fff) return // no payload: no CC step
        val cc = b[at + 3].toInt() and 0x0f
        val prev = lastPacket[pid]
        if (lastCc[pid] == cc && prev != null && !same(prev, b, at)) { shift[pid] = (shift[pid] + 1) and 0x0f; fixed++ }
        lastCc[pid] = cc
        System.arraycopy(b, at, prev ?: ByteArray(PACKET).also { lastPacket[pid] = it }, 0, PACKET)
        if (shift[pid] != 0) b[at + 3] = ((b[at + 3].toInt() and 0xf0) or ((cc + shift[pid]) and 0x0f)).toByte()
    }

    private fun same(p: ByteArray, b: ByteArray, at: Int): Boolean {
        for (k in 0 until PACKET) if (p[k] != b[at + k]) return false
        return true
    }

    /**
     * Pulls bytes from [upstream] (count read, or -1 at the end) and hands out fixed ones;
     * a packet cut between two upstream reads waits in the buffer for its rest.
     */
    class Reader(startOffset: Long, private val upstream: (ByteArray, Int, Int) -> Int) {
        val ts = TsContinuity(startOffset)
        private val buf = ByteArray(64 * PACKET)
        private var pos = 0   // next byte to hand out
        private var done = 0  // fixed bytes end here
        private var have = 0  // read bytes end here
        private var ended = false

        fun read(out: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (pos == done) {
                if (ended) {
                    if (done == have) return -1
                    done = have // a cut packet at the very end goes out as it is
                    break
                }
                System.arraycopy(buf, done, buf, 0, have - done)
                have -= done; pos = 0; done = 0
                val n = upstream(buf, have, buf.size - have)
                if (n < 0) { ended = true; continue }
                have += n
                done = ts.process(buf, 0, have)
            }
            val n = minOf(len, done - pos)
            System.arraycopy(buf, pos, out, off, n)
            pos += n
            return n
        }
    }

    companion object {
        const val PACKET = 188
        private const val SYNC = 0x47.toByte()

        /**
         * A direct .ts file, by its URL path; not a server conversion. Not .m2ts/.mts: their packets are
         * 192 bytes (a 4-byte time first), so the 188-byte grid here would land on the wrong bytes.
         */
        fun applies(path: String?): Boolean {
            val p = path?.lowercase() ?: return false
            return !p.contains("/transcode/") && p.endsWith(".ts")
        }
    }
}
