package app.bingepilot.core

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

class RefPickTest {
    private fun r(name: String, score: Int = 0, perfect: Boolean = false, sdh: Boolean = false) =
        SubtitleResult(name, name, "en", score = score, hearingImpaired = sdh, perfectMatch = perfect)

    @Test fun releaseParts() {
        val n = "The.Expanse.S03E08.It.Reaches.Out.720p.AMZN.WEB-DL.DDP5.H.264-NTG"
        assertEquals("AMZN", RefPick.source(n))
        assertEquals("WEBDL", RefPick.kind(n))
        assertEquals("NTG", RefPick.group(n))
        assertEquals(3 to 8, RefPick.episode(n))
        assertEquals(3 to 8, RefPick.episode("The Expanse - 3x08 - It Reaches Out"))
        assertEquals("BLURAY", RefPick.kind("The.Expanse.S03E08.1080p.BluRay.x264-YELLOWBiRD"))
        assertEquals("NTB", RefPick.group("/data/tv/Vikings.S05E06.1080p.WEB-DL-NTb.mkv"))
    }

    @Test fun closestReleaseFirstThenScore() {
        val file = "/tv/The.Expanse.S03E08.1080p.AMZN.WEB-DL.DDP5.1.H.264-NTG.mkv"
        val ranked = RefPick.rank(listOf(
            r("Expanse S03E08 It Reaches Out.DVDRip.NonHI", 3944),
            r("The.Expanse.S03E08.1080p.BluRay.x264-YELLOWBiRD", 30347),
            r("The.Expanse.S03E08.It.Reaches.Out.720p.AMZN.WEB-DL.DDP5.H.264-NTG", 2518),
            r("The.Expanse.S03E08.WEB.H264-DEFLATE", 25927),
        ), file, 3, 8).map { it.name }
        assertEquals("The.Expanse.S03E08.It.Reaches.Out.720p.AMZN.WEB-DL.DDP5.H.264-NTG", ranked[0])
        assertEquals("The.Expanse.S03E08.WEB.H264-DEFLATE", ranked[1])
        // The other two are other releases; no popularity decides between them (the user, 2026-12-14)
        assertEquals(setOf("The.Expanse.S03E08.1080p.BluRay.x264-YELLOWBiRD", "Expanse S03E08 It Reaches Out.DVDRip.NonHI"), ranked.drop(2).toSet())
    }

    @Test fun hashMatchFirstEvenForAnotherEpisodeName() {
        // Item 10: the file is named S01E08 but is episode 7; the hash match says E07
        val ranked = RefPick.rank(listOf(
            r("Mayfair.Witches.S01E08.WEB.x264-TG", 9000),
            r("Anne.Rices.Mayfair.Witches.S01E07.Tessa.1080p.AMC.WEB-DL", 100, perfect = true),
            r("Anne.Rices.Mayfair.Witches.S01E06.Something", 99999),
        ), "/tv/Anne.Rices.Mayfair.Witches.S01E08.1080p.WEB.H264-CAKES.mkv", 1, 8).map { it.name }
        assertEquals(listOf("Anne.Rices.Mayfair.Witches.S01E07.Tessa.1080p.AMC.WEB-DL", "Mayfair.Witches.S01E08.WEB.x264-TG"), ranked)
    }

    @Test fun hearingImpairedOnlyWhenNothingElse() {
        assertEquals(listOf("a"), RefPick.rank(listOf(r("a"), r("b", 99, sdh = true)), null).map { it.name })
        assertEquals(1, RefPick.rank(listOf(r("b", sdh = true)), null).size)
    }

    private fun offs(vararg v: Long) = LongArray(100) { v[it % v.size] }

    @Test fun twoThatAgreeWinOverTheFirst() {
        val trials = listOf(
            RefPick.Trial(false, offs(-3100)),   // another release
            RefPick.Trial(false, offs(0)),
            RefPick.Trial(false, offs(120)),     // within 0.3 s of the second
        )
        assertEquals(1, RefPick.choose(trials))
        assertTrue(RefPick.done(trials))
    }

    @Test fun oneReleaseTwiceIsNoAgreement() {
        // 17421: the 720p and 1080p RAWR files agreed, and both were wrong for the Blu-ray
        val trials = listOf(RefPick.Trial(false, offs(90), "RAWR"), RefPick.Trial(false, offs(90), "RAWR"))
        assertFalse(RefPick.done(trials))
        assertEquals(0, RefPick.choose(trials))
        assertEquals("RAWR", RefPick.release("Sherlock and Daughter S01E08 The Last Dance 1080p AMZN WEB-DL DDP5 1 H 264-RAWR[EZTVx.to]"))
        assertTrue(RefPick.done(trials + RefPick.Trial(false, offs(0), "PSA")))
    }

    @Test fun hashMatchThenFirstMatched() {
        assertEquals(1, RefPick.choose(listOf(RefPick.Trial(false, offs(0)), RefPick.Trial(true, offs(40_000)))))
        assertEquals(1, RefPick.choose(listOf(RefPick.Trial(false, null), RefPick.Trial(false, offs(500)))))
        assertNull(RefPick.choose(listOf(RefPick.Trial(true, null), RefPick.Trial(false, null))))
    }

    @Test fun whenToStop() {
        assertTrue(RefPick.done(listOf(RefPick.Trial(true, offs(0)))))
        assertFalse(RefPick.done(listOf(RefPick.Trial(false, offs(0)))))
        assertFalse(RefPick.done(listOf(RefPick.Trial(false, offs(0)), RefPick.Trial(false, offs(-3100)))))
        assertTrue(RefPick.done(listOf(RefPick.Trial(false, null), RefPick.Trial(false, null), RefPick.Trial(false, null))))
    }

    @Test fun agreementNeedsMostLines() {
        val a = LongArray(10) { 0 }
        assertTrue(RefPick.agree(a, LongArray(10) { if (it < 8) 100 else 5000 }))
        assertFalse(RefPick.agree(a, LongArray(10) { if (it < 7) 100 else 5000 }))
    }
}
