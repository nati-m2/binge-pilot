package app.bingepilot.core

/**
 * Subtitle line times from a Matroska file's index (Cues), without reading the file itself.
 * mkvmerge writes a cue point for every subtitle block, with its duration for text subtitles
 * (none for PGS/VobSub). A few reads: the head, Info, Tracks and Cues (~100KB for an episode).
 */
object MkvCues {
    private const val SEGMENT = 0x18538067L
    private const val SEEK_HEAD = 0x114D9B74L
    private const val SEEK = 0x4DBBL
    private const val SEEK_ID = 0x53ABL
    private const val SEEK_POS = 0x53ACL
    private const val INFO = 0x1549A966L
    private const val TIMESTAMP_SCALE = 0x2AD7B1L
    private const val TRACKS = 0x1654AE6BL
    private const val TRACK_ENTRY = 0xAEL
    private const val TRACK_NUMBER = 0xD7L
    private const val TRACK_TYPE = 0x83L
    private const val CUES = 0x1C53BB6BL
    private const val CUE_POINT = 0xBBL
    private const val CUE_TIME = 0xB3L
    private const val CUE_POSITIONS = 0xB7L
    private const val CUE_TRACK = 0xF7L
    private const val CUE_DURATION = 0xB2L
    private const val SUBTITLE = 0x11L
    /** Larger indexes are not read (a feature film's is well under 1MB). */
    private const val MAX_CUES = 16 shl 20

    /**
     * Line times (ms) of Matroska track [track] (1-based track number), sorted. A line with no duration
     * in the index (image subtitles) comes as an empty-length range (start..start).
     * Null when the file is no Matroska, has no index, or [track] is no subtitle track.
     * [read]: bytes [offset, offset + length) of the file (fewer at its end).
     */
    fun subtitleTimes(read: (offset: Long, length: Int) -> ByteArray, track: Int): List<LongRange>? {
        val head = read(0, 64 * 1024)
        var segData = -1L
        run {
            var i = 0
            while (i < head.size) {
                val e = Element.at(head, i) ?: return null
                if (e.id == SEGMENT) { segData = e.data.toLong(); break }
                if (e.size < 0) return null
                i = (e.data + e.size).toInt()
            }
        }
        if (segData < 0) return null
        val pos = mutableMapOf<Long, Long>()
        seekHead(head, segData.toInt(), pos)
        // A second SeekHead (usually at the end) may hold the Cues entry
        pos[SEEK_HEAD]?.let { at -> if (CUES !in pos) element(read, segData + at)?.let { seekHead(it, 0, pos, whole = true) } }
        val cuesAt = pos[CUES] ?: return null
        val tracksAt = pos[TRACKS] ?: return null
        val scale = pos[INFO]?.let { element(read, segData + it) }?.let { info ->
            children(info, 0, info.size).firstOrNull { it.id == TIMESTAMP_SCALE }?.let { uint(info, it) }
        } ?: 1_000_000L
        val tracks = element(read, segData + tracksAt) ?: return null
        val isSub = children(tracks, 0, tracks.size).filter { it.id == TRACK_ENTRY }.any { t ->
            val kids = children(tracks, t.data, t.data + t.size.toInt())
            kids.firstOrNull { it.id == TRACK_NUMBER }?.let { uint(tracks, it) } == track.toLong() &&
                kids.firstOrNull { it.id == TRACK_TYPE }?.let { uint(tracks, it) } == SUBTITLE
        }
        if (!isSub) return null
        val cues = element(read, segData + cuesAt) ?: return null
        val out = ArrayList<LongRange>()
        for (cp in children(cues, 0, cues.size)) {
            if (cp.id != CUE_POINT) continue
            var time = -1L
            val end = cp.data + cp.size.toInt()
            for (c in children(cues, cp.data, end)) {
                if (c.id == CUE_TIME) time = uint(cues, c)
                if (c.id != CUE_POSITIONS) continue
                var tr = -1L; var dur = 0L
                for (x in children(cues, c.data, c.data + c.size.toInt())) {
                    if (x.id == CUE_TRACK) tr = uint(cues, x)
                    if (x.id == CUE_DURATION) dur = uint(cues, x)
                }
                if (tr == track.toLong() && time >= 0) {
                    val ms = time * scale / 1_000_000
                    out += ms..(ms + dur * scale / 1_000_000)
                }
            }
        }
        return out.sortedBy { it.first }
    }

    private fun seekHead(b: ByteArray, from: Int, pos: MutableMap<Long, Long>, whole: Boolean = false) {
        val kids = if (whole) listOf(Element(SEEK_HEAD, 0, b.size.toLong())) else children(b, from, b.size)
        val sh = kids.firstOrNull { it.id == SEEK_HEAD } ?: return
        for (s in children(b, sh.data, minOf(b.size, sh.data + sh.size.toInt()))) {
            if (s.id != SEEK) continue
            var id = -1L; var at = -1L
            for (x in children(b, s.data, s.data + s.size.toInt())) {
                if (x.id == SEEK_ID) id = uint(b, x)
                if (x.id == SEEK_POS) at = uint(b, x)
            }
            if (id >= 0 && at >= 0) pos.putIfAbsent(id, at)
        }
    }

    /** The data of the element at [offset] (its header read first). */
    private fun element(read: (Long, Int) -> ByteArray, offset: Long): ByteArray? {
        val h = read(offset, 16)
        val e = Element.at(h, 0) ?: return null
        if (e.size < 0 || e.size > MAX_CUES) return null
        val b = read(offset + e.data, e.size.toInt())
        return if (b.size.toLong() == e.size) b else null
    }

    private fun children(b: ByteArray, from: Int, to: Int): List<Element> {
        val out = ArrayList<Element>()
        var i = from
        val end = minOf(to, b.size)
        while (i < end) {
            val e = Element.at(b, i) ?: break
            if (e.size < 0) break
            out += e
            i = (e.data + e.size).toInt()
        }
        return out
    }

    private fun uint(b: ByteArray, e: Element): Long {
        var v = 0L
        for (k in 0 until e.size.toInt()) v = (v shl 8) or (b[e.data + k].toLong() and 0xFF)
        return v
    }

    /** An EBML element header: [data] is where its content starts; [size] -1 when unknown. */
    private class Element(val id: Long, val data: Int, val size: Long) {
        companion object {
            fun at(b: ByteArray, i: Int): Element? {
                val (id, j) = vint(b, i, keepMarker = true) ?: return null
                val (size, k) = vint(b, j, keepMarker = false) ?: return null
                return Element(id, k, size)
            }

            /** Variable-length integer; all value bits set means "unknown" (-1) for sizes. */
            private fun vint(b: ByteArray, i: Int, keepMarker: Boolean): Pair<Long, Int>? {
                if (i >= b.size) return null
                val first = b[i].toInt() and 0xFF
                if (first == 0) return null
                var len = 1; var mask = 0x80
                while (first and mask == 0) { mask = mask shr 1; len++ }
                if (i + len > b.size) return null
                var v = (if (keepMarker) first else first and (mask - 1)).toLong()
                var allOnes = (first and (mask - 1)) == mask - 1
                for (k in 1 until len) {
                    val x = b[i + k].toInt() and 0xFF
                    if (x != 0xFF) allOnes = false
                    v = (v shl 8) or x.toLong()
                }
                return (if (!keepMarker && allOnes) -1L else v) to (i + len)
            }
        }
    }
}
