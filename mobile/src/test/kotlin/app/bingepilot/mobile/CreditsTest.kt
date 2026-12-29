package app.bingepilot.mobile

import org.junit.Assert.assertEquals
import org.junit.Test

/** The credits of a model come from its card, with no new app: only the address that is a row of its own leaves the text. */
class CreditsTest {
    @Test fun theAddressIsTheRowBelow() {
        assertEquals("Odin, by natilab\nBased on opus-mt", creditsText("Odin, by natilab\nBased on opus-mt\nLicenses and credits:\nhttps://example.org/a"))
        assertEquals("opus-mt, Helsinki-NLP", creditsText("opus-mt, Helsinki-NLP"))
    }
    @Test fun nobodyIsLeftOut() {
        assertEquals("opus-mt, Helsinki-NLP\nnatilab \u00a9 2026", creditsText("opus-mt, Helsinki-NLP\nhttps://example.org/a\nnatilab \u00a9 2026"))
        assertEquals("UltraBERT: https://example.org/a\nnatilab", creditsText("UltraBERT: https://example.org/a\nnatilab"))
        assertEquals("opus-mt\nnatilab \u00a9 2026", creditsText("opus-mt\nLicenses:\nhttps://example.org/a\nnatilab \u00a9 2026"))
    }
}
