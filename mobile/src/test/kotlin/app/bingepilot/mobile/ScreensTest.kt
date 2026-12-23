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
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import app.bingepilot.AppContainer
import app.bingepilot.app
import app.bingepilot.data.Connection
import app.bingepilot.data.Connections
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.Nav
import app.bingepilot.ui.Screen
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.request.allowHardware
import coil3.imageDecoderEnabled
import kotlinx.coroutines.Dispatchers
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
    @Test fun settingsLibraries() { open(Screen.Home, Screen.Settings); rule.onAllNodesWithText("ספריות")[0].performClick(); rule.waitForIdle(); shot("21-settings-libraries") }
    @Test fun away() { show { CompositionLocalProvider(LocalNav provides Nav(Screen.Home)) { Problem(IOException(), Modifier.fillMaxSize(), bar = true) {} } }; shot("15-away") }

    /** The longest texts, on a small phone. */
    private fun small(tag: String) {
        app.prefs.language = tag
        val nav = open(Screen.Home); shot("$tag-home")
        fun go(name: String, s: Screen) { rule.runOnIdle { nav.push(s) }; rule.waitForIdle(); shot("$tag-$name") }
        go("show", Screen.Show("caminandes")); go("movie", Screen.Detail("tears-of-steel")); go("settings", Screen.Settings); go("welcome", Screen.Welcome())
    }
    @Test @Config(qualifiers = "de-w360dp-h740dp-port-xhdpi") fun german() = small("de")
    @Test @Config(qualifiers = "ru-w360dp-h740dp-port-xhdpi") fun russian() = small("ru")
    @Test @Config(qualifiers = "ar-ldrtl-w360dp-h740dp-port-xhdpi") fun arabic() = small("ar")
    @Test @Config(qualifiers = "fr-w360dp-h740dp-port-xhdpi") fun away360() { show { CompositionLocalProvider(LocalNav provides Nav(Screen.Home)) { Problem(IOException(), Modifier.fillMaxSize(), bar = true) {} } }; shot("fr-away") }
}
