package app.bingepilot.core

/**
 * Subtitle line times from a Matroska file's index (Cues), without reading the file itself.
 * mkvmerge writes a cue point for every subtitle block, with its duration for text subtitles
 * (none for PGS/VobSub). A few reads: the head, Info, Tracks and Cues (~100KB for an episode).
 * The index also says where each line's block is, so a text track can be read line by line ([subtitleText]).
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
    private const val CODEC_ID = 0x86L
    private const val CONTENT_ENCODINGS = 0x6D80L
    private const val CONTENT_ENCODING = 0x6240L
    private const val CONTENT_COMPRESSION = 0x5034L
    private const val COMP_ALGO = 0x4254L
    private const val COMP_SETTINGS = 0x4255L
    private const val CUE_CLUSTER = 0xF1L
    private const val CUE_RELATIVE = 0xF0L
    private const val BLOCK_GROUP = 0xA0L
    private const val BLOCK = 0xA1L
    private const val BLOCK_DURATION = 0x9BL
    private const val SIMPLE_BLOCK = 0xA3L
    private const val CLUSTER = 0x1F43B675L
    private const val CLUSTER_TIME = 0xE7L
    /** Files above this are not read whole for their subtitle ([scanText]). */
    const val MAX_SCAN = 3L shl 30
    /** Larger indexes are not read (a feature film's is well under 1MB). */
    private const val MAX_CUES = 16 shl 20

    /**
     * Line times (ms) of Matroska track [track] (1-based track number), sorted. A line with no duration
     * in the index (image subtitles) comes as an empty-length range (start..start).
     * Null when the file is no Matroska, has no index, or [track] is no subtitle track.
     * [read]: bytes [offset, offset + length) of the file (fewer at its end).
     */
    fun subtitleTimes(read: (offset: Long, length: Int) -> ByteArray, track: Int): List<LongRange>? =
        index(read, track)?.points?.map { it.ms..(it.ms + it.durMs) }?.sortedBy { it.first }

    /**
     * The text of Matroska subtitle track [track] (1-based) as SRT, read block by block where the index
     * points (one small read a line: ~600 reads, ~1.5s for an episode on a home network). Text tracks only
     * (S_TEXT/UTF8, ASS/SSA: dialogue text without styling); zlib or header-stripped tracks are unpacked.
     * Null when it can't be read this way.
     */
    fun subtitleText(read: (offset: Long, length: Int) -> ByteArray, track: Int): String? {
        val ix = index(read, track) ?: return null
        if (!ix.isText) return null
        val ass = ix.isAss
        val clusters = HashMap<Long, Long>()
        val lines = ArrayList<Triple<Long, Long, String>>()
        for (pt in ix.points.sortedBy { it.ms }) {
            val cl = pt.cluster ?: continue
            val rel = pt.relative ?: continue
            val data = clusters.getOrPut(cl) {
                val at = ix.segData + cl
                val e = Element.at(read(at, 16), 0) ?: continue
                at + e.data
            }
            var b = read(data + rel, 4096)
            val e = Element.at(b, 0) ?: continue
            if (e.size < 0 || e.size > 1 shl 20) continue
            if (e.data + e.size > b.size) b = read(data + rel, (e.data + e.size).toInt())
            var dur = pt.durMs
            val (bd, bs) = when (e.id) {
                BLOCK_GROUP -> {
                    val kids = children(b, e.data, e.data + e.size.toInt())
                    kids.firstOrNull { it.id == BLOCK_DURATION }?.let { if (dur == 0L) dur = uint(b, it) * ix.scale / 1_000_000 }
                    val blk = kids.firstOrNull { it.id == BLOCK } ?: continue
                    blk.data to blk.size.toInt()
                }
                SIMPLE_BLOCK -> e.data to e.size.toInt()
                else -> continue
            }
            if (bd + bs > b.size) continue
            // Block: track number (vint), 16-bit time, flags, then the payload
            val (tn, j) = Element.vint(b, bd, keepMarker = false) ?: continue
            if (tn != track.toLong()) continue
            val raw = b.copyOfRange(j + 3, bd + bs)
            val text = ix.unpack(raw)?.toString(Charsets.UTF_8) ?: continue
            val clean = if (ass) assText(text, dur) else text.trim()
            if (clean.isNotBlank()) lines += Triple(pt.ms, if (dur > 0) dur else 2000L, clean)
        }
        return srt(lines)
    }

    /**
     * [subtitleText], else [scanText]. Of the small reads one that failed is tried once more; the scan is not,
     * it may be gigabytes.
     */
    fun text(read: (offset: Long, length: Int) -> ByteArray, open: (offset: Long) -> java.io.InputStream?, track: Int,
             alive: () -> Boolean = { true }, waitMs: Long = 1000): String? {
        val again = { o: Long, n: Int ->
            check(alive()) { "stopped" }
            try { read(o, n) } catch (e: Exception) { if (!alive()) throw e; Thread.sleep(waitMs); read(o, n) }
        }
        return subtitleText(again, track) ?: scanText(again, open, track, alive)
    }

    /**
     * As [subtitleText], for a file whose index has no points for [track] (only the video's, as some muxers
     * write it): the file is read once from start to end, keeping only this track's blocks. [open]: the bytes
     * from an offset to the end, or null (too large). [alive] false stops it. Null when the index has the track.
     */
    fun scanText(read: (offset: Long, length: Int) -> ByteArray, open: (offset: Long) -> java.io.InputStream?, track: Int,
                 alive: () -> Boolean = { true }): String? {
        val ix = index(read, track) ?: return null
        if (!ix.isText || ix.points.isNotEmpty()) return null
        val lines = ArrayList<Triple<Long, Long, String>>()
        open(ix.segData)?.use { stream ->
            val src = Scan(stream, alive)
            var clusterTime = 0L
            var at = 0L; var raw: ByteArray? = null; var dur = 0L
            fun flush() {
                val b = raw ?: return
                raw = null
                ix.unpack(b)?.toString(Charsets.UTF_8)?.let { if (ix.isAss) assText(it, dur) else it.trim() }?.takeIf { it.isNotBlank() }?.let { lines += Triple(at, if (dur > 0) dur else 2000L, it) }
                dur = 0
            }
            // Flat: clusters and block groups are entered, everything else is a leaf (so unknown sizes are fine)
            while (alive()) {
                val id = src.vint(keepMarker = true) ?: break
                val size = src.vint(keepMarker = false) ?: break
                when (id) {
                    CLUSTER, BLOCK_GROUP -> flush()
                    CLUSTER_TIME -> { if (size !in 0..8) break; clusterTime = src.uint(size) }
                    BLOCK_DURATION -> { if (size !in 0..8) break; dur = src.uint(size) * ix.scale / 1_000_000 }
                    BLOCK, SIMPLE_BLOCK -> {
                        flush()
                        val before = src.pos
                        val tn = src.vint(keepMarker = false) ?: break
                        if (tn == track.toLong() && size in 4..(1L shl 20)) {
                            val rel = src.uint(2).toShort()
                            src.skip(1)
                            at = (clusterTime + rel) * ix.scale / 1_000_000
                            dur = 0
                            raw = src.bytes((size - (src.pos - before)).toInt()) ?: break
                        } else src.skip(size - (src.pos - before))
                    }
                    else -> { if (size < 0) break; src.skip(size) }
                }
            }
            flush()
        } ?: return null
        // Cut in the middle: half a subtitle is none
        if (!alive()) return null
        return srt(lines.sortedBy { it.first })
    }

    /** A forward reader of EBML: null at the end of the stream (or once [alive] is false). */
    private class Scan(stream: java.io.InputStream, private val alive: () -> Boolean) {
        private val input = java.io.BufferedInputStream(stream, 1 shl 16)
        private val sink = ByteArray(1 shl 16)
        var pos = 0L
            private set

        private fun byte(): Int = input.read().also { if (it >= 0) pos++ }

        fun vint(keepMarker: Boolean): Long? {
            val first = byte()
            if (first <= 0) return null
            var len = 1; var mask = 0x80
            while (first and mask == 0) { mask = mask shr 1; len++ }
            var v = (if (keepMarker) first else first and (mask - 1)).toLong()
            var allOnes = (first and (mask - 1)) == mask - 1
            repeat(len - 1) {
                val x = byte()
                if (x < 0) return null
                if (x != 0xFF) allOnes = false
                v = (v shl 8) or x.toLong()
            }
            return if (!keepMarker && allOnes) -1 else v
        }

        fun uint(n: Long): Long { var v = 0L; for (k in 0 until n) v = (v shl 8) or (byte().coerceAtLeast(0).toLong()); return v }

        fun bytes(n: Int): ByteArray? {
            val b = ByteArray(n); var got = 0
            while (got < n) { val r = input.read(b, got, n - got); if (r < 0) return null; got += r }
            pos += n
            return b
        }

        fun skip(n: Long) {
            var left = n
            while (left > 0 && alive()) {
                val r = input.read(sink, 0, minOf(left, sink.size.toLong()).toInt())
                if (r < 0) return
                left -= r; pos += r
            }
        }
    }

    private fun srt(lines: List<Triple<Long, Long, String>>): String? {
        if (lines.isEmpty()) return null
        fun stamp(ms: Long) = "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
        return lines.withIndex().joinToString("\n") { (i, l) ->
            "${i + 1}\n${stamp(l.first)} --> ${stamp(l.first + l.second)}\n${l.third.replace("\r\n", "\n")}\n"
        }
    }

    /**
     * ASS in Matroska: ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text. A sign or a
     * song is left out (""): fansubs redraw a moving sign once per frame, and with its style and position
     * gone it is the same text hundreds of times (one episode: 9257 lines, 403 texts), translated and
     * drawn over each other.
     */
    internal fun assText(payload: String, durMs: Long = 0): String {
        val f = ArrayList<String>(8)
        var i = 0
        repeat(8) { val k = payload.indexOf(',', i); if (k < 0) return ""; f += payload.substring(i, k); i = k + 1 }
        val text = payload.substring(i)
        if (sign(f[2].trim(), f[7].trim(), text, durMs)) return ""
        return text.replace(Regex("""\{[^}]*\}"""), "").replace("\\N", "\n").replace("\\n", "\n")
            .replace("\\h", " ").trim()
    }

    /**
     * A sign or song line, by its [style] and tags: a sign/song/karaoke style, karaoke timing (\k), an
     * effect (banner, scroll), or a place of its own on screen (\pos, \move) in a style that is not a
     * dialogue one. In a dialogue style a placed line is a sign only when it lasts a frame or so ([durMs]):
     * a moving sign redrawn per frame; dialogue placed by hand (two speakers at once) stays.
     */
    internal fun sign(style: String, effect: String, text: String, durMs: Long = 0): Boolean {
        if (SIGN_STYLE.containsMatchIn(style) || KARAOKE.containsMatchIn(text)) return true
        val placed = PLACED.containsMatchIn(text)
        if (DIALOGUE_STYLE.containsMatchIn(style)) return placed && durMs in 1..FRAME_MS
        return effect.isNotEmpty() || placed
    }

    /** A line this short is one frame of a moving sign (24-30 fps, with some slack). */
    private const val FRAME_MS = 150L

    private val SIGN_STYLE = Regex("""sign|song|kara|lyric|romaji|kanji|\btitle|logo|eyecatch|insert|onscreen|^(op|ed)(\b|[-_ 0-9])|[-_ ](op|ed)$""", RegexOption.IGNORE_CASE)
    private val DIALOGUE_STYLE = Regex("""default|main|dialog|italic|top|alt|flashback|narrat|thought|overlap|speech""", RegexOption.IGNORE_CASE)
    private val PLACED = Regex("""\{[^}]*\\(pos|move)\(""")
    private val KARAOKE = Regex("""\{[^}]*\\[kK][fo]?[0-9]""")

    private class Point(val ms: Long, val durMs: Long, val cluster: Long?, val relative: Long?)

    private class Index(
        val segData: Long, val scale: Long, val codec: String?, val points: List<Point>,
        /** ContentCompression: 0 zlib, 3 header stripping (with the stripped bytes); null when none. */
        val compAlgo: Long?, val compSettings: ByteArray?,
    ) {
        val isAss = codec in setOf("S_TEXT/ASS", "S_TEXT/SSA", "S_ASS", "S_SSA")
        val isText = isAss || codec == "S_TEXT/UTF8"

        fun unpack(b: ByteArray): ByteArray? = when (compAlgo) {
            null -> b
            3L -> (compSettings ?: ByteArray(0)) + b
            0L -> runCatching {
                val inf = java.util.zip.Inflater()
                inf.setInput(b)
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(4096)
                while (!inf.finished()) { val n = inf.inflate(buf); if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break; out.write(buf, 0, n) }
                inf.end(); out.toByteArray()
            }.getOrNull()
            else -> null
        }
    }

    /** Head, Info, the track's entry and its cue points. Null: not Matroska, no index, or no subtitle track [track]. */
    private fun index(read: (offset: Long, length: Int) -> ByteArray, track: Int): Index? {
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
        val entry = children(tracks, 0, tracks.size).filter { it.id == TRACK_ENTRY }.map { t ->
            children(tracks, t.data, t.data + t.size.toInt())
        }.firstOrNull { kids ->
            kids.firstOrNull { it.id == TRACK_NUMBER }?.let { uint(tracks, it) } == track.toLong() &&
                kids.firstOrNull { it.id == TRACK_TYPE }?.let { uint(tracks, it) } == SUBTITLE
        } ?: return null
        val codec = entry.firstOrNull { it.id == CODEC_ID }?.let { String(tracks, it.data, it.size.toInt(), Charsets.US_ASCII).trimEnd('\u0000') }
        var compAlgo: Long? = null; var compSettings: ByteArray? = null
        entry.firstOrNull { it.id == CONTENT_ENCODINGS }?.let { encs ->
            children(tracks, encs.data, encs.data + encs.size.toInt()).filter { it.id == CONTENT_ENCODING }.forEach { enc ->
                children(tracks, enc.data, enc.data + enc.size.toInt()).firstOrNull { it.id == CONTENT_COMPRESSION }?.let { c ->
                    val kids = children(tracks, c.data, c.data + c.size.toInt())
                    compAlgo = kids.firstOrNull { it.id == COMP_ALGO }?.let { uint(tracks, it) } ?: 0L
                    compSettings = kids.firstOrNull { it.id == COMP_SETTINGS }?.let { tracks.copyOfRange(it.data, it.data + it.size.toInt()) }
                }
            }
        }
        val cues = element(read, segData + cuesAt) ?: return null
        val out = ArrayList<Point>()
        for (cp in children(cues, 0, cues.size)) {
            if (cp.id != CUE_POINT) continue
            var time = -1L
            val end = cp.data + cp.size.toInt()
            for (c in children(cues, cp.data, end)) {
                if (c.id == CUE_TIME) time = uint(cues, c)
                if (c.id != CUE_POSITIONS) continue
                var tr = -1L; var dur = 0L; var cl: Long? = null; var rel: Long? = null
                for (x in children(cues, c.data, c.data + c.size.toInt())) {
                    when (x.id) {
                        CUE_TRACK -> tr = uint(cues, x)
                        CUE_DURATION -> dur = uint(cues, x)
                        CUE_CLUSTER -> cl = uint(cues, x)
                        CUE_RELATIVE -> rel = uint(cues, x)
                    }
                }
                if (tr == track.toLong() && time >= 0) out += Point(time * scale / 1_000_000, dur * scale / 1_000_000, cl, rel)
            }
        }
        return Index(segData, scale, codec, out, compAlgo, compSettings)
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
            fun vint(b: ByteArray, i: Int, keepMarker: Boolean): Pair<Long, Int>? {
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
