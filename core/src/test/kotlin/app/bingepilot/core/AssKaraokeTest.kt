package app.bingepilot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class AssKaraokeTest {
    private val head = """
        [Script Info]
        PlayResX: 1920
        PlayResY: 1080

        [V4+ Styles]
        Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
        Style: Default,Arial,60,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,1,2,10,10,40,1
        Style: OP,Arial,48,&H00FFFFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,1,8,10,10,40,1

        [Events]
        Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
    """.trimIndent()

    private fun dialogues(ass: String) = ass.lines().filter { it.startsWith("Dialogue:") }
    private fun texts(ass: String) = dialogues(ass).map { it.substringAfter("}", it.split(",", limit = 10)[9]) }

    /** Syllables laid out as a template does: centers, about 0.56 em a letter at 48px, a space between words. */
    private fun syllables(words: List<List<String>>, y: Int): List<Pair<Int, String>> {
        val out = ArrayList<Pair<Int, String>>()
        var x = 500.0
        words.forEachIndexed { wi, w ->
            if (wi > 0) x += 0.28 * 48
            w.forEach { s -> val width = AssKaraoke.width(s) * 48; out += (x + width / 2).toInt() to s; x += width }
        }
        return out
    }

    @Test fun untouchedWithoutTemplateOrDrawing() {
        val ass = "$head\nDialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,{\\pos(960,900)}Hello there"
        assertSame(ass, AssKaraoke.flatten(ass))
    }

    @Test fun templateLayersBecomeOneLine() {
        val sy = syllables(listOf(listOf("Hon", "tou"), listOf("no"), listOf("bo", "ku")), 70)
        val lines = ArrayList<String>()
        // Base layers for the whole line (two glow layers), a highlight per syllable, a drawn particle
        for (layer in listOf(0, 2)) sy.forEach { (x, s) -> lines += "Dialogue: $layer,0:00:22.76,0:00:26.83,OP,,0,0,0,fx,{\\an5\\pos($x,70)}{\\blur4\\fad(150,150)}$s" }
        sy.forEachIndexed { i, (x, s) ->
            repeat(5) { lines += "Dialogue: 4,0:00:2${3 + i / 2}.${i % 2 * 5}0,0:00:2${3 + i / 2}.${i % 2 * 5 + 4}0,OP,,0,0,0,fx,{\\an5\\pos($x,70)\\t(0,50,\\fscx150)}$s" }
        }
        lines += "Dialogue: 3,0:00:23.00,0:00:24.00,OP,,0,0,0,fx,{\\an5\\move(500,40,520,90)\\p1}m -4 0 b -4 -2 -2 -4 0 -4"
        lines += "Dialogue: 0,0:00:30.00,0:00:32.00,Default,,0,0,0,,Dialogue stays"
        val out = AssKaraoke.flatten(head + "\n" + lines.joinToString("\n"))
        assertEquals(listOf("Hontou no boku", "Dialogue stays"), texts(out))
        val lyric = dialogues(out).first()
        assertTrue(lyric, lyric.startsWith("Dialogue: 0,0:00:22.76,0:00:26.83,OP,"))
        assertTrue(lyric, "\\an5\\pos(" in lyric && ",70)" in lyric)
    }

    @Test fun beforeAndAfterHalvesJoin() {
        // Unsung part: line start to each syllable's time; sung part: that time to the line end.
        // The first syllable's unsung part lasts no time at all, and the next line starts there.
        val sy = syllables(listOf(listOf("Ko", "no"), listOf("ga", "kkyuu")), 74)
        val times = listOf("44.10", "44.65", "44.93", "45.61")
        val lines = ArrayList<String>()
        sy.forEachIndexed { i, (x, s) ->
            lines += "Dialogue: 0,0:22:44.10,0:22:${times[i]},OP,,0,0,0,fx,{\\an5\\pos($x,74)}$s"
            lines += "Dialogue: 2,0:22:${times[i]},0:22:53.94,OP,,0,0,0,fx,{\\an5\\pos($x,74)}$s"
        }
        // The line before ends where this one starts, at the same place
        syllables(listOf(listOf("Ni", "ji")), 74).forEach { (x, s) ->
            lines += "Dialogue: 2,0:22:39.55,0:22:44.10,OP,,0,0,0,fx,{\\an5\\pos($x,74)}$s"
        }
        val out = AssKaraoke.flatten(head + "\n" + lines.joinToString("\n"))
        assertEquals(listOf("Niji", "Kono gakkyuu"), texts(out))
        assertTrue(dialogues(out)[1].startsWith("Dialogue: 0,0:22:44.10,0:22:53.94,"))
    }

    @Test fun letterByLetterEnglishGetsItsSpaces() {
        val sy = syllables("The beginning is always".split(' ').map { w -> w.map { it.toString() } }, 676)
        val lines = sy.map { (x, s) -> "Dialogue: 0,0:01:11.79,0:01:16.61,OP,,0,0,0,fx,{\\an5\\move($x,676,${x + 4},676)}$s" }
        val out = AssKaraoke.flatten(head + "\n" + lines.joinToString("\n"))
        assertEquals(listOf("The beginning is always"), texts(out))
    }

    @Test fun japaneseSyllablesStayWhole() {
        // だ is E3 81 A0 in UTF-8: read as Latin-1 its last byte looked like a space and was trimmed
        val lines = listOf("だ" to 600, "れ" to 660, "か" to 720).flatMap { (s, x) ->
            listOf(0, 2).map { "Dialogue: $it,0:00:10.00,0:00:14.00,OP,,0,0,0,fx,{\\an5\\pos($x,60)}$s" }
        }
        val out = AssKaraoke.flatten(head + "\n" + lines.joinToString("\n"))
        assertEquals(listOf("だれか"), texts(out))
    }

    @Test fun templateLineWithoutPlaceIsShownOnce() {
        val lines = (0..3).map { "Dialogue: $it,0:00:10.00,0:00:14.00,OP,,0,0,0,fx,{\\blur$it\\fad(100,100)}Whole sung line" }
        val out = AssKaraoke.flatten(head + "\n" + lines.joinToString("\n"))
        assertEquals(listOf("Whole sung line"), dialogues(out).map { it.split(",", limit = 10)[9] })
    }

    @Test fun noStyleColumnNoCrash() {
        val ass = "[Events]\nFormat: Start, End, Text\nDialogue: 0:00:01.00,0:00:02.00,{\\p1}m 0 0 l 1 1"
        AssKaraoke.flatten(ass)
    }

    @Test fun matroskaLinesOneAtATime() {
        // As Media3 gives an ASS track inside Matroska: a fixed Format, one Dialogue a sample
        val fmt = "Format: Start, End, ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text"
        val fx = "Dialogue: 0:00:22.76,0:00:26.83,12,4,OP,,0,0,0,fx,{\\an5\\pos(666,70)\\blur4}Hon"
        val draw = "Dialogue: 0:00:23.00,0:00:24.00,13,3,OP,,0,0,0,,{\\an5\\move(500,40,520,90)\\p1}m -4 0 b -4 -2"
        val talk = "Dialogue: 0:00:30.00,0:00:32.00,14,0,Default,,0,0,0,,Dialogue stays"
        assertEquals("", AssKaraoke.withoutTemplate(fx, fmt))
        assertEquals("", AssKaraoke.withoutTemplate(draw, fmt))
        assertSame(talk, AssKaraoke.withoutTemplate(talk, fmt))
        // A whole file brings its own Format
        val file = "$head\n" + "Dialogue: 0,0:00:22.76,0:00:26.83,OP,,0,0,0,fx,{\\pos(1,1)}Hon\nDialogue: 0,0:00:30.00,0:00:32.00,Default,,0,0,0,,Stays"
        assertEquals(listOf("Stays"), texts(AssKaraoke.withoutTemplate(file)))
    }

    @Test fun drawingsLeaveOrdinaryLines() {
        val ass = head + "\n" +
            "Dialogue: 0,0:00:05.00,0:00:06.00,Default,,0,0,0,,{\\pos(100,100)\\p1}m 0 0 l 100 0 100 100 0 100\n" +
            "Dialogue: 0,0:00:07.00,0:00:08.00,Default,,0,0,0,,{\\p1}m 0 0 l 5 5{\\p0}Sign text"
        val out = AssKaraoke.flatten(ass)
        assertEquals(1, dialogues(out).size)
        assertFalse(out, "m 0 0" in out)
        assertTrue(out, "Sign text" in out)
    }

    /** Real fansub files, when a folder of them is given: -Dkara.dir=<dir>. Prints the rebuilt lyrics. */
    @Test fun realFiles() {
        val dir = System.getProperty("kara.dir")?.let(::File)
        assumeTrue(dir != null && dir.isDirectory)
        dir!!.listFiles { f -> f.extension == "ass" }!!.sorted().forEach { f ->
            val src = f.readText()
            val t0 = System.nanoTime()
            val out = AssKaraoke.flatten(src)
            println("== ${f.name}: ${dialogues(src).size} -> ${dialogues(out).size} lines, ${(System.nanoTime() - t0) / 1_000_000} ms")
            dialogues(out).filter { "\\an" in it && "\\pos(" in it.substringBefore("}") }.forEach { println("  " + it.split(",", limit = 10).let { p -> "${p[1]} ${p[3]} | ${p[9]}" }) }
            assertFalse(f.name, out.lines().any { it.startsWith("Dialogue:") && Regex(""",fx,""").containsMatchIn(it) })
        }
    }
}
