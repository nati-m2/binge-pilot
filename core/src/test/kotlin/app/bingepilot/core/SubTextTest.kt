package app.bingepilot.core

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class SubTextTest {
    @Test fun srt() {
        val c = SubText.parse("1\r\n00:00:08,470 --> 00:00:11,940\r\n<i>\"A mystical potion</i>\r\nthat cures all.\"\r\n\r\n2\r\n00:01:02,5 --> 00:01:04,000\r\nHi\r\n")
        assertEquals(2, c.size)
        assertEquals(8470L, c[0].startMs); assertEquals("\"A mystical potion\nthat cures all.\"", c[0].text)
        assertEquals(62500L, c[1].startMs)
    }

    @Test fun vttAndAss() {
        assertEquals(4856L, SubText.parse("WEBVTT\n\n00:04.856 --> 00:06.000 line:90%\nHello\n").single().startMs)
        val a = SubText.parse("[Events]\nDialogue: 0,0:00:04.85,0:00:08.29,Default,,0,0,0,,{\\i1}Up\\Nthere, ok\n")
        assertEquals("Up\nthere, ok", a.single().text); assertEquals(4850L, a.single().startMs)
    }

    @Test fun roundTrip() {
        val c = listOf(SubText.Cue(3_723_004, 3_725_000, "שלום"))
        assertEquals("1\n01:02:03,004 --> 01:02:05,000\nשלום\n", SubText.toSrt(c))
        assertEquals(c, SubText.parse(SubText.toSrt(c)))
    }

    @Test fun ltrOrder() {
        assertEquals("?מי אתה", SubText.ltrOrder("מי אתה?"))
        assertEquals("!ליין-", SubText.ltrOrder("-ליין!"))
        assertEquals(".\"שיקוי מיסטי\"", SubText.ltrOrder("\"שיקוי מיסטי\"."))
        assertEquals("...בפרקים הקודמים", SubText.ltrOrder("בפרקים הקודמים..."))
        assertEquals("D-Rank שער", SubText.ltrOrder("D-Rank שער"))
    }

    @Test fun flatAndWrap() {
        assertEquals("go back to that castle", SubText.flat("go back to\n that castle"))
        assertEquals("אבל לחזור לטירה\nהזאת כפי שאני עכשיו", SubText.wrap("אבל לחזור לטירה הזאת כפי שאני עכשיו", 30))
    }

    @Test fun speakers() {
        assertEquals(listOf("Where's my wife?", "Your wife -- She's gone."), SubText.speakers("-Where's my wife? -Your wife -- She's gone."))
        assertEquals(listOf("Do you have any snacks?", "Uh, yeah."), SubText.speakers("- Do you have any snacks?\n- Uh, yeah."))
        assertEquals(listOf("Hi.", "Hello there, you."), SubText.speakers("Hi.\n-Hello there,\nyou."))
        assertEquals(listOf("Okay."), SubText.speakers("-Okay."))
        assertEquals(null, SubText.speakers("Your wife -- She's gone."))
        assertEquals(null, SubText.speakers("-- and then"))
        assertEquals(null, SubText.speakers("I'm not freaked out by-\nit's..."))
    }

    @Test fun sentenceCase() {
        assertEquals("Understood. Be careful.", SubText.sentenceCase("UNDERSTOOD. BE CAREFUL."))
        assertEquals("I know what I saw!", SubText.sentenceCase("I KNOW WHAT I SAW!"))
        assertEquals("FBI", SubText.sentenceCase("FBI"))
        assertEquals("Hello NASA", SubText.sentenceCase("Hello NASA"))
    }

    @Test fun pieces() {
        fun c(s: Long, e: Long, t: String) = SubText.Cue(s, e, t)
        val cues = listOf(
            c(0, 1000, "Uh, I thought Santa"), c(1200, 2000, "was real."),
            c(2100, 3000, "...you have your robotics, and I\njust want to be awesome..."), c(3100, 4000, "...in space."),
            c(4100, 5000, "-Hi. -Hello."),
            c(9000, 9500, "Wait"), c(20000, 21000, "here"), // too far apart
            c(21500, 22000, "Done."), c(22100, 23000, "okay"),
        )
        val p = SubText.pieces(cues)
        assertEquals(SubText.Piece("Uh, I thought Santa was real.", listOf(0, 1)), p[0])
        assertEquals(SubText.Piece("...you have your robotics, and I just want to be awesome in space.", listOf(2, 3)), p[1])
        assertEquals(listOf(SubText.Piece("Hi.", listOf(4), true), SubText.Piece("Hello.", listOf(4), true)), p.subList(2, 4))
        assertEquals(listOf(listOf(5), listOf(6), listOf(7), listOf(8)), p.drop(4).map { it.cues })
    }

    @Test fun splitAndAssemble() {
        assertEquals(listOf("אחת שתיים", "שלוש ארבע"), SubText.split("אחת שתיים שלוש ארבע", listOf(10, 10)))
        assertEquals(listOf("אחת", "…"), SubText.split("אחת", listOf(5, 5)))
        // "As a result," / "there's a high chance…": the cut goes after the comma, not inside "כתוצאה מכך"
        assertEquals(listOf("כתוצאה מכך,", "יש סיכוי גבוה כי יותר עימות פוליטי יתרחש בתוך הארמון."),
            SubText.split("כתוצאה מכך, יש סיכוי גבוה כי יותר עימות פוליטי יתרחש בתוך הארמון.", listOf(12, 72)))
        // "Better. I went to the drugstore" / "and bought…": a full stop far from the share does not pull the cut
        assertEquals(listOf("טוב יותר. הלכתי לבית המרקחת", "וקניתי שם תרופה נגד שיעול."),
            SubText.split("טוב יותר. הלכתי לבית המרקחת וקניתי שם תרופה נגד שיעול.", listOf(31, 27)))
        val cues = listOf(SubText.Cue(0, 1, "Uh, I thought Santa"), SubText.Cue(2, 3, "was real."), SubText.Cue(4, 5, "-Hi. -Hello."))
        val p = SubText.pieces(cues)
        val t = SubText.assemble(cues, p, listOf("אה, חשבתי שסנטה היה אמיתי.", "היי.", "שלום."))
        assertEquals(listOf("אה, חשבתי שסנטה", "היה אמיתי.", "-היי.\n-שלום."), t)
    }
    @Test fun credits() {
        listOf("www.1000fr.Com presents", "Leverage s01e07 capture:evelyn~zx@frm sync:x@frs", "Subtitles by DJJ",
            "Synced and corrected by kinglouisxx", "Visit OpenSubtitles", "http://x.org", "Captioned by Media Access Group").forEach { assertTrue(it, SubText.isCredit(it)) }
        listOf("Thanks. I'll see you.", "Sync your watches.", "I sent it to Nate.", "He translated it.", "You're at 35%.",
            "The letter was translated by my aunt.", "Lip sync and dance!", "It was encoded by the Germans.", "Dr. T.V. said so.")
            .forEach { assertFalse(it, SubText.isCredit(it)) }
    }
    @Test fun credit() {
        val late = listOf(SubText.Cue(10_000, 12_000, "א"), SubText.Cue(13_000, 14_000, "ב"))
        // Display order for a left-to-right line, as the player shows subtitles (reads "תורגם על ידי OpusSubPilot")
        assertEquals(listOf(SubText.Cue(6_500, 9_500, "OpusSubPilot תורגם על ידי")) + late, SubText.withCredit(late, "he"))
        assertEquals("ترجمة OpusSubPilot", SubText.creditLine("ar"))
        // Dialogue at once: the first quiet of 4 s, not after the last line (it may be past the video's end)
        val early = listOf(SubText.Cue(1_000, 2_000, "a"), SubText.Cue(3_000, 5_000, "b"), SubText.Cue(4_000, 6_000, "c"),
            SubText.Cue(11_000, 12_000, "d"))
        assertEquals(early.take(3) + SubText.Cue(6_500, 9_500, "Traducido por OpusSubPilot") + early[3], SubText.withCredit(early, "es"))
        // No quiet at all: after the last line
        val packed = listOf(SubText.Cue(500, 3_000, "a"), SubText.Cue(3_500, 6_000, "b"))
        assertEquals(packed + SubText.Cue(6_500, 9_500, "Translated by OpusSubPilot"), SubText.withCredit(packed, "en"))
        assertEquals("Translated by OpusSubPilot", SubText.creditLine("ja"))
        for (name in listOf("OpusSubPilot", "OpusSubPilot 2", "OpusSubPilot Dracula", "OpusSubPilot Robin Hood")) for (lang in listOf("he", "ar", "es", "ru"))
            assertEquals(name, SubText.creditedTo(SubText.toSrt(SubText.withCredit(late, lang, name))))
        assertEquals(emptyList<SubText.Cue>(), SubText.withCredit(emptyList(), "he"))
    }

    @Test fun ourOwnNameOnAServer() {
        for (name in listOf("OpusSubPilot", "OpusSubPilot 2", "OpusSubPilot Nemo")) { assertEquals(name, SubText.uploadedBy(name)); assertEquals(name, SubText.uploadedBy("$name.srt")) }
        for (t in listOf(null, "", "Show.S01E01.WEB", "by OpusSubPilot Nemo", "OpusSubPilot nemo", "OpusSubPilot Nemo.en")) assertNull(t, SubText.uploadedBy(t))
    }

    @Test fun theNameSaysWhatItIs() {
        val e = Item("7", ItemType.Episode, "The Third", showTitle = "Slime", parentIndex = 1, index = 22)
        assertEquals("Slime S01E22 - OpusSubPilot Nemo", SubText.signed(e, "OpusSubPilot Nemo"))
        assertEquals("Slime The Third - OpusSubPilot", SubText.signed(e.copy(index = null), "OpusSubPilot"))
        assertEquals("Film (2010) - OpusSubPilot 2", SubText.signed(Item("8", ItemType.Movie, "Film", year = 2010), "OpusSubPilot 2"))
        assertEquals("היהודים באים S02E10 - OpusSubPilot Nemo", SubText.signed(e.copy(showTitle = "היהודים באים", parentIndex = 2, index = 10), "OpusSubPilot Nemo"))
        assertEquals("a file name", "Face Off What - OpusSubPilot Nemo", SubText.signed(Item("9", ItemType.Movie, "Face/Off: \"What?\"\n"), "OpusSubPilot Nemo"))
        // Whatever the title, the server's copy is known as ours, and the name fits a file system
        for (t in listOf("Star Trek - Discovery", "S.W.A.T.", "OpusSubPilot Zeus", "???", "", "א".repeat(300), "😀".repeat(90), "話".repeat(120))) {
            val n = SubText.signed(e.copy(showTitle = t), "OpusSubPilot Nemo")
            assertEquals(t, "OpusSubPilot Nemo", SubText.uploadedBy(n)); assertEquals(t, "OpusSubPilot Nemo", SubText.uploadedBy("$n.srt"))
            assertTrue(t, n.toByteArray().size < 200); assertFalse(t, n.contains('\uFFFD') || n.first() == ' ')
            assertTrue("$t: the episode stays", "S01E22 - " in n)
        }
        assertNull("another file's", SubText.uploadedBy("Slime S01E22 - OpusSubPilot Nemo.en"))
        // On screen, on that episode's own page, its name would only push the model and the language out
        val t = Track("1", TrackType.Subtitle, title = "Slime S01E22 - OpusSubPilot Nemo", label = "Slime S01E22 - OpusSubPilot Nemo (Hebrew SRT External)")
        assertEquals("OpusSubPilot Nemo (Hebrew SRT External)", t.displayName)
        assertEquals("Slime S01E22 WEB (Hebrew)", t.copy(title = "Slime S01E22 WEB", label = "Slime S01E22 WEB (Hebrew)").displayName)
    }

    @Test fun aTranslationMadeAgainOverTheOld() {
        fun c(from: Long, to: Long, t: String) = SubText.Cue(from, to, t)
        val old = listOf(c(0, 3_000, "OpusSubPilot 2 x"), c(5_000, 7_000, "a"), c(7_100, 9_000, "b"), c(20_000, 24_000, "c"), c(30_000, 31_000, "d"))
        assertEquals("none ready: the old one, without its credit", old.drop(1), SubText.over(old, emptyList()))
        // The same English: line for line
        assertEquals(listOf(old[1], c(7_100, 9_000, "B"), old[3], old[4]), SubText.over(old, listOf(c(7_100, 9_000, "B"))))
        // Another English: times a little off, one line of two, two of one
        assertEquals(listOf(c(5_100, 9_100, "AB"), c(20_200, 22_000, "C1"), c(22_100, 24_100, "C2"), old[4]),
            SubText.over(old, listOf(c(20_200, 22_000, "C1"), c(5_100, 9_100, "AB"), c(22_100, 24_100, "C2"))))
        // Next to each other, or over a little: both stay
        assertEquals(listOf(c(3_000, 5_200, "z")) + old.drop(1), SubText.over(old, listOf(c(3_000, 5_200, "z"))))
        assertEquals("all ready", old.drop(1).map { it.copy(text = "n") }, SubText.over(old, old.drop(1).map { it.copy(text = "n") }))
    }

    @Test fun withoutSdh() {
        fun c(t: String) = SubText.Cue(0, 1000, t)
        val out = SubText.withoutSdh(listOf(
            c("[wind blowing]"),
            c("[WOMAN] This is medicine."),
            c("-[sighs]\n-What?"),
            c("MAN: Wait, what did you just say?"),
            c("(laughs)\nThat's funny."),
            c("I said (quietly) no."),
            c("♪ La la la ♪"),
        )).map { it.text }
        assertEquals(listOf("This is medicine.", "-What?", "Wait, what did you just say?", "That's funny.", "I said (quietly) no.", "♪ La la la ♪"), out)
    }

    @Test fun sentences() {
        assertEquals(listOf("Then who is?", "It's just the two of us."), SubText.sentences("Then who is? It's just the two of us."))
        assertEquals(listOf("Mr. Haller called Dr. Berg.", "He's late."), SubText.sentences("Mr. Haller called Dr. Berg. He's late."))
        assertEquals(listOf("J. Edgar was here."), SubText.sentences("J. Edgar was here."))
        assertEquals(listOf("Wait... what?"), SubText.sentences("Wait... what?"))
        assertEquals(listOf("Wait...", "What?"), SubText.sentences("Wait... What?"))
        assertEquals(listOf("\"Go!\"", "He ran."), SubText.sentences("\"Go!\" He ran."))
        assertEquals(listOf("It's 5 p.m. now."), SubText.sentences("It's 5 p.m. now."))
        assertEquals(listOf("Just one punch!", "One punch!"), SubText.sentences("Just one punch! One punch!"))
        assertEquals(emptyList<String>(), SubText.sentences("  "))
        assertEquals(listOf("No.", "I don't know him."), SubText.sentences("No. I don't know him."))
        assertEquals(listOf("He is No. 5 now."), SubText.sentences("He is No. 5 now."))
        assertEquals(listOf("So am I.", "Let's go."), SubText.sentences("So am I. Let's go."))
    }

    @Test fun bySentenceJoinsBack() {
        val out = SubText.bySentence(listOf("Go. Run.", "C?", "")) { all -> all.map { "<$it>" } }
        val sep = SubText.SENTENCE_SEP
        assertEquals(listOf("<Go.>$sep<Run.>", "<C?>", "<>"), out)
    }

    @Test fun unstutterBrokenOff() {
        assertEquals("", SubText.unstutter("Wh-Wh-Wh-Wh-Wh\u2014"))
        assertEquals("What do I do?", SubText.unstutter("Wh\u2014 What do I do?"))
        assertEquals("the end", SubText.unstutter("Th- the end"))
        assertEquals("I- I don't know", SubText.unstutter("I- I don't know"))
        assertEquals("X-ray", SubText.unstutter("X-ray"))
        // Words, not the rest of a stutter
        listOf("He sold his TV\u2014 and left.", "Plan B-- we run.", "The 3D\u2014 thing", "until after the 19th-- only patients", "The T- shirt too.", "Dr\u2014 it's you?")
            .forEach { assertEquals(it, SubText.unstutter(it)) }
        assertEquals("Good to see you, boy!", SubText.unstutter("W-- Good to see you, boy!"))
        assertEquals("Oh, What?", SubText.unstutter("Oh, W-- What?"))
        assertEquals("my sister, she drove", SubText.unstutter("my sister, sh-- she drove"))
    }

    @Test fun captioningSponsor() {
        assertTrue(SubText.isCredit("Captioning sponsored by CBS"))
        assertTrue(SubText.isCredit("Captioning made possible by Warner Bros."))
        assertFalse(SubText.isCredit("The show was sponsored by my uncle"))
    }

    @Test fun interjectionStaysWithASentence() {
        assertEquals(listOf("Hmph. I don't care.", "He can go."), SubText.sentences("Hmph. I don't care. He can go."))
        assertEquals(listOf("Fine. Tch."), SubText.sentences("Fine. Tch."))
        assertEquals(listOf("Hmph."), SubText.sentences("Hmph."))
        assertEquals(listOf("Huh?", "What?"), SubText.sentences("Huh? What?"))
    }

    @Test fun pieceBackBySentence() {
        val sep = SubText.SENTENCE_SEP
        val cues = listOf(SubText.Cue(0, 1000, "Yeah, when you work down here as long as I did,"),
            SubText.Cue(1100, 2000, "you find a few secret spots. I got you a latte."))
        val p = SubText.pieces(cues)
        assertEquals(1, p.size)
        // The second sentence lies in the second cue only: it goes there whole, only the first is cut
        val t = SubText.assemble(cues, p, listOf("כן, כשעובדים פה כמוני, מוצאים כמה מקומות סודיים.${sep}הבאתי לך לאטה."))
        assertEquals("כן, כשעובדים פה כמוני,", t[0])
        assertTrue(t[1], t[1].endsWith("סודיים. הבאתי לך לאטה."))
    }

    @Test fun cutAtTheCommaWhereTheEnglishPauses() {
        val he = "לא, אני אוכל להישאר איתך כל הזמן, כדי שנוכל לעשות עוד יותר דברים כיפיים ביחד."
        assertEquals("לא, אני אוכל להישאר איתך כל הזמן,", SubText.split(he, listOf(46, 45), listOf(true))[0])
        assertEquals("לא, אני אוכל להישאר איתך כל הזמן, כדי", SubText.split(he, listOf(46, 45))[0])
    }

    @Test fun romajiLyrics() {
        listOf("Kowasunda bokura no tame ni", "kono sekai wo", "Arinomamade", "Susumunda tobira no saki ni")
            .forEach { assertTrue(it, SubText.isRomaji(it)) }
        listOf("Do you hate me?", "Take a minute", "Tanaka Hanako", "Minami!", "Ayamachi wa is it bitter?", "I see.",
            "Yamada Taro", "No... Hanako Yamada?!", "Kagome is the Curse Lord.", "Go home now", "No, no, no!", "Hey You follow me",
            "I see someone.", "Are you here to see someone?", "Take me to someone.", "Yo, are you here?", "I suppose so.", "A machine gun!", "Attention!", "Hiroshima!").forEach { assertFalse(it, SubText.isRomaji(it)) }
        assertFalse(SubText.isRomaji("a".repeat(20_000)))
    }
}
