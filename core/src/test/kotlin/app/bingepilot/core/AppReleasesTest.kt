package app.bingepilot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which release an app is offered: everyone the finished ones, and the beta ones only who asked. */
class AppReleasesTest {
    private val apk = Regex("""binge-pilot-.+-(\d+)\.apk""")
    private fun release(tag: String, vararg files: String, draft: Boolean = false) = """{"tag_name":"$tag","draft":$draft,"prerelease":${'-' in tag},"assets":[""" +
        files.joinToString(",") { """{"name":"$it","size":7,"digest":"sha256:ab","browser_download_url":"https://x/$it"}""" } + "]}"
    private fun app(v: String, code: Int) = release("v$v", "binge-pilot.apk", "bingepilot-mobile-$v-$code.apk", "binge-pilot-$v-$code.apk")
    private fun offered(current: String, beta: Boolean, vararg releases: String) =
        AppReleases.above(current, if (beta) releases.joinToString(",", "[", "]") else releases.single(), beta, apk).map { it.version }

    @Test fun versionsInOrder() {
        val order = listOf("0.6.0", "0.7.0-test4", "0.7.0-beta.1", "0.7.0-beta.2", "0.7.0-beta.10", "0.7.0", "0.7.1-beta.1", "0.7.1", "0.10.0", "1.0")
        assertEquals(order, order.shuffled().sortedBy { AppReleases.number(it) })
        assertEquals(AppReleases.number("1"), AppReleases.number("1.0.0"))
        for (odd in listOf("", "x", "1.2.3.4", "1.2.3beta", "1234.0.0")) assertEquals(odd, 0, AppReleases.number(odd))
    }

    @Test fun aBetaOnlyForWhoAsked() {
        val beta = app("0.8.0-beta.2", 30); val old = app("0.8.0-beta.1", 20); val done = app("0.7.0", 10)
        assertEquals(listOf("0.8.0-beta.2", "0.8.0-beta.1", "0.7.0"), offered("0.6.0", true, done, old, beta))
        assertEquals(listOf("0.7.0"), offered("0.6.0", false, done))
        assertEquals("even if GitHub called it the latest", emptyList<String>(), offered("0.6.0", false, beta))
        assertTrue(AppReleases.url(false).endsWith("/releases/latest")); assertTrue("latest" !in AppReleases.url(true))
    }

    @Test fun fromABetaToTheFinishedVersion() {
        val beta = app("0.8.0-beta.2", 30); val done = app("0.8.0", 40)
        assertEquals(listOf("0.8.0"), offered("0.8.0-beta.2", true, done, beta))
        assertEquals("the switch off again", listOf("0.8.0"), offered("0.8.0-beta.2", false, done))
        assertEquals("a fix of the version before is not an update to it", emptyList<String>(), offered("0.8.0-beta.2", false, app("0.7.1", 35)))
        assertEquals(emptyList<String>(), offered("0.8.0", true, done, beta))
    }

    @Test fun onlyReleasesOfTheAppWithTheFile() {
        assertEquals(listOf("0.7.0"), offered("0.6.0", true, release("opus-mt-4", "he3-src.vocab"), release("v0.8.0-beta.1"),
            release("v0.9.0", "binge-pilot-0.9.0-50.apk", draft = true), release("v0.7.1", "bingepilot-mobile-0.7.1-9.apk"), app("0.7.0", 10)))
        val a = AppReleases.above("0.6.0", app("0.7.0", 10), false, apk).single()
        assertEquals("10", a.name.groupValues[1]); assertEquals("https://x/binge-pilot-0.7.0-10.apk", a.url); assertEquals(7, a.size); assertEquals("ab", a.sha256)
    }
}
