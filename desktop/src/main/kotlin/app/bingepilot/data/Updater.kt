package app.bingepilot.data

import android.content.Context
import app.bingepilot.core.AppReleases
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Updates from the same GitHub releases as the TV app, behind the same dialog. The setup wizard joins a release a few
 * minutes after the APK (windows.yml), so a release without one is not an update yet.
 */
object Updater {
    private val SETUP = Regex("""BingePilot-Setup-.+\.exe""")

    /** [code]: the version as one number ([AppReleases.number]). [sha256]: GitHub's own, of the file it got. */
    data class Release(val version: String, val code: Long, val url: String, val size: Long, val sha256: String)

    /** The program, when the wizard installed it: not a run from the code, nor a folder that was only copied. */
    private fun installed(): File? = System.getProperty("jpackage.app-path")?.let(::File)?.takeIf { File(it.parentFile, "unins000.exe").isFile }

    /** The newest release if it is newer than this one, a [beta] one too when asked; null when up to date. */
    suspend fun check(http: OkHttpClient, beta: Boolean): Result<Release?> =
        if (installed() == null) Result.success(null) else check(http, AppReleases.url(beta), app.bingepilot.BuildConfig.VERSION_NAME, beta)

    internal suspend fun check(http: OkHttpClient, api: String, current: String, beta: Boolean): Result<Release?> = withContext(Dispatchers.IO) {
        runCatching {
            val body = http.newCall(Request.Builder().url(api).header("Accept", "application/vnd.github+json").build()).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                r.body!!.string()
            }
            AppReleases.above(current, body, beta, SETUP).firstNotNullOfOrNull { a -> a.sha256?.let { Release(a.version, AppReleases.number(a.version), a.url, a.size, it) } }
        }
    }

    /** Downloads the wizard into the cache, reporting 0..1, and checks that it arrived whole. */
    suspend fun download(http: OkHttpClient, ctx: Context, rel: Release, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val out = File(File(ctx.cacheDir, "update").apply { mkdirs() }, "BingePilot-Setup.exe") // over the one before
        val sha = MessageDigest.getInstance("SHA-256")
        http.newCall(Request.Builder().url(rel.url).build()).execute().use { r ->
            if (!r.isSuccessful) error("HTTP ${r.code}")
            val total = r.body!!.contentLength().takeIf { it > 0 } ?: rel.size
            r.body!!.byteStream().use { inp ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        o.write(buf, 0, n); sha.update(buf, 0, n); done += n
                        if (total > 0) progress(done.toFloat() / total)
                    }
                }
            }
        }
        if (sha.digest().joinToString("") { "%02x".format(it) } != rel.sha256.lowercase()) error("The update did not arrive whole")
        out
    }

    /** The wizard shows only its progress, replaces the app and opens it again (binge-pilot.iss); this one makes room. */
    fun install(@Suppress("UNUSED_PARAMETER") ctx: Context, setup: File) {
        ProcessBuilder(setup.path, "/SILENT", "/SUPPRESSMSGBOXES", "/NORESTART", "/RELAUNCH=1").directory(setup.parentFile).start()
        kotlin.system.exitProcess(0)
    }
}
