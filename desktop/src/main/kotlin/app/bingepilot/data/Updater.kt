package app.bingepilot.data

import android.content.Context
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Updates from the same GitHub releases as the TV app, behind the same dialog. The setup wizard joins a release a few
 * minutes after the APK (windows.yml), so a release without one is not an update yet.
 */
object Updater {
    private const val API = "https://api.github.com/repos/nati-m2/binge-pilot/releases/latest"
    private val SETUP = Regex("""BingePilot-Setup-([\d.]+)\.exe""")

    /** [code]: the version as one number, see [code]. [sha256]: GitHub's own, of the file it got. */
    data class Release(val version: String, val code: Long, val url: String, val size: Long, val sha256: String)

    /** 1.2.3 as 1002003; 0 when it isn't a version. */
    internal fun code(version: String): Long {
        val p = version.split('.').map { it.toLongOrNull() ?: return 0 }
        if (p.size !in 1..3 || p.any { it !in 0..999 }) return 0
        return (p + List(3 - p.size) { 0L }).fold(0L) { a, n -> a * 1000 + n }
    }

    /** The program, when the wizard installed it: not a run from the code, nor a folder that was only copied. */
    private fun installed(): File? = System.getProperty("jpackage.app-path")?.let(::File)?.takeIf { File(it.parentFile, "unins000.exe").isFile }

    /** The latest release if it is newer than this one; null when up to date. */
    suspend fun check(http: OkHttpClient): Result<Release?> =
        if (installed() == null) Result.success(null) else check(http, API, app.bingepilot.BuildConfig.VERSION_NAME)

    internal suspend fun check(http: OkHttpClient, api: String, current: String): Result<Release?> = withContext(Dispatchers.IO) {
        runCatching {
            val body = http.newCall(Request.Builder().url(api).header("Accept", "application/vnd.github+json").build()).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                r.body!!.string()
            }
            Json.parseToJsonElement(body).jsonObject["assets"]!!.jsonArray.firstNotNullOfOrNull { e ->
                val a = e.jsonObject
                fun text(key: String) = a[key]?.jsonPrimitive?.content.orEmpty()
                val version = SETUP.matchEntire(text("name"))?.groupValues?.get(1) ?: return@firstNotNullOfOrNull null
                val sha = text("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:") ?: return@firstNotNullOfOrNull null
                Release(version, code(version), text("browser_download_url"), a["size"]?.jsonPrimitive?.longOrNull ?: 0, sha)
            }?.takeIf { it.code > code(current) }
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
