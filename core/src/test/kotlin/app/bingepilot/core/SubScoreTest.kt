package app.bingepilot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubScoreTest {
    private fun r(name: String, score: Int, perfect: Boolean = false) = SubtitleResult(name, name, "en", score = score, perfectMatch = perfect)

    private val title = "That Time I Got Reincarnated as a Slime"
    private val file = "/tv/Slime/That Time I Got Reincarnated as a Slime (Dub) Episode 09.ts"

    // an anime episode's search results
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

    @Test fun withoutMemoryTheNamedEpisodeWins() {
        // HorribleSubs names the show and the episode (" - 09"): it fits, and it was the right one
        val s = SubScore.score(e9, file, title, 1, 9)
        assertEquals(264, s[0].result.score)
        // Then the first NF copy (no popularity: the server's order decides which copy is the copy)
        assertEquals(2887, s[1].result.score)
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

    /** A dubbed anime episode: every English result got 1%; the server numbered or named it otherwise. */
    private val s2e1 = listOf(
        r("That Time I Got Reincarnated as a Slime Season 2 - 01.enUS", 5794),
        r("That.Time.I.Got.Reincarnated.as.a.Slime.S02E01.JAPANESE.WEBRip.NF.en", 4747),
        r("That.Time.I.Got.Reincarnated.as.a.Slime.S02E01.JAPANESE.WEBRip.NF.en", 1225))
    private val dubFile = "/media/That Time I Got Reincarnated as a Slime/Season 02 That Time I Got Reincarnated as a Slime (Dub) Episode 01.mp4"
    private fun ep(title: String, s: Int, e: Int) = Item("1", ItemType.Episode, "Rimuru's Busy Life", showTitle = title, parentIndex = s, index = e)

    @Test fun genericNames() {
        // The server numbers it S1E25; the path says Season 02 Episode 01
        val n = SubMatch.names(ep("That Time I Got Reincarnated as a Slime", 1, 25), dubFile)
        assertTrue(n.toString(), SubMatch.Name("That Time I Got Reincarnated as a Slime", 2, 1) in n)
        val s = SubScore.score(s2e1, dubFile, n)
        assertTrue(s.joinToString { "${SubScore.percent(it.p)} ${it.why}" }, s.all { SubScore.percent(it.p) > 30 || "copy" in it.why })
        // A Japanese title on the server: the show's folder names it
        val j = SubScore.score(s2e1, dubFile, SubMatch.names(ep("転生したらスライムだった件", 2, 1), dubFile))
        assertTrue(j.joinToString { "${SubScore.percent(it.p)} ${it.why}" }, j.none { "other" in it.why })
        // Season folders are not the show
        val f = SubMatch.names(ep("X", 2, 1), "/tv/Some Show (2019) [tvdb-1]/Season 02/Some Show - S02E01.mkv")
        assertTrue(f.toString(), f.any { it.title == "Some Show" })
    }

    @Test fun allOtherIsTheServer() {
        // Nothing fits by any name: not 1% each, and none hidden
        // Only the numbers are off (the show's folder names it): none is other
        val m = ep("転生したらスライムだった件", 1, 25)
        val f = "/tv/That Time I Got Reincarnated as a Slime/ep25.mkv"
        assertEquals(emptySet<SubtitleResult>(), SubMatch.others(m, s2e1, f))
        val s = SubScore.score(s2e1, f, SubMatch.names(m, f))
        assertTrue(s.none { "other" in it.why })
        assertEquals(2, RefPick.rank(s2e1, f, SubMatch.names(m, f)).size)
        // Nothing names the show: all stay other
        assertEquals(s2e1.toSet(), SubMatch.others(m, s2e1, "/x/ep25.mkv"))
        // A lone result of another show stays out, and low
        val time = listOf(r("Time.2021.S02E03.1080p.iP.WEB-DL.AAC2.0.H.264-playWEB", 159))
        val s23 = ep("That Time I Got Reincarnated as a Slime", 2, 3)
        assertEquals(time.toSet(), SubMatch.others(s23, time, dubFile))
        assertTrue(SubScore.percent(SubScore.score(time, dubFile, SubMatch.names(s23, dubFile))[0].p) < 10)
        // One that fits: the rest stay another title's
        val mixed = s2e1 + r("That.Time.I.Got.Reincarnated.as.a.Slime.S01E25.WEB", 10)
        assertEquals(s2e1.toSet(), SubMatch.others(ep("That Time I Got Reincarnated as a Slime", 1, 25), mixed, "/x/ep25.mkv"))
    }

    /** Another show with the same numbers: a wrong Hebrew one was tried first, and shown. */
    @Test fun aNameWithoutTheTitleIsUnderTheBar() {
        val names = listOf(SubMatch.Name("Harbor & Pine's Long Winter", 3, 9))
        fun pct(name: String, listed: Boolean? = false) = SubScore.percent(SubScore.score(listOf(SubtitleResult("a", name, "he", listed = listed)), null, names).single().p)
        org.junit.Assert.assertTrue(pct("s03e09.Other . Show-(Some Name)") < SubScore.TRY)
        org.junit.Assert.assertTrue(pct("Harbor.And.Pines.Long.Winter.S03E09.1080p.WEB") >= SubScore.TRY)
        // A name in Hebrew can't tell; one that is not under the episode's id either is another's
        org.junit.Assert.assertTrue(pct("עונה 3 פרק 9", null) >= SubScore.TRY)
        org.junit.Assert.assertTrue(pct("עונה 3 פרק 9") < SubScore.TRY)
    }
}
