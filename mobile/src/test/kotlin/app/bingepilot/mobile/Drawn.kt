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
import app.bingepilot.data.MachineTranslator
import app.bingepilot.data.OpusMt
import app.bingepilot.offline.Offline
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

/** A made-up server and sign-in, and pictures of the screen in build/shots. */
abstract class Drawn {
    @get:Rule val rule = createComposeRule()
    protected lateinit var app: AppContainer
    protected lateinit var off: Offline
    protected val server = DemoServer(System.getProperty("bp.art")?.let { File(it) })

    @OptIn(DelicateCoilApi::class)
    @Before fun demo() {
        val ctx = RuntimeEnvironment.getApplication()
        java.security.Security.addProvider(MemoryKeys())
        SingletonImageLoader.setUnsafe(ImageLoader.Builder(ctx).allowHardware(false).interceptorCoroutineContext(Dispatchers.Unconfined)
            .fetcherCoroutineContext(Dispatchers.Unconfined).decoderCoroutineContext(Dispatchers.Unconfined)
            .imageDecoderEnabled(false).build())
        app = ctx.app
        // As a connection does it: the downloads go around the server
        off = Offline.of(ctx)
        AppContainer::class.java.getDeclaredField("server").apply { isAccessible = true }.set(app, app.around(server))
        app.prefs.language = "iw"
        app.prefs.serverId = "demo"; app.prefs.serverName = "Home"; app.prefs.serverUri = "http://192.0.2.1:32400"
        app.prefs.profileName = "סלון"; app.prefs.profileId = "me"
        app.prefs.profileThumb = server.imageUrl("sintel-face", 0, 0)
        app.prefs.autoDownloadSub = true
        app.prefs.setVisibleSections("demo/me", setOf("1", "2", "3"))
        app.tokens.serverToken = "t"
        // The repo's cards, as a device keeps them (none ships inside the app), not read again: the list on GitHub may be another by now
        val opus = java.io.File(ctx.noBackupFilesDir, "opus").also { seedModels(it) }
        AppContainer::class.java.getDeclaredField("translator").apply { isAccessible = true }
            .set(app, MachineTranslator(OpusMt(opus, app.http)))
    }

    /** What is on the screen, sheets included. */
    protected fun shot(name: String) {
        rule.waitForIdle()
        val views = rule.onAllNodes(isRoot()).fetchSemanticsNodes().map { (it.root as ViewRootForTest).view.rootView }.distinct()
        val main = views[0]
        val out = Bitmap.createBitmap(main.width, main.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        views.forEach { v ->
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            var result = -1
            PixelCopy.request(PixelCopy.Request.Builder.ofWindow(v).setSourceRect(Rect(0, 0, v.width, v.height)).setDestinationBitmap(b).build(), { it.run() }) { result = it.status }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(PixelCopy.SUCCESS, result)
            c.drawBitmap(b, 0f, (out.height - b.height).toFloat(), null)
        }
        val f = File(System.getProperty("bp.shots") ?: return, "$name.png").apply { parentFile!!.mkdirs() }
        f.outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    protected fun AppContainer.context(): android.content.Context = RuntimeEnvironment.getApplication()
}
