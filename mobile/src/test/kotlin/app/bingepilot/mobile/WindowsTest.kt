package app.bingepilot.mobile

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Looper
import androidx.media3.common.Player
import app.bingepilot.MainActivity
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.offline.DownloadService
import app.bingepilot.offline.Going
import app.bingepilot.offline.Saved
import app.bingepilot.player.Media3Engine
import app.bingepilot.player.PlayerActivity
import app.bingepilot.player.PlayerController
import app.bingepilot.player.PlayerSession
import app.bingepilot.ui.Downloads
import app.bingepilot.ui.Screen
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
        a.get().finish(); a.pause().stop().destroy()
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

    private fun plays(w: PlayerActivity): Boolean {
        val s = PlayerController::class.java.getDeclaredField("session").apply { isAccessible = true }.get(w.player) as PlayerSession
        val p = Media3Engine::class.java.getDeclaredField("player").apply { isAccessible = true }.get(s.engine!!) as Player
        return p.playWhenReady
    }

    /** Left while it still opens: it waits, paused. Another try after a failure is of what failed, not of the one before it. */
    @Test @Config(sdk = [35]) fun leftWhileOpening() {
        fun ask(id: String) = Robolectric.buildActivity(PlayerActivity::class.java, Intent(RuntimeEnvironment.getApplication(), PlayerActivity::class.java).putExtra("key", id))
        val a = ask("e2").setup(); idle(); assertTrue(plays(a.get())); a.pause().stop(); assertFalse(plays(a.get()))
        a.get().player.switchTo(Item("e3", ItemType.Episode, "")); idle()
        assertEquals("e3", a.get().ui.currentKey.value); assertFalse(plays(a.get()))
        a.start().resume(); idle(); a.get().player.togglePause(); idle(); assertTrue(plays(a.get()))
        a.get().player.switchTo(Item("nowhere", ItemType.Episode, ""), 5_000); idle()
        assertTrue(a.get().ui.error.value); assertEquals("e3", a.get().ui.currentKey.value)
        a.get().retry(); idle(); assertEquals("nowhere" to 5_000L, a.get().player.wanted)
        a.pause().stop().destroy(); idle()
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

    /** No network at all: with something on the phone it opens there, at once; with nothing it says so. */
    @Test fun opensWithNoServer() {
        shadowOf(app.context().getSystemService(android.net.ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        off.server.live = null; off.lost(); assertFalse(off.hasNetwork())
        val none = Robolectric.buildActivity(MainActivity::class.java).setup(); idle()
        assertNull(MainActivity.openPages()); none.get().finish(); none.pause().stop().destroy()

        off.store.put(Saved("demo/me", server.films[0], true, 0, "a.mkv", 5, done = true))
        val a = Robolectric.buildActivity(MainActivity::class.java).setup(); idle()
        assertEquals(listOf(Screen.Home, Downloads), MainActivity.openPages()!!.stack.toList()); assertTrue(off.visible)
        // From the notification, wherever the app was
        MainActivity.openPages()!!.replaceAll(Screen.Settings)
        a.newIntent(Intent().putExtra(DownloadService.OPEN, true)); idle(); assertEquals(Downloads, MainActivity.openPages()!!.current)
        a.get().finish(); a.pause().stop().destroy(); assertFalse(off.visible)
    }

    @Test fun downloadsNotification() {
        off.store.put(Saved("demo/me", server.films[0], true, 0, "a.mkv", 5_000)); off.going.value = Going(server.films[0].id, 2_000, 5_000); off.busy.value = true
        val c = Robolectric.buildService(DownloadService::class.java).create().startCommand(0, 1); idle()
        val n = shadowOf(c.get()).lastForegroundNotification
        assertEquals("Charge", n.extras.getString(android.app.Notification.EXTRA_TITLE)); assertEquals(400, n.extras.getInt(android.app.Notification.EXTRA_PROGRESS))
        off.busy.value = false; repeat(8) { idle() }
        assertTrue(shadowOf(c.get()).isStoppedBySelf); c.destroy()
    }

    @Test fun nothingToPlay() {
        val c = Robolectric.buildActivity(PlayerActivity::class.java, Intent()).create()
        assertTrue(c.get().isFinishing); c.destroy()
    }
}
