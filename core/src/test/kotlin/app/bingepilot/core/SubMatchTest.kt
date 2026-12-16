package app.bingepilot.core

import app.bingepilot.core.SubMatch.Fit
import org.junit.Assert.assertEquals
import org.junit.Test

class SubMatchTest {
    @Test fun sameEpisode() =
        assertEquals(Fit.Yes, SubMatch.fit("Leverage.S01E02.The.Homecoming.Job.720p", "Leverage", 1, 2))

    @Test fun otherEpisode() =
        assertEquals(Fit.Other, SubMatch.fit("Leverage.S01E05.720p.HDTV", "Leverage", 1, 2))

    @Test fun otherShowSameEpisode() =
        assertEquals(Fit.Other, SubMatch.fit("tell.me.you.love.me.s01e04", "Frieren: Beyond Journey's End", 1, 4))

    @Test fun hashMatchWins() =
        assertEquals(Fit.Yes, SubMatch.fit("Show.S01E08.WEB", "Show", 1, 7, perfectMatch = true))

    @Test fun seriesForAMovie() =
        assertEquals(Fit.Other, SubMatch.fit("Oppenheimer.S01E01.1080p", "Oppenheimer", null, null))

    @Test fun movieRelease() =
        assertEquals(Fit.Yes, SubMatch.fit("Oppenheimer.2023.1080p.BluRay.x264", "Oppenheimer", null, null))

    @Test fun otherMovie() =
        assertEquals(Fit.Other, SubMatch.fit("Inception.2010.1080p.BluRay", "Oppenheimer", null, null))

    @Test fun hebrewNameIsUnknown() =
        assertEquals(Fit.Unknown, SubMatch.fit("ליברג' עונה 1 פרק 2", "Leverage", 1, 2))

    @Test fun oneSharedWordIsNotEnough() {
        val t = "I've Been Killing Slimes for 300 Years and Maxed Out My Level"
        assertEquals(Fit.Other, SubMatch.fit("Killing.Eve.S01E04.720p", t, 1, 4))
        assertEquals(Fit.Other, SubMatch.fit("Secret.Level.S01E08.AMZN", "Solo Leveling", 1, 8))
        assertEquals(Fit.Other, SubMatch.fit("Smallville.S06E13.Crimson.1080p", "Ragna Crimson", 1, 13))
        assertEquals(Fit.Yes, SubMatch.fit("Solo.Leveling.S01E08.1080p.WEB", "Solo Leveling", 1, 8))
        assertEquals(Fit.Yes, SubMatch.fit("Dark.Matter.2024.S01E02.WEB", "Dark Matter", 1, 2))
    }

    @Test fun oneLongSharedWordBeforeAMark() {
        // Seirei Gensouki S1E1, 2026-12-14: "Chronicles" alone made Arthdal Chronicles Unknown, and SubPilot listed it
        val t = "Seirei Gensouki: Spirit Chronicles"
        assertEquals(Fit.Other, SubMatch.fit("Arthdal.Chronicles.E01.2019.1080p.NF.WEB-DL.DDP2.0.x264-DEEP_heb", t, 1, 1))
        org.junit.Assert.assertNotEquals(Fit.Other, SubMatch.fit("Seirei.Gensouki.Spirit.Chronicles.E01.2021.1080p.WEB", t, 1, 1))
        assertEquals(Fit.Yes, SubMatch.fit("[SubsPlease] Seirei Gensouki - 01v2 (720p) [BA0D4E5E]_track3_eng", t, 1, 1))
        // A season mark is not a word of the title
        org.junit.Assert.assertNotEquals(Fit.Other, SubMatch.fit("Overlord.S3.E02.BDRIP.FR", "Overlord", 3, 2))
        // Another show by its name: hidden even when every result is another one's (SubPilot does not try it)
        assertEquals(true, SubMatch.anotherTitle("Arthdal.Chronicles.E01.2019.1080p.NF.WEB-DL.DDP2.0.x264-DEEP_heb", listOf(SubMatch.Name(t, 1, 1))))
    }

    @Test fun xNotation() =
        assertEquals(Fit.Other, SubMatch.fit("The.Ark.3x02.HDTV", "The Ark", 3, 1))

    /** A Hebrew subtitle of "Time" (2021) was taken for an anime episode: one word of a long title is not the title. */
    @Test fun oneWordOfALongTitle() {
        val slime = "That Time I Got Reincarnated as a Slime"
        assertEquals(SubMatch.Fit.Other, SubMatch.fit("Time.2021.S02E03.1080p.iP.WEB-DL.AAC2.0.H.264-playWEB", slime, 2, 3))
        assertEquals(SubMatch.Fit.Yes, SubMatch.fit("That.Time.I.Got.Reincarnated.as.a.Slime.S02E03.JAPANESE.WEBRip.NF.en", slime, 2, 3))
        assertEquals(SubMatch.Fit.Yes, SubMatch.fit("Dune.2021.1080p.WEB", "Dune", null, null))
        assertEquals(SubMatch.Fit.Yes, SubMatch.fit("Solo.Leveling.S01E08.1080p", "Solo Leveling", 1, 8))
    }

    /** From the Slime corpus (2026-12-13): other shows that share a word, and anime names of this episode. */
    @Test fun slimeCorpus() {
        val slime = "That Time I Got Reincarnated as a Slime"
        for (n in listOf("once.upon.a.time.407.hdtv-lol", "how.i.met.your.mother.409.hdtv-lol", "OnceUponATime201",
                "How I Met Your Mother Season 04 Episode 03 - I Heart NJ-heb", "[Merchant] Danganronpa 3 ~Despair~ - 09 [720p]"))
            assertEquals(n, SubMatch.Fit.Other, SubMatch.fit(n, slime, 4, 9))
        assertEquals(SubMatch.Fit.Yes, SubMatch.fit("[HorribleSubs] Tensei Shitara Slime Datta Ken - 09 [480p]", slime, 1, 9))
        assertEquals(SubMatch.Fit.Yes, SubMatch.fit("That Time I Got Reincarnated as a Slime - 12.enUS", slime, 1, 12))
        assertEquals(SubMatch.Fit.Unknown, SubMatch.fit("[SubsPlease] Tensei Shitara Slime Datta Ken - 31 (1080p) [E8E18B33]", slime, 2, 7))
        assertEquals(SubMatch.Fit.Unknown, SubMatch.fit("S04E03.Pinciotti.vs.Forman.DVDRip.XviD-FOV", slime, 4, 3))
    }

    /** Seven random shows (2026-12-13): two words from the end of a long title are another show's. */
    @Test fun randomShowsCorpus() {
        val crusade = "Our Last Crusade or the Rise of a New World"
        assertEquals(SubMatch.Fit.Unknown, SubMatch.fit("Brave.New.World.US.S01E07.1080p.WEB.H264-GHOSTS", crusade, 1, 7))
        assertEquals(SubMatch.Fit.Unknown, SubMatch.fit("primeval.new.world.s01e08.hdtv.x264-2hd-heb", crusade, 1, 8))
        assertEquals(SubMatch.Fit.Yes, SubMatch.fit("[CR] Our Last Crusade or the Rise of a New World S01E03", crusade, 1, 3))
        val frame = "Failure Frame: I Became the Strongest and Annihilated Everything with Low-Level Spells"
        assertEquals(SubMatch.Fit.Yes, SubMatch.fit("Failure.Frame.S01E01.1080p.AMZN.WEB-DL", frame, 1, 1))
    }

    /** OpenSubtitles' list by IMDb id decides when known (2026-12-13). */
    @Test fun listedByImdb() {
        val slime = SubMatch.names(Item("1", ItemType.Episode, "", showTitle = "That Time I Got Reincarnated as a Slime", parentIndex = 2, index = 3), null)
        val romaji = SubtitleResult("a", "[Judas] Tensei Shitara Slime Datta Ken - S02E03", "en", listed = true)
        // A romaji name of this show, listed: the name says another title, so Unknown (tried, scored up, never taken unchecked)
        assertEquals(SubMatch.Fit.Unknown, SubMatch.fit(romaji, slime))
        assertEquals(SubMatch.Fit.Yes, SubMatch.fit(romaji.copy(name = "That.Time.I.Got.Reincarnated.as.a.Slime.S02E03"), slime))
        val nf = SubtitleResult("b", "That.Time.I.Got.Reincarnated.as.a.Slime.S02E03.WEBRip.NF", "en", listed = false)
        assertEquals(SubMatch.Fit.Unknown, SubMatch.fit(nf, slime))
        assertEquals(SubMatch.Fit.Yes, SubMatch.fit(nf.copy(listed = null), slime))
        assertEquals("8502623", SubtitleIndex.fileId("/library/streams/8502623"))
        // Listed by hand under the wrong show: the name wins, not taken unchecked
        val crusade = SubMatch.names(Item("2", ItemType.Episode, "", showTitle = "Our Last Crusade or the Rise of a New World", parentIndex = 1, index = 5), null)
        assertEquals(SubMatch.Fit.Unknown, SubMatch.fit(SubtitleResult("c", "The.Last.of.Us.S01E05.Endure.and.Survive.1080p.AMZN.WEB-DL", "he", listed = true), crusade))
    }

    /** The real API when OS_API_KEY is set: an anime episode lists its three English files and no Hebrew. */
    @Test fun indexLive() {
        val key = System.getenv("OS_API_KEY") ?: return
        val i = SubtitleIndex(key, "BingePilot test")
        assertEquals(setOf("8502623", "8502620", "7792395"), i.fileIds("tt13932680", "en"))
        assertEquals(emptySet<String>(), i.fileIds("tt13932680", "he"))
    }
}
