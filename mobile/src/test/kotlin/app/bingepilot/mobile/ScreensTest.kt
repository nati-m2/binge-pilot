package app.bingepilot.mobile

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.PixelCopy
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import app.bingepilot.AppContainer
import app.bingepilot.R
import app.bingepilot.app
import app.bingepilot.data.Connection
import app.bingepilot.data.Connections
import app.bingepilot.offline.Going
import app.bingepilot.offline.Kept
import app.bingepilot.offline.Saved
import app.bingepilot.offline.Store
import app.bingepilot.ui.Downloads
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.Nav
import app.bingepilot.data.Updater
import app.bingepilot.ui.Screen
import app.bingepilot.ui.Updates
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.request.allowHardware
import coil3.imageDecoderEnabled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** Every page drawn on a phone's screen, over a made-up server; pictures of them in build/shots. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "iw-ldrtl-w412dp-h892dp-port-xhdpi")
class ScreensTest : Drawn() {
    private fun show(content: @Composable () -> Unit) = rule.setContent {
        CompositionLocalProvider(LocalBars provides (40.dp to 24.dp)) { PhoneTheme { Box(Modifier.fillMaxSize().background(P.Bg)) { content() } } }
    }

    private fun open(vararg s: Screen): Nav {
        val nav = Nav(s[0]).apply { s.drop(1).forEach { push(it) } }
        show { PhoneShell(nav) }
        rule.waitForIdle()
        return nav
    }

    @Test fun welcome() { open(Screen.Welcome()); rule.onNodeWithText("Jellyfin").assertIsDisplayed(); shot("01-welcome") }

    @Test fun profiles() {
        fun c(kind: String, id: String, who: String, face: String) = Connection(kind, id, "Home", "http://192.0.2.1", "t", userId = who, userName = who, userThumb = server.imageUrl(face, 0, 0), profileId = who)
        app.prefs.profileId = "me"
        app.tokens.connections = Connections.encode(listOf(app.activeConnection()!!, c("plex", "b", "נועה", "bunny"), c("jellyfin", "c", "ילדים", "cam-030")))
        open(Screen.Home, Screen.Profiles(fromMenu = true)); rule.onNodeWithText("נועה").assertIsDisplayed(); shot("02-profiles")
    }

    @Test fun home() { open(Screen.Home); rule.onNodeWithText("Sintel").assertIsDisplayed(); shot("03-home") }

    @Test fun library() {
        val nav = open(Screen.Home)
        rule.onNodeWithText("ספריות").performClick(); rule.waitForIdle(); rule.mainClock.advanceTimeBy(1000)
        rule.onNodeWithText("Charge").assertIsDisplayed(); shot("04-library")
        rule.onNodeWithText("Charge").performClick(); rule.waitForIdle()
        assertEquals(Screen.Detail("charge"), nav.current)
    }

    @Test fun search() {
        open(Screen.Home, Screen.Search)
        rule.onNode(hasSetTextAction()).performTextInput("el"); rule.mainClock.advanceTimeBy(1500); rule.waitForIdle()
        rule.onNodeWithText("Sintel").assertIsDisplayed(); shot("05-search")
    }

    @Test fun watchlist() { open(Screen.Home, Screen.Watchlist); rule.onNodeWithText("Agent 327").assertIsDisplayed(); shot("16-watchlist") }
    @Test fun movie() { open(Screen.Home, Screen.Detail("tears-of-steel")); rule.onNodeWithText("Tears of Steel").assertIsDisplayed(); shot("06-movie") }
    @Test fun show() { open(Screen.Home, Screen.Show("caminandes")); rule.onNodeWithText("Gran Dillama").assertIsDisplayed(); shot("07-show") }
    @Test fun episode() { open(Screen.Home, Screen.Detail("e2")); shot("17-episode") }
    @Test fun person() { open(Screen.Home, Screen.Person("p1", "Sergio Hasselbaink", "cast2")); shot("18-person") }

    @Test fun menu() {
        open(Screen.Home); rule.onNodeWithText("Tears of Steel").performTouchInput { longClick() }
        rule.waitForIdle(); shot("08-menu")
    }

    @Test fun tracks() {
        open(Screen.Home, Screen.Detail("tears-of-steel")); rule.onNodeWithText("שמע").performClick(); rule.waitForIdle(); shot("19-tracks")
    }

    @Test fun settings() { open(Screen.Home, Screen.Settings); rule.onNodeWithText("אבחון").assertIsDisplayed(); shot("14-settings") }
    @Test fun settingsSubtitles() { open(Screen.Home, Screen.Settings); rule.onNodeWithText("כתוביות").performClick(); rule.waitForIdle(); shot("20-settings-subtitles") }
    /** Beta versions only for who asks for them. */
    @Test fun settingsBeta() {
        open(Screen.Home, Screen.Settings); rule.onNodeWithText("אבחון").performClick(); rule.waitForIdle()
        assertEquals(false, app.prefs.betaUpdates); shot("39-settings-beta")
        rule.onNodeWithText("ערוץ עדכונים").performClick(); rule.waitForIdle(); rule.onNodeWithText("בטא").performClick(); rule.waitForIdle()
        assertEquals(true, app.prefs.betaUpdates); rule.onNodeWithText("בטא").assertIsDisplayed()
    }
    /** A model is not downloaded before its sheet said what it does, and who made it. */
    @Test fun settingsModel() {
        open(Screen.Home, Screen.Settings); rule.onNodeWithText("כתוביות").performClick(); rule.waitForIdle()
        rule.onNodeWithText(say(R.string.mt_models)).performScrollTo().performClick(); rule.waitForIdle(); shot("37-models")
        rule.onAllNodesWithText("Loki", substring = true).onFirst().performClick(); rule.waitForIdle()
        rule.onNodeWithText("OpusSubPilot Gen 7", substring = true).assertIsDisplayed()
        // Once, as the row that opens it; not in the credits' text too
        rule.onNodeWithText(say(R.string.mt_licenses), substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("הורדה").performScrollTo().assertIsDisplayed(); shot("38-model")
        assertEquals(emptyMap<String, Int>(), app.translator.opus.downloading.value)
    }
    @Test fun settingsPlayback() {
        open(Screen.Home, Screen.Settings); rule.onNodeWithText("ניגון").performClick(); rule.waitForIdle()
        rule.onNodeWithText("פתיח וקרדיטים").assertIsDisplayed(); shot("36-settings-playback")
    }
    @Test fun settingsAbout() {
        open(Screen.Home, Screen.Settings); rule.onNodeWithText("אודות").performScrollTo().performClick(); rule.waitForIdle()
        rule.onNodeWithText("Helsinki-NLP", substring = true).performScrollTo().assertIsDisplayed(); shot("35-settings-about")
        rule.onNodeWithText("Loki, Loki Classic © 2026 natilab", substring = true).assertExists() // from the cards
    }
    /** Presses on the version show this phone's code; in the list, the developer tools are a part of the settings. */
    @Test fun settingsDeveloper() {
        val dev = app.devTools
        dev.ask = { false }
        fun press() { repeat(7) { rule.onNode(hasText("גרסה", substring = true) and hasClickAction()).performClick() }; rule.waitForIdle() }
        fun wait(text: String) = rule.waitUntil(5000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
        open(Screen.Home, Screen.Settings); rule.onNodeWithText("אודות").performScrollTo().performClick(); rule.waitForIdle()
        press(); wait("להפעיל כלי דיבאג?"); shot("51-settings-dev-ask")
        rule.onNodeWithText("כן").performClick(); wait("המכשיר עוד לא נוסף"); rule.onNodeWithText(dev.code, substring = true).assertIsDisplayed(); shot("51-settings-dev-no")
        rule.onNodeWithText("סגירה").performClick(); rule.waitForIdle()
        dev.ask = { true }
        press(); rule.onNodeWithText("כן").performClick(); wait("כלי הדיבאג פתוחים")
        rule.onNodeWithText("סגירה").performClick(); rule.waitForIdle()
        rule.onNodeWithContentDescription("חזרה").performClick(); rule.waitForIdle()
        rule.onNodeWithText("כלי דיבאג").performScrollTo().performClick(); rule.waitForIdle()
        rule.onNodeWithText("צביעת השורות", substring = true).performClick(); rule.waitForIdle(); shot("52-settings-dev")
        assertEquals(true, dev.paintTags)
    }

    @Test fun settingsLibraries() { open(Screen.Home, Screen.Settings); rule.onAllNodesWithText("ספריות")[0].performClick(); rule.waitForIdle(); shot("21-settings-libraries") }
    @Test fun away() { show { CompositionLocalProvider(LocalNav provides Nav(Screen.Home)) { Problem(IOException(), Modifier.fillMaxSize(), bar = true) {} } }; shot("15-away") }

    // Downloads

    /** One episode here, one coming, one waiting; a film here and one that failed. [away]: the server can't be reached. */
    private fun fill(away: Boolean = false, rule: Boolean = true) = runBlocking {
        Thread.sleep(150) // the plan of the first connection, with nothing here yet
        if (away) { app.tokens.serverToken = null; off.server.live = null; off.lost() }
        val gb = 1L shl 30
        suspend fun put(id: String, size: Long, done: Boolean, byHand: Boolean = false, error: String? = null) {
            val m = server.item(id)!!
            val v = m.versions[0].copy(id = "v$id", sizeBytes = size)
            off.store.put(Saved("demo/me", m.copy(versions = listOf(v)), byHand, 0, "$id.mkv", size, done, error))
            for ((ref, _) in Store.picturesOf(m)) server.imageUrl(ref, 0, 0)?.let { off.store.savePicture(ref, off.bytes(it)) }
        }
        put("e2", gb * 6 / 10, true); put("e3", gb * 7 / 10, false); put("tears-of-steel", gb * 7 / 10, false, true)
        put("sintel", gb * 21 / 10, true, true); put("hero", gb, false, true, "404")
        if (rule) off.store.put(Kept("demo/me", server.show, server.children("caminandes"), server.eps, 3))
        if (!away) off.going.value = Going("e3", gb * 3 / 10, gb * 7 / 10)
    }

    @Test fun downloads() { fill(); open(Screen.Home, Downloads); rule.onNodeWithText("Gran Dillama").assertIsDisplayed(); shot("22-downloads") }
    @Test fun downloadsAway() {
        fill(away = true); val nav = open(Screen.Home, Downloads); shot("23-downloads-away")
        rule.onNodeWithText("Caminandes").performClick(); rule.waitForIdle(); assertEquals(Screen.Show("caminandes"), nav.current)
        rule.onNodeWithText("Gran Dillama").assertIsDisplayed(); rule.onNodeWithText("Llamigos").assertDoesNotExist(); shot("24-show-away")
    }
    @Test fun downloadsNone() { open(Screen.Home, Downloads); shot("25-downloads-none") }
    @Test fun keepSome() {
        open(Screen.Home, Screen.Show("caminandes")); showSheet(); shot("26-show-downloads")
        rule.onNodeWithText("מצב אופליין").performClick(); rule.waitUntil(5_000) { off.show("caminandes")?.keep == Kept.BY_SETTING }
        rule.waitForIdle(); shot("26-show-offline-mode")
        repeat(2) { rule.onNodeWithContentDescription("פחות").performClick() }
        rule.onNodeWithText("3").assertIsDisplayed(); assertEquals(Kept.BY_SETTING, off.show("caminandes")?.keep) // not yet
        rule.mainClock.advanceTimeBy(1500); rule.waitUntil(5_000) { off.show("caminandes")?.keep == 3 }
        rule.onNodeWithText("רק לסדרה הזאת").assertIsDisplayed(); shot("26-show-number")
        rule.onAllNodesWithText("עונה 2").onLast().performClick(); rule.waitUntil(5_000) { off.show("caminandes")?.season == "s2" }
        repeat(2) { rule.onNodeWithContentDescription("יותר פרקים").performClick() }
        rule.mainClock.advanceTimeBy(1500); rule.waitUntil(5_000) { off.show("caminandes")?.run { keep == Kept.BY_SETTING && season == "s2" } == true }
    }
    /** From the options menu of a show's page: the whole show, one season, and off. */
    @Test fun offlineMenu() {
        off.paused = true
        open(Screen.Home, Screen.Show("caminandes")); rule.onAllNodesWithContentDescription(say(R.string.m_more)).onLast().performClick(); rule.waitForIdle(); shot("36-show-menu")
        fun toggle(name: String) { rule.onNode(hasClickAction() and hasContentDescription(name)).performClick() }
        toggle("מצב אופליין לכל הסדרה"); rule.waitUntil(5_000) { off.show("caminandes")?.run { on && season == null } == true }
        rule.waitForIdle(); shot("36-show-menu-on")
        toggle("מצב אופליין לעונה 1"); rule.waitUntil(5_000) { off.show("caminandes")?.season == "s1" }
        rule.waitForIdle(); toggle("מצב אופליין לעונה 1"); rule.waitUntil(5_000) { off.show("caminandes")?.on != true }
    }
    @Test fun wholeShow() {
        off.paused = true
        open(Screen.Home, Screen.Show("caminandes")); showSheet()
        rule.onNodeWithText("הורדת כל הסדרה").performClick(); rule.waitUntil(5_000) { off.store.saved.value.count { it.byHand } == server.eps.size }
    }
    @Test fun oneSeason() {
        off.paused = true
        server.eps += (1..2).map { server.eps[it].copy(id = "f$it", title = "Episode $it", parentId = "s2", parentIndex = 2, index = it, resumeMs = null) }
        open(Screen.Home, Screen.Show("caminandes")); showSheet(); shot("26-show-seasons")
        rule.onNodeWithText("הורדת עונה 1").performClick(); rule.waitUntil(5_000) { off.store.saved.value.map { it.id } == listOf("e1", "e2", "e3") }
        rule.onNodeWithText("עונה 2").performTouchInput { longClick() }; rule.waitForIdle()
        rule.onNodeWithText("הורדת עונה 2").performClick(); rule.waitUntil(5_000) { off.store.saved.value.size == 5 }
    }
    @Test fun oneEpisode() {
        off.paused = true
        open(Screen.Home, Screen.Show("caminandes")); rule.onAllNodes(hasClickAction() and hasContentDescription(say(R.string.m_dl_get)))[0].performClick()
        rule.waitUntil(5_000) { off.saved("e1")?.byHand == true }
        rule.waitForIdle(); assertEquals(1, off.store.saved.value.size)
    }
    private fun say(id: Int) = app.context().createConfigurationContext(android.content.res.Configuration().apply { setLocale(java.util.Locale(app.prefs.language)) }).getString(id)
    /** The download button of a show's page, under its episodes' own. */
    private fun showSheet() { rule.onAllNodes(hasClickAction() and hasContentDescription(say(R.string.m_dl_get))).onLast().performClick(); rule.waitForIdle() }
    @Test fun titleHere() {
        fill(); open(Screen.Home, Screen.Detail("e3")); rule.onNodeWithText("42%").assertExists(); shot("27-title-coming")
        rule.onNodeWithText("42%").performScrollTo().performClick(); rule.waitForIdle(); shot("28-here")
    }
    @Test fun showHere() { fill(); open(Screen.Home, Screen.Show("caminandes")); shot("29-show-here") }
    /** An update is the browser's to download and the user's to open. */
    @Test fun updateInTheBrowser() {
        val url = "https://github.com/nati-m2/binge-pilot/releases/download/v9.0.0/bingepilot-mobile-9.0.0-90000000.apk"
        open(Screen.Home)
        Updates.offer = Updater.Release("9.0.0", 90_000_000, url, 5); rule.waitForIdle(); shot("50-update")
        rule.onNodeWithText(say(R.string.update_now)).performClick(); rule.waitForIdle()
        val i = org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication()).nextStartedActivity
        assertEquals(android.content.Intent.ACTION_VIEW, i.action); assertEquals(url, i.dataString)
        assertEquals(null, Updates.offer)
    }

    @Test fun awayWithDownloads() { fill(away = true); val nav = open(Screen.Home); shot("30-away-downloads"); rule.onNodeWithText("להורדות").performClick(); rule.waitForIdle(); assertEquals(Downloads, nav.current) }
    @Test fun settingsDownloads() { fill(); open(Screen.Home, Screen.Settings); rule.onAllNodesWithText("הורדות")[0].performClick(); rule.waitForIdle(); shot("31-settings-downloads") }
    @Test fun settingsNumber() {
        open(Screen.Home, Screen.Settings); rule.onAllNodesWithText("הורדות")[0].performClick(); rule.waitForIdle()
        repeat(3) { rule.onNodeWithContentDescription("יותר פרקים").performClick() }
        rule.onNodeWithText("8").assertIsDisplayed(); assertEquals(5, off.keepCount)
        rule.mainClock.advanceTimeBy(1500); rule.waitForIdle(); assertEquals(8, off.keepCount)
        // Left at once: it counts too
        rule.onNodeWithContentDescription("פחות").performClick(); rule.onNodeWithContentDescription(say(R.string.back)).performClick(); rule.waitForIdle()
        assertEquals(7, off.keepCount)
    }
    @Test fun settingsAddress() {
        open(Screen.Home, Screen.Settings); rule.onNodeWithText("כתובת השרת").performScrollTo().performClick(); rule.waitForIdle(); shot("33-settings-address")
    }
    @Test fun settingsConnections() { open(Screen.Home, Screen.Settings); rule.onNodeWithText("חיבורים").performScrollTo().performClick(); rule.waitForIdle(); shot("34-settings-connections"); rule.onNodeWithText("כתובת השרת").assertExists() }
    @Test fun address() {
        app.tokens.serverToken = null; app.prefs.serverId = "demo"
        val c = Connection("plex", "demo", "Home", "http://192.0.2.1:32400", "t", address = "http://100.64.0.7:32400")
        show { androidx.compose.runtime.CompositionLocalProvider(LocalContextScope provides androidx.compose.runtime.rememberCoroutineScope()) { AddressSheet(c, {}) {} } }
        rule.waitForIdle(); shot("32-address")
    }

    /** The longest texts, on a small phone. */
    private fun small(tag: String) {
        app.prefs.language = tag
        val nav = open(Screen.Home); shot("$tag-home")
        fun go(name: String, s: Screen) { rule.runOnIdle { nav.push(s) }; rule.waitForIdle(); shot("$tag-$name") }
        go("show", Screen.Show("caminandes")); go("movie", Screen.Detail("tears-of-steel")); go("settings", Screen.Settings); go("welcome", Screen.Welcome())
    }
    private fun smallDownloads(tag: String) {
        app.prefs.language = tag; fill()
        val nav = open(Screen.Home, Downloads); shot("$tag-downloads")
        rule.runOnIdle { nav.push(Screen.Detail("e3")) }; rule.waitForIdle(); shot("$tag-title-coming")
        rule.runOnIdle { nav.push(Screen.Show("caminandes")) }; rule.waitForIdle()
        shot("$tag-show-here"); showSheet(); shot("$tag-keep")
        rule.runOnIdle { nav.replaceAll(Screen.Home); nav.push(Screen.Show("caminandes")) }; rule.waitForIdle()
        rule.onAllNodesWithContentDescription(say(R.string.m_more)).onLast().performClick(); rule.waitForIdle(); shot("$tag-show-menu")
    }
    @Test @Config(qualifiers = "de-w360dp-h740dp-port-xhdpi") fun germanDownloads() = smallDownloads("de")
    @Test @Config(qualifiers = "fr-w360dp-h740dp-port-xhdpi") fun frenchDownloads() = smallDownloads("fr")
    @Test @Config(qualifiers = "ru-w360dp-h740dp-port-xhdpi") fun russianDownloads() = smallDownloads("ru")
    @Test @Config(qualifiers = "ar-ldrtl-w360dp-h740dp-port-xhdpi") fun arabicDownloads() = smallDownloads("ar")
    @Test @Config(qualifiers = "de-w360dp-h740dp-port-xhdpi") fun german() = small("de")
    @Test @Config(qualifiers = "ru-w360dp-h740dp-port-xhdpi") fun russian() = small("ru")
    @Test @Config(qualifiers = "ar-ldrtl-w360dp-h740dp-port-xhdpi") fun arabic() = small("ar")
    @Test @Config(qualifiers = "fr-w360dp-h740dp-port-xhdpi") fun away360() { show { CompositionLocalProvider(LocalNav provides Nav(Screen.Home)) { Problem(IOException(), Modifier.fillMaxSize(), bar = true) {} } }; shot("fr-away") }
}
