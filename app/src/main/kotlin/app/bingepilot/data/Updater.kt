package app.bingepilot.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import app.bingepilot.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/**
 * Updates from the GitHub releases of the public repo (no token).
 * A release carries one APK named binge-pilot-<version>-<versionCode>.apk; the code decides "newer".
 */
object Updater {
    private const val API = "https://api.github.com/repos/nati-m2/binge-pilot/releases/latest"
    private val APK = Regex("""binge-pilot-.+-(\d+)\.apk""")

    data class Release(val version: String, val code: Long, val url: String, val size: Long)

    /** The latest release if it is newer than this build; null when up to date or unreachable. */
    suspend fun check(http: OkHttpClient): Result<Release?> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(API).header("Accept", "application/vnd.github+json").build()
            val body = http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                r.body!!.string()
            }
            val o = JSONObject(body)
            val assets = o.getJSONArray("assets")
            val rel = (0 until assets.length()).map { assets.getJSONObject(it) }.firstNotNullOfOrNull { a ->
                val code = APK.matchEntire(a.getString("name"))?.groupValues?.get(1)?.toLongOrNull() ?: return@firstNotNullOfOrNull null
                Release(o.getString("tag_name").removePrefix("v"), code, a.getString("browser_download_url"), a.optLong("size"))
            }
            rel?.takeIf { it.code > BuildConfig.VERSION_CODE }
        }
    }

    /** Downloads the APK into the cache, reporting 0..1. */
    suspend fun download(http: OkHttpClient, ctx: Context, rel: Release, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, "update.apk")
        http.newCall(Request.Builder().url(rel.url).build()).execute().use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code}")
            val total = r.body!!.contentLength().takeIf { it > 0 } ?: rel.size
            r.body!!.byteStream().use { inp ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        o.write(buf, 0, n); done += n
                        if (total > 0) progress(done.toFloat() / total)
                    }
                }
            }
        }
        out
    }

    /** Hands the APK to the system installer; Android 12+ installs our own update without asking. */
    fun install(ctx: Context, apk: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("base.apk", 0, apk.length()).use { o -> apk.inputStream().use { it.copyTo(o) }; s.fsync(o) }
            val intent = Intent(ctx, UpdateReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            s.commit(PendingIntent.getBroadcast(ctx, id, intent, flags).intentSender)
        }
    }
}

/** Installer status: shows the system's confirmation when it needs one (Android 11). */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            Log.w("Updater", "install failed: $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
    }
}
