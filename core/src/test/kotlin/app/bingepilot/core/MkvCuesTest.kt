package app.bingepilot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class MkvCuesTest {
    // A tiny Matroska file: SeekHead, Info, Tracks (one subtitle track), a Cluster with two lines, Cues
    private fun el(id: Long, body: ByteArray): ByteArray {
        val idBytes = generateSequence(id) { it shr 8 }.takeWhile { it > 0 }.map { it.toByte() }.toList().reversed().toByteArray()
        val n = body.size.toLong()
        val size = byteArrayOf(0x08, (n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte()) // 4-byte vint
        return idBytes + size + body
    }
    private fun u(id: Long, v: Long) = el(id, byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte()))
    private fun str(id: Long, s: String) = el(id, s.toByteArray())
    private fun cat(vararg p: ByteArray) = ByteArrayOutputStream().apply { p.forEach { write(it) } }.toByteArray()
    private fun block(track: Int, text: String) = byteArrayOf((0x80 or track).toByte(), 0, 0, 0) + text.toByteArray()

    private fun file(codec: String, lines: List<Triple<Long, Long, String>>): ByteArray {
        val info = el(0x1549A966, u(0x2AD7B1, 1_000_000))
        val tracks = el(0x1654AE6B, el(0xAE, cat(u(0xD7, 1), u(0x83, 0x11), str(0x86, codec))))
        // Cluster: Timestamp 0, then a BlockGroup per line (block + duration)
        val groups = lines.map { (_, dur, text) -> el(0xA0, cat(el(0xA1, block(1, text)), u(0x9B, dur))) }
        val clusterBody = cat(u(0xE7, 0), *groups.toTypedArray())
        fun seekHead(infoAt: Long, tracksAt: Long, cuesAt: Long) = el(0x114D9B74, cat(
            el(0x4DBB, cat(u(0x53AB, 0x1549A966), u(0x53AC, infoAt))),
            el(0x4DBB, cat(u(0x53AB, 0x1654AE6B), u(0x53AC, tracksAt))),
            el(0x4DBB, cat(u(0x53AB, 0x1C53BB6B), u(0x53AC, cuesAt)))))
        val shLen = seekHead(0, 0, 0).size.toLong()
        val infoAt = shLen; val tracksAt = infoAt + info.size; val clusterAt = tracksAt + tracks.size
        val cluster = el(0x1F43B675, clusterBody)
        val cuesAt = clusterAt + cluster.size
        var rel = u(0xE7, 0).size.toLong()
        val points = lines.mapIndexed { i, (ms, _, _) ->
            el(0xBB, cat(u(0xB3, ms), el(0xB7, cat(u(0xF7, 1), u(0xF1, clusterAt), u(0xF0, rel))))).also { rel += groups[i].size }
        }
        val cues = el(0x1C53BB6B, cat(*points.toTypedArray()))
        val segment = el(0x18538067, cat(seekHead(infoAt, tracksAt, cuesAt), info, tracks, cluster, cues))
        return cat(el(0x1A45DFA3, ByteArray(0)), segment)
    }

    private fun reader(b: ByteArray) = { o: Long, n: Int -> b.copyOfRange(o.toInt(), minOf(b.size, (o + n).toInt())) }

    @Test fun textTrack() {
        val f = file("S_TEXT/UTF8", listOf(Triple(1000L, 1500L, "Hello there."), Triple(4000L, 2000L, "Where do you think\r\nyou're going?")))
        // No CueDuration in this index: times are starts only
        assertEquals(listOf(1000L..1000L, 4000L..4000L), MkvCues.subtitleTimes(reader(f), 1))
        assertEquals("1\n00:00:01,000 --> 00:00:02,500\nHello there.\n\n2\n00:00:04,000 --> 00:00:06,000\nWhere do you think\nyou're going?\n",
            MkvCues.subtitleText(reader(f), 1))
    }

    /** The index has points for the video only: the file is read through. */
    @Test fun aTrackWithNoPointsIsScanned() {
        fun blk(track: Int, at: Int, body: ByteArray) = byteArrayOf((0x80 or track).toByte(), (at shr 8).toByte(), at.toByte(), 0) + body
        val info = el(0x1549A966, u(0x2AD7B1, 1_000_000))
        val tracks = el(0x1654AE6B, cat(el(0xAE, cat(u(0xD7, 1), u(0x83, 1), str(0x86, "V_MPEG4/ISO/AVC"))),
            el(0xAE, cat(u(0xD7, 3), u(0x83, 0x11), str(0x86, "S_TEXT/UTF8")))))
        fun cluster(t: Long, text: String) = el(0x1F43B675, cat(u(0xE7, t), el(0xA3, blk(1, 0, ByteArray(200_000) { 0x5A })),
            el(0xA0, cat(el(0xA1, blk(3, 500, text.toByteArray())), u(0x9B, 1200))), el(0xA3, blk(1, 40, ByteArray(300)))))
        fun head(a: Long, b: Long, c: Long) = el(0x114D9B74, cat(el(0x4DBB, cat(u(0x53AB, 0x1549A966), u(0x53AC, a))),
            el(0x4DBB, cat(u(0x53AB, 0x1654AE6B), u(0x53AC, b))), el(0x4DBB, cat(u(0x53AB, 0x1C53BB6B), u(0x53AC, c)))))
        val h = head(0, 0, 0).size.toLong()
        val clusters = cat(cluster(0, "One."), cluster(10_000, "Two."))
        val cues = el(0x1C53BB6B, el(0xBB, cat(u(0xB3, 0), el(0xB7, cat(u(0xF7, 1), u(0xF1, h + info.size + tracks.size), u(0xF0, 0))))))
        val f = cat(el(0x1A45DFA3, ByteArray(0)), el(0x18538067, cat(
            head(h, h + info.size, h + info.size + tracks.size + clusters.size), info, tracks, clusters, cues)))
        val open = { o: Long -> f.inputStream().apply { skip(o) } }
        assertNull(MkvCues.subtitleText(reader(f), 3))
        assertEquals("1\n00:00:00,500 --> 00:00:01,700\nOne.\n\n2\n00:00:10,500 --> 00:00:11,700\nTwo.\n", MkvCues.scanText(reader(f), open, 3))
        assertNull(MkvCues.scanText(reader(f), open, 3) { false })
        assertNull(MkvCues.scanText(reader(f), { null }, 3))
        assertNull(MkvCues.scanText(reader(f), open, 1))
        // A small read that failed is tried once more; the scan is not
        var reads = 0; var scans = 0
        val shaky = { o: Long, n: Int -> if (reads++ == 0) throw java.io.IOException("x") else reader(f)(o, n) }
        assertTrue(MkvCues.text(shaky, { scans++; open(it) }, 3, waitMs = 0)!!.contains("Two."))
        assertEquals(1, scans)
        scans = 0
        assertNull(runCatching { MkvCues.text(reader(f), { scans++; throw java.io.IOException("x") }, 3, waitMs = 0) }.getOrNull())
        assertEquals(1, scans)
    }

    @Test fun assTrack() {
        val f = file("S_TEXT/ASS", listOf(Triple(500L, 1000L, "0,0,Default,,0,0,0,,{\\i1}Hi,{\\i0} you.\\NNext")))
        assertEquals("1\n00:00:00,500 --> 00:00:01,500\nHi, you.\nNext\n", MkvCues.subtitleText(reader(f), 1))
    }

    @Test fun notSubtitle() = assertNull(MkvCues.subtitleText(reader(file("S_TEXT/UTF8", listOf(Triple(0L, 1L, "x")))), 2))

    @Test fun signsAndSongsAreLeftOut() {
        fun line(style: String, text: String, effect: String = "") = "1,0,$style,,0,0,0,$effect,$text"
        assertEquals("Hello there.", MkvCues.assText(line("Default", "Hello there."), 2000))
        assertEquals("Up here!", MkvCues.assText(line("Default", "{\\an8}Up here!"), 2000))
        // Dialogue placed by hand stays; one frame of a moving sign in a dialogue style goes
        assertEquals("Wait!", MkvCues.assText(line("Default", "{\\pos(320,60)}Wait!"), 1500))
        assertEquals("", MkvCues.assText(line("Default", "{\\pos(320,180)}Tempest"), 40))
        assertEquals("", MkvCues.assText(line("Signs", "Lake Siss"), 3000))
        assertEquals("", MkvCues.assText(line("OP-Romaji", "{\\k20}Ka{\\k30}ze"), 3000))
        assertEquals("", MkvCues.assText(line("Map", "{\\move(10,10,90,90)}Tempest"), 3000))
        assertEquals("", MkvCues.assText(line("Note", "Sealed Cave", "Banner;20"), 3000))
    }
}
