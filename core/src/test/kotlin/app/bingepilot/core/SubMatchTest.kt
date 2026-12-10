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

    @Test fun xNotation() =
        assertEquals(Fit.Other, SubMatch.fit("The.Ark.3x02.HDTV", "The Ark", 3, 1))
}
