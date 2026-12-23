package app.bingepilot.mobile

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Looper
import app.bingepilot.MainActivity
import app.bingepilot.player.PlayerActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The app's two windows, opened, turned, shrunk and closed as the system does it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 35], qualifiers = "iw-ldrtl-w412dp-h892dp-port-xhdpi")
class WindowsTest : Drawn() {
    private fun idle() = repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200)); Thread.sleep(20) }

    @Test fun firstRun() {
        app.tokens.clear(); app.prefs.serverId = ""
        val a = Robolectric.buildActivity(MainActivity::class.java).setup(); idle()
        assertEquals(2, app.prefs.speakers); assertEquals("pcm", app.prefs.audioMode); assertFalse(app.prefs.themeMusic)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, a.get().requestedOrientation)
        a.pause().stop().destroy()
    }

    @Test fun player() {
        val ctx = RuntimeEnvironment.getApplication()
        shadowOf(ctx.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
        val asked = Intent(ctx, PlayerActivity::class.java).putExtra("key", "e2").putExtra("offset", 30_000L)
        val c = Robolectric.buildActivity(PlayerActivity::class.java, asked).setup(); idle()
        val w = c.get()
        assertTrue(w.canShrink); assertEquals("e2", w.ui.currentKey.value)
        w.turn(true); idle(); assertTrue(w.full)
        RuntimeEnvironment.setQualifiers("+land"); c.configurationChange(); idle()
        w.fill = true; w.locked = true; idle(); assertEquals(ActivityInfo.SCREEN_ORIENTATION_LOCKED, w.requestedOrientation)
        rule.waitForIdle(); w.locked = false; w.turn(false); RuntimeEnvironment.setQualifiers("+port"); c.configurationChange(); idle()
        assertFalse(w.full); assertFalse(w.fill)
        w.brightness = 0.7f; assertEquals(0.7f, w.brightness, 0.01f); w.volume = 1f; assertEquals(1f, w.volume, 0.01f)
        w.shrink(); idle(); assertTrue(w.isInPictureInPictureMode)
        c.newIntent(Intent(asked).putExtra("key", "e3")); idle(); assertEquals("e3", w.ui.currentKey.value)
        c.pause().stop().start().resume(); idle()
        w.onBackPressedDispatcher.onBackPressed(); idle(); assertTrue(w.isFinishing)
        c.pause().stop().destroy(); idle()
    }

    /** A film wider than the screen fills it at first; a choice by hand is kept, for films of that shape. */
    @Test @Config(sdk = [35], qualifiers = "iw-ldrtl-w832dp-h384dp-land-xhdpi") fun filling() {
        assertTrue(fills(2.4f, 2.17f)); assertFalse(fills(16f / 9, 2.17f)); assertFalse(fills(2.4f, 1.6f))
        fun open(id: String) = Robolectric.buildActivity(PlayerActivity::class.java, Intent(app.context(), PlayerActivity::class.java).putExtra("key", id)).setup().also { idle() }
        val a = open("sintel"); assertTrue(a.get().fill)
        a.get().fill = false; assertFalse(a.get().fill); a.pause().stop().destroy()
        val b = open("sintel"); assertFalse(b.get().fill); b.pause().stop().destroy()
        val c = open("e2"); assertFalse(c.get().fill); c.get().fill = true; assertTrue(c.get().fill); c.pause().stop().destroy()
        assertEquals(false, PhoneMemo(app.context()).fill(true)); assertEquals(true, PhoneMemo(app.context()).fill(false))
    }

    @Test fun nothingToPlay() {
        val c = Robolectric.buildActivity(PlayerActivity::class.java, Intent()).create()
        assertTrue(c.get().isFinishing); c.destroy()
    }
}
