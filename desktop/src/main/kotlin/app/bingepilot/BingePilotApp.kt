package app.bingepilot

import app.bingepilot.data.Reports
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import app.bingepilot.desktop.Config
import app.bingepilot.desktop.SavedPrefs
import java.io.File

/** The process: its folders, and the TV app's own [AppContainer]. */
class BingePilotApp(val config: Config = Config()) : Context() {
    override val applicationContext get() = this
    override val filesDir: File get() = config.dir
    override val cacheDir = File(config.localDir, "cache").absoluteFile.apply { mkdirs() }
    override val noBackupFilesDir: File get() = config.localDir
    override fun getSharedPreferences(name: String, mode: Int) = SavedPrefs(config)
    override fun startActivity(intent: Intent) = open(intent)

    /** Set by the window: the player opens over the screens. */
    var open: (Intent) -> Unit = {}
    init { Reports.catchCrashes(config.dir) }
    val container = AppContainer(this)
}

@Composable
fun LocalContextApp(): AppContainer = LocalContext.current.app
