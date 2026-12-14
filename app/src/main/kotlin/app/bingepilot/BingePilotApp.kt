package app.bingepilot

import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import app.bingepilot.data.Reports
import app.bingepilot.ui.Accents
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.allowHardware
import coil3.request.bitmapConfig
import coil3.request.crossfade

class BingePilotApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // First: what the last run was doing; a crash's stack (also one while starting) is kept for the next report
        Reports.start(this)
        container = AppContainer(this)
        Accents.current = Accents.byId(container.prefs.accent)
        // ML Kit's models (~40 MB a language) from before 0.3.0, when opus-mt replaced it
        noBackupFilesDir.listFiles { f -> f.name.startsWith("com.google.mlkit") }?.takeIf { it.isNotEmpty() }?.let { old ->
            Thread { old.forEach { it.deleteRecursively() } }.start()
        }
    }

    // Fixed, small image cache: the whole point of the app is low memory
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .memoryCache { MemoryCache.Builder().maxSizeBytes(24L * 1024 * 1024).build() }
            .diskCache {
                DiskCache.Builder().directory(cacheDir.resolve("img")).maxSizeBytes(96L * 1024 * 1024).build()
            }
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { container.http })) }
            // Hardware bitmaps live only in GPU memory. Software RGB_565 ones were kept twice:
            // the bitmap in the native heap plus the texture HWUI uploaded (scroll test: 70MB GPU).
            .bitmapConfig(Bitmap.Config.HARDWARE)
            .allowHardware(true)
            .crossfade(false)
            .build()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            SingletonImageLoader.get(this).memoryCache?.clear()
        }
    }
}
