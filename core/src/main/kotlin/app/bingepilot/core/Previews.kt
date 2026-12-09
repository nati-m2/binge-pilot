package app.bingepilot.core

/** Seek preview images for one file: JPEG frames at fixed steps, made by the server. */
interface PreviewIndex {
    /** Id of the frame shown at [ms]; the same id means the same image (skip re-decoding). */
    fun keyAt(ms: Long): Int
    /** JPEG bytes of the frame shown at [ms], or null. */
    fun frameAt(ms: Long): ByteArray?
}

/**
 * Roku BIF, which Plex serves for preview thumbnails. Layout (little-endian): 8-byte magic,
 * version, frame count, ms per timestamp unit, then from byte 64 a table of
 * (timestamp, offset) pairs, one per frame plus an end entry, then the JPEGs.
 * Keeps only the raw bytes; frames are cut out on demand.
 */
class BifIndex private constructor(
    private val data: ByteArray,
    private val count: Int,
    private val unitMs: Long,
) : PreviewIndex {

    val frames get() = count

    override fun keyAt(ms: Long): Int {
        var lo = 0
        var hi = count - 1
        while (lo < hi) { // last frame whose time <= ms
            val mid = (lo + hi + 1) ushr 1
            if (time(mid) <= ms) lo = mid else hi = mid - 1
        }
        return lo
    }

    override fun frameAt(ms: Long): ByteArray? {
        val i = keyAt(ms)
        val a = offset(i)
        val b = offset(i + 1)
        return if (a in TABLE until b && b <= data.size) data.copyOfRange(a, b) else null
    }

    private fun time(i: Int) = u32(data, TABLE + i * 8) * unitMs
    private fun offset(i: Int) = u32(data, TABLE + i * 8 + 4).toInt()

    companion object {
        private const val TABLE = 64
        private val MAGIC = byteArrayOf(0x89.toByte(), 0x42, 0x49, 0x46, 0x0d, 0x0a, 0x1a, 0x0a)

        /** Null when [data] is not a usable BIF. */
        fun parse(data: ByteArray): BifIndex? {
            if (data.size < TABLE || (0 until 8).any { data[it] != MAGIC[it] }) return null
            val count = u32(data, 12).toInt()
            val unit = u32(data, 16).takeIf { it > 0 } ?: 1000L
            if (count <= 0 || TABLE + (count + 1) * 8 > data.size) return null
            return BifIndex(data, count, unit)
        }

        private fun u32(b: ByteArray, at: Int): Long =
            (b[at].toLong() and 0xff) or ((b[at + 1].toLong() and 0xff) shl 8) or
                ((b[at + 2].toLong() and 0xff) shl 16) or ((b[at + 3].toLong() and 0xff) shl 24)
    }
}
