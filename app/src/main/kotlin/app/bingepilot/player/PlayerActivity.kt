package app.bingepilot.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import app.bingepilot.BuildConfig
import app.bingepilot.app
import app.bingepilot.data.Locales
import app.bingepilot.ui.LocalServer
import app.bingepilot.ui.muteUiSounds

/** The TV's player window: [PlayerController] plays, [PlayerScreen] draws and [RemoteKeys] has the remote. */
class PlayerActivity : ComponentActivity() {
    val player = PlayerController(this, OSD_SUB_LIFT)
    val ui get() = player.ui
    private val keys = RemoteKeys(player)

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Locales.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.DEBUG) { player.failOnce = testFail; testFail = false }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val s = app.server
        if (s == null) { finish(); return }
        val videoHost = FrameLayout(this)
        player.attach(s, videoHost)
        setContent {
            androidx.compose.runtime.CompositionLocalProvider(LocalServer provides s) { PlayerScreen(videoHost, ui) }
        }
        muteUiSounds() // no clicks over a movie
        val key = intent.getStringExtra(EXTRA_KEY) ?: return finish()
        player.open(key, intent.getLongExtra(EXTRA_OFFSET, 0))
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = keys.dispatch(event) || super.dispatchKeyEvent(event)

    // Home button ends playback (keeps memory low). Not onStop: an HDMI mode switch also stops us.
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        player.leave()
    }

    override fun onDestroy() {
        player.destroy()
        super.onDestroy()
    }

    companion object {
        /** Debug: the next player fails once after it starts (MainActivity's --ez test_fail true). */
        var testFail = false
        /** Bottom OSD (gradient ~170dp of 540dp) as a fraction of the height. */
        private const val OSD_SUB_LIFT = 0.24f
        private const val EXTRA_KEY = "key"
        private const val EXTRA_OFFSET = "offset"

        fun start(ctx: Context, itemId: String, offsetMs: Long) =
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java)
                .putExtra(EXTRA_KEY, itemId).putExtra(EXTRA_OFFSET, offsetMs))
    }
}
