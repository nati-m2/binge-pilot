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
        // "Chronicles" alone made Arthdal Chronicles Unknown, and SubPilot listed it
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

    /** Other shows that share a word, and anime names of this episode. */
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

    /** Two words from the end of a long title are another show's. */
    @Test fun randomShowsCorpus() {
        val crusade = "Our Last Crusade or the Rise of a New World"
        assertEquals(SubMatch.Fit.Unknown, SubMatch.fit("Brave.New.World.US.S01E07.1080p.WEB.H264-GHOSTS", crusade, 1, 7))
        assertEquals(SubMatch.Fit.Unknown, SubMatch.fit("primeval.new.world.s01e08.hdtv.x264-2hd-heb", crusade, 1, 8))
        assertEquals(SubMatch.Fit.Yes, SubMatch.fit("[CR] Our Last Crusade or the Rise of a New World S01E03", crusade, 1, 3))
        val frame = "Failure Frame: I Became the Strongest and Annihilated Everything with Low-Level Spells"
        assertEquals(SubMatch.Fit.Yes, SubMatch.fit("Failure.Frame.S01E01.1080p.AMZN.WEB-DL", frame, 1, 1))
    }

    /** OpenSubtitles' list by IMDb id decides when known. */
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

    private fun ep(show: String, s: Int, e: Int) = Item("1", ItemType.Episode, "", showTitle = show, parentIndex = s, index = e)
    private fun shown(item: Item, listed: Boolean?, vararg names: String, mode: String = "dim", perfect: Boolean = false) =
        SubMatch.arrange(item, names.map { SubtitleResult(it, it, "en", listed = listed, perfectMatch = perfect) }, mode).map { it.first.name }

    /** A server with no id for the episode searches by words: another show's results never show, in either mode. */
    @Test fun anotherShowNeverShows() {
        val a = ep("The Lantern Diaries", 2, 9)
        val others = arrayOf("Vampire Diaries - 209 - Katerina", "the.carrie.diaries.209.hdtv-lol.en", "The.O.C.S02E09.AMZN-WEB-DL.1080p",
            "The.Vampire.Diaries.S02E09.Katerina.1080p.BluRay.x264-OFT-eng", "THECAR~1-heb", "The Untamed 9", "Red Shoe Diaries S02E09 - Hotline")
        for (mode in listOf("dim", "hide")) for (listed in listOf(null, false)) {
            assertEquals(emptyList<String>(), shown(a, listed, *others, mode = mode))
            val mine = "The.Lantern.Diaries.s02e09.WEBDL-1080p.ToonsHub"
            assertEquals(listOf(mine), shown(a, listed, *others, mine, mode = mode))
        }
        assertEquals(Fit.Other, SubMatch.fit("Vampire Diaries - 209 - Katerina", "The Lantern Diaries", 2, 9))
        assertEquals(emptyList<String>(), shown(ep("The Man Who Sailed to Earth", 1, 9), false, "The.Last.Man.on.Earth.S01E09.DVDRip.X264-REWARD"))
        // Nor is one tried, or used as the timing reference
        val r = SubtitleResult("v", others[0], "en")
        assertEquals(emptyList<SubtitleResult>(), RefPick.rank(listOf(r), null, SubMatch.names(a)))
        org.junit.Assert.assertTrue(SubScore.percent(SubScore.score(listOf(r), null, SubMatch.names(a)).single().p) < SubScore.TRY)
    }

    /** What must stay: listed under the id by any name, the title's own name when it is not listed, a name that can't tell. */
    @Test fun oursStays() {
        val a = ep("The Lantern Diaries", 2, 9)
        assertEquals(listOf("Kusuriya no Hitorigoto - 33", "E 09"), shown(a, true, "Kusuriya no Hitorigoto - 33", "E 09"))
        assertEquals(1, shown(ep("Failure Frame: I Became the Strongest and Annihilated Everything with Low-Level Spells", 1, 1), false,
            "[SubsPlease] Failure Frame - 01 (1080p)").size)
        assertEquals(1, shown(ep("A Winter Logbook of My Fiancée Who Calls Herself a Pirate", 1, 2), null,
            "A.Winter.Logbook.of.My.Fiancee.Who.Calls.Herself.a.Pirate.S01E02.WEB").size)
        assertEquals(1, shown(ep("Leverage", 1, 2), null, "ליברג' עונה 1 פרק 2").size)
        assertEquals(1, shown(ep("転生したらスライムだった件", 1, 2), null, "Slime Season One Two").size)
        val sonarr = "The Lantern Diaries (2023) {tvdb-100001} - s02e09 - [WEBDL-1080p] - [ToonsHub]"
        assertEquals(Fit.Yes, SubMatch.fit(sonarr, "The Lantern Diaries", 2, 9)); assertEquals(1, shown(a, null, sonarr).size)
        // The show's other episode: per the setting, when one of this episode is there
        val two = arrayOf("The.Lantern.Diaries.S02E09.WEB", "The.Lantern.Diaries.S02E10.WEB")
        assertEquals(two.toList(), shown(a, null, *two)); assertEquals(two.take(1), shown(a, null, *two, mode = "hide"))
        // A cut list says nothing of a file it does not have
        assertEquals(null, SubtitleIndex.Files(setOf("1"), whole = false).has("2")); assertEquals(false, SubtitleIndex.Files(setOf("1"), whole = true).has("2"))
    }

    /** Uploads tagged with the wrong file: a hash match that is not under the title's id, and names another. */
    @Test fun aHashMatchOfAnotherTitle() {
        val d = Item("1", ItemType.Movie, "The Quiet Harbor")
        assertEquals(emptyList<String>(), shown(d, false, "Ex.Machina.2015.720p.BluRay.x264-SPARKS", "Criminal.Minds.S10E07.HDTV.x264-LOL", perfect = true))
        assertEquals(1, shown(d, true, "english", perfect = true).size)
        assertEquals(1, shown(d, false, "The.Quiet.Harbor.2016.1080p.BluRay", perfect = true).size)
        // The list unknown: the hash is all there is
        assertEquals(1, shown(d, null, "english", perfect = true).size)
    }

    /** The real API when OS_API_KEY is set: an anime episode lists its three English files and no Hebrew. */
    @Test fun indexLive() {
        val key = System.getenv("OS_API_KEY") ?: return
        val i = SubtitleIndex(key, "BingePilot test")
        assertEquals(setOf("8502623", "8502620", "7792395"), i.files("tt13932680", "en")?.ids)
        assertEquals(emptySet<String>(), i.files("tt13932680", "he")?.ids)
        // "pt" alone finds nothing there: Iron Man has some
        org.junit.Assert.assertTrue(i.files("tt0371746", "pt")!!.ids.isNotEmpty())
    }
}
