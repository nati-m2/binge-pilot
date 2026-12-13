package app.bingepilot.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Surface
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.nio.file.Files

class SmallTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aSlowClickIsAClick() {
        var clicks = 0; var longs = 0
        compose.setContent {
            androidx.compose.foundation.layout.Column {
                Surface({ clicks++ }, Modifier.size(50.dp).testTag("plain")) {}
                Surface({ clicks += 10 }, Modifier.size(50.dp).testTag("menu"), onLongClick = { longs++ }) {}
            }
        }
        compose.onNodeWithTag("plain").performTouchInput { longClick(durationMillis = 900) }
        compose.onNodeWithTag("menu").performTouchInput { longClick(durationMillis = 900) }
        compose.runOnIdle { assertEquals(1 to 1, clicks to longs) }
    }

    @Test fun statisticsAreATable() {
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl,
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1.5f)) {
                androidx.compose.foundation.layout.Box(Modifier.testTag("stats").background(androidx.compose.ui.graphics.Color.Black).padding(16.dp)) {
                    app.bingepilot.player.StatsLines(listOf("File: some.show.s01e04.1080p.web.h264-a-very-long-release-group-name[site.example].mkv \u00b7 MKV \u00b7 1.30 GB",
                        "Video track: H264 \u00b7 high \u00b7 1920x1080 \u00b7 8-bit \u00b7 23.976 fps \u00b7 bt709", "Audio track: English \u00b7 EAC3 \u00b7 6ch",
                        "Playback: direct play \u00b7 PCM (decoded)", "Video decoder: graphics card (d3d11va)", "Audio decoder: eac3 \u00b7 5.1", "Bitrate: 10.2 Mb/s",
                        "Frames: dropped 0 \u00b7 buffered 132.0 s", "Subtitle: \u05e2\u05d1\u05e8\u05d9\u05ea (\u05ea\u05e8\u05d2\u05d5\u05dd AI) \u00b7 delay +0.500s",
                        "Display: 3440x1440 @ 100.000 Hz \u00b7 SDR only", "CPU: 1% of 16 cores (this app)", "Memory: Java heap 40 MB of 512 MB"))
                }
            }
        }
        val img = compose.onNodeWithTag("stats").captureToImage()
        java.io.File("build/shots").mkdirs()
        javax.imageio.ImageIO.write(img.toAwtImage(), "png", java.io.File("build/shots/stats.png"))
    }

    @Test fun computerNameFitsAHeader() {
        assertEquals("PC", android.os.Build.header("\u05de\u05d7\u05e9\u05d1-\u05e0\u05ea\u05d9"))
        assertEquals("DESKTOP-1", android.os.Build.header("DESKTOP-1"))
        assertEquals("PC", android.os.Build.header(null))
    }

    @Test fun theVolumeIsKept() {
        val dir = Files.createTempDirectory("bp-volume").toFile()
        try {
            /** Opens the player's surface, turns the wheel and closes it: the volume it opened with, and after. */
            fun turn(d: Int) = app.bingepilot.desktop.player.VideoSurface(SavedPrefs(Config(dir))).run {
                val was = volume
                if (d != 0) changeVolume(d)
                close(); was to volume
            }
            assertEquals(listOf(70 to 55, 55 to 0, 0 to 100, 100 to 100), listOf(-15, -80, 130, 0).map(::turn))
        } finally { dir.deleteRecursively() }
    }

    @Test fun settingsAreSwappedIn() {
        val dir = Files.createTempDirectory("bp-config").toFile()
        try {
            val c = Config(dir)
            c["a"] = "1"; c["b"] = "2"; c["a"] = null
            assertEquals(mapOf("b" to "2"), Config(dir).all())
            assertEquals(listOf("settings.properties"), dir.list()!!.toList())
        } finally { dir.deleteRecursively() }
    }
}
