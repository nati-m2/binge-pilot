package app.bingepilot.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import app.bingepilot.BuildConfig
import app.bingepilot.core.BugReport
import app.bingepilot.core.Crumbs
import app.bingepilot.core.ReportOutcome
import app.bingepilot.core.ReportQueue
import app.bingepilot.diag.Mem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Diagnostics reports, sent to the developer ([BuildConfig.REPORT_URL]): by hand from Settings › Diagnostics,
 * and by themselves after a crash (Android's ApplicationExitInfo tells the next start why the last one ended).
 */
object Reports {
    val available get() = BuildConfig.REPORT_URL.isNotBlank()
    const val sends = true

    private var crumbsBefore: String? = null

    /** Early in Application.onCreate: keeps Java crashes and what was going on, then reports the last exit if it was a crash. */
    fun start(ctx: Context, prefs: Prefs) {
        crumbsBefore = Crumbs.start(ctx.filesDir)
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { crashFile(ctx).writeText("${java.util.Date()} · ${BuildConfig.VERSION_NAME} · thread ${t.name}\n${e.stackTraceToString()}") }
            before?.uncaughtException(t, e)
        }
        Thread {
            runCatching { checkLastExit(ctx, prefs) }
            if (prefs.crashReports) runCatching { queue(ctx).flush() }
                .onSuccess { n -> android.util.Log.i("BP-Report", "waiting reports sent: $n ${ReportQueue.lastError ?: ""}") }
                .onFailure { android.util.Log.w("BP-Report", "waiting reports", it) }
        }.apply { isDaemon = true; name = "reports" }.start()
    }

    /** "Send a report": what the user wrote, the device, the last crash if any, and the log. */
    suspend fun send(ctx: Context, message: String?): Result<ReportOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val code = BugReport.code()
            val crash = crashFile(ctx).takeIf { it.exists() }?.readText()
            val body = BugReport.build(code, summary(ctx, now = true), message, crash, log())
            val q = queue(ctx)
            q.add(code, body)
            check(q.flush() > 0) { "not sent: ${ReportQueue.lastError}" }
            crashFile(ctx).delete()
            ReportOutcome.Sent(code)
        }.onFailure { android.util.Log.w("BP-Report", "report failed", it) }
            .onSuccess { android.util.Log.i("BP-Report", "report sent: $it") }
    }

    fun show(file: File) {}

    private fun queue(ctx: Context) = ReportQueue(File(ctx.filesDir, "reports"), BuildConfig.REPORT_URL)
    private fun crashFile(ctx: Context) = File(ctx.filesDir, "last-crash.txt")

    /** Exits that are worth a report: the app was in front and it crashed, hung or was killed for memory. */
    private val REASONS = mapOf(
        ApplicationExitInfo.REASON_CRASH to "crash (Java/Kotlin)",
        ApplicationExitInfo.REASON_CRASH_NATIVE to "crash (native: FFmpeg, ONNX Runtime...)",
        ApplicationExitInfo.REASON_ANR to "not responding (ANR)",
        ApplicationExitInfo.REASON_LOW_MEMORY to "killed by the system: low memory",
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE to "killed by the system: excessive resource use",
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE to "initialization failure",
    )

    private fun checkLastExit(ctx: Context, prefs: Prefs) {
        val am = ctx.getSystemService(ActivityManager::class.java)
        val exits = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 5)
        val seen = prefs.lastExitSeen
        exits.maxOfOrNull { it.timestamp }?.let { prefs.lastExitSeen = it }
        // The first start after an install has nothing seen yet: older exits are not news
        if (seen == 0L) return
        val e = exits.filter { it.timestamp > seen && it.reason in REASONS &&
            it.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE }.maxByOrNull { it.timestamp } ?: run {
            // A Java crash Android filed under another reason still left its stack behind
            if (!crashFile(ctx).exists()) return
            null
        }
        if (!prefs.crashReports) return
        val code = BugReport.code()
        val crash = buildString {
            if (e != null) {
                appendLine("Exit: ${REASONS[e.reason]} · ${java.util.Date(e.timestamp)}")
                e.description?.let { appendLine("Description: $it") }
                appendLine("Status: ${e.status} · PSS ${e.pss / 1024} MB · RSS ${e.rss / 1024} MB")
            }
            crashFile(ctx).takeIf { it.exists() }?.let { appendLine(); appendLine(it.readText().trim()) }
            if (e?.reason == ApplicationExitInfo.REASON_ANR) runCatching {
                e.traceInputStream?.bufferedReader()?.use { r -> appendLine(); appendLine(r.readText().take(60_000)) }
            }
        }
        val summary = summary(ctx, now = false) + listOfNotNull(crumbsBefore?.let { "Doing" to it.replace("\n", " | ") })
        queue(ctx).add(code, BugReport.build(code, summary, "(sent automatically after a crash)", crash, log()))
        crashFile(ctx).delete()
    }

    private val PRIVATE = setOf("clientId", "serverId", "serverName", "serverUri", "profileName", "accountToken", "serverToken")

    private fun summary(ctx: Context, now: Boolean): List<Pair<String, String>> {
        val prefs = ctx.getSharedPreferences("bingepilot", 0).all
            .filterKeys { k -> k !in PRIVATE && !k.contains("token", ignoreCase = true) }.toSortedMap()
            .entries.joinToString(", ") { "${it.key}=${it.value}" }
        return listOfNotNull(
            "App" to "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})${if (BuildConfig.DEBUG) " debug" else ""}",
            "Platform" to "Android TV",
            "Device" to "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.SUPPORTED_ABIS.joinToString()}",
            "Memory" to Mem.report(ctx).joinToString(" · "),
            ("Doing" to Crumbs.text().replace("\n", " | ")).takeIf { now && Crumbs.text().isNotBlank() },
            "Time" to java.time.ZonedDateTime.now().toString(),
            "Settings" to prefs,
        )
    }

    /** This app's own lines in the system log (an app reads only its own), including the previous process's if still there. */
    private fun log(): String? = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "4000").redirectErrorStream(true).start()
        p.inputStream.bufferedReader().use { r -> r.lineSequence().filterNot { l -> NOISE.any { it in l } }.joinToString("\n") }
            .also { p.waitFor() }
    }.getOrNull()

    /** System lines that say nothing about the app (the Shield's GPU driver asks for ~90 hidden properties on start). */
    private val NOISE = listOf("Access denied finding property", "Autofill Status")
}
