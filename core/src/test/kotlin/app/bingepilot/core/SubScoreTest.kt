package app.bingepilot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubScoreTest {
    private fun r(name: String, score: Int, perfect: Boolean = false) = SubtitleResult(name, name, "en", score = score, perfectMatch = perfect)

    private val title = "That Time I Got Reincarnated as a Slime"
    private val file = "/tv/Slime/That Time I Got Reincarnated as a Slime (Dub) Episode 09 - WCOStream [wcostream.cc].ts"

    // Slime S1E9 (item 9432), the search on 2026-12-13
    private val e9 = listOf(
        r("[HorribleSubs] Tensei Shitara Slime Datta Ken - 09 [480p]", 264),
        r("[Erai-raws] Tensei shitara Slime Datta Ken 3rd Season - 09.en", 823),
        r("That.Time.I.Got.Reincarnated.as.a.Slime.S01E09.JAPANESE.WEBRip.NF.en", 2887),
        r("That.Time.I.Got.Reincarnated.as.a.Slime.S01E09.JAPANESE.WEBRip.NF.en", 1215),
        r("Slime Foreign Parts Only s01e09 1080p Bluray", 4726),
    )

    @Test fun families() {
        assertEquals("CR", SubScore.family("[Erai-raws] Tensei shitara Slime Datta Ken - 01 [720p][Multiple Subtitle].3.eng"))
        assertEquals("CR", SubScore.family("[HorribleSubs] Tensei Shitara Slime Datta Ken - 09 [480p]"))
        assertEquals("NF", SubScore.family("That.Time.I.Got.Reincarnated.as.a.Slime.S01E09.JAPANESE.WEBRip.NF.en"))
        assertEquals("NTG", SubScore.family("The.Expanse.S03E08.720p.WEB-DL.DDP5.H.264-NTG"))
    }

    @Test fun anotherSeasonIsAnotherEpisode() {
        assertEquals(3 to 9, RefPick.episode("[Erai-raws] Tensei shitara Slime Datta Ken 3rd Season - 09.en"))
        assertEquals(2 to 5, RefPick.episode("Show Season 2 - 05 [1080p]"))
        assertEquals(2 to 5, RefPick.episode("[SubsPlease] Show S2 - 05 (1080p)"))
        assertEquals(SubMatch.Fit.Other, SubMatch.fit("[Erai-raws] Tensei shitara Slime Datta Ken 3rd Season - 09.en", title, 1, 9))
    }

    @Test fun withoutMemoryPopularWins() {
        val s = SubScore.score(e9, file, title, 1, 9)
        assertEquals(2887, s[0].result.score)
        // The season-3 file and the foreign-parts one are last
        assertTrue(s.takeLast(2).all { it.p < 0.1 })
        // The second NF copy is below HorribleSubs: one release, one try
        assertTrue(s.indexOfFirst { it.result.score == 264 } < s.indexOfFirst { it.result.score == 1215 })
    }

    @Test fun showFamilyGoesFirst() {
        // Episode 1 confirmed Erai-raws (Crunchyroll): HorribleSubs is the same family
        val s = SubScore.score(e9, file, title, 1, 9, family = "CR")
        assertEquals(264, s[0].result.score)
        assertTrue(s[0].p > 0.8)
    }

    @Test fun hashMatchIsLikely() {
        val s = SubScore.score(listOf(r("Some.Show.S01E01.WEB", 10, perfect = true), r("Some.Show.S01E01.HDTV", 50000)),
            null, "Some Show", 1, 1)
        assertTrue(s[0].result.perfectMatch && s[0].p > 0.9)
    }
}
