package app.bingepilot.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import app.bingepilot.BuildConfig
import app.bingepilot.core.BugReport
import app.bingepilot.core.Crumbs
import app.bingepilot.core.PlaybackIssues
import app.bingepilot.core.ReportPost
import app.bingepilot.core.ReportPrivacy
import app.bingepilot.core.SubTries
import app.bingepilot.core.Testers
import app.bingepilot.diag.Mem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Diagnostics reports, sent to the developer ([BuildConfig.REPORT_URL]) only when the user presses "Send a report"
 * (Settings › Diagnostics). Nothing goes out by itself: the app only keeps, on the device, what the report needs
 * (the last crash's stack, what it was doing, files that failed to play, the last subtitle searches); Android keeps why the app last ended.
 */
object Reports {
    val available get() = BuildConfig.REPORT_URL.isNotBlank()

    private var crumbsBefore: String? = null

    /** Early in Application.onCreate: what the last run was doing, and a Java crash's stack from now on. */
    fun start(ctx: Context) {
        crumbsBefore = Crumbs.start(ctx.filesDir)
        PlaybackIssues.start(ctx.filesDir)
        SubTries.start(ctx.filesDir)
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { crashFile(ctx).writeText("${BugReport.time()} · ${BuildConfig.VERSION_NAME} · thread ${t.name}\n${e.stackTraceToString()}") }
            before?.uncaughtException(t, e)
        }
    }

    /** "Send a report": what the user wrote, the device, crashes and playback problems since the last report, and the log. */
    /** Returns the report's code once the developer's script took it. */
    suspend fun send(ctx: Context, message: String?): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val prefs = Prefs(ctx)
            val code = BugReport.code()
            val crash = crashFile(ctx).takeIf { it.exists() }?.readText()
            val body = BugReport.build(code, summary(ctx), message, crash, log(), listOf(
                "Crashes since the last report" to exits(ctx, prefs.lastExitSeen),
                "Playback problems" to PlaybackIssues.text(),
                "Last subtitle searches" to SubTries.text(),
                "Before the last start, the app was" to crumbsBefore,
            ), Connections.privateValues(prefs, TokenStore(ctx)))
            check(ReportPost.send(BuildConfig.REPORT_URL, body)) { "not sent: ${ReportPost.lastError}" }
            // Sent: the next report starts from here
            prefs.lastExitSeen = System.currentTimeMillis()
            crashFile(ctx).delete()
            PlaybackIssues.clear()
            SubTries.clear()
            crumbsBefore = null
            code
        }.onFailure { android.util.Log.w("BP-Report", "report failed", it) }
            .onSuccess { android.util.Log.i("BP-Report", "report sent: $it") }
    }

    private fun crashFile(ctx: Context) = File(ctx.filesDir, "last-crash.txt")

    /** Exits worth reporting: the app was in front and it crashed, hung or was killed for memory. */
    private val REASONS = mapOf(
        ApplicationExitInfo.REASON_CRASH to "crash (Java/Kotlin)",
        ApplicationExitInfo.REASON_CRASH_NATIVE to "crash (native: FFmpeg, ONNX Runtime...)",
        ApplicationExitInfo.REASON_ANR to "not responding (ANR)",
        ApplicationExitInfo.REASON_LOW_MEMORY to "killed by the system: low memory",
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE to "killed by the system: excessive resource use",
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE to "initialization failure",
    )

    /** Android's record of how the app ended, newest first, after [since]; null when nothing went wrong. */
    private fun exits(ctx: Context, since: Long): String? {
        val am = ctx.getSystemService(ActivityManager::class.java)
        val bad = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 16).filter {
            it.timestamp > since && it.reason in REASONS && it.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
        }
        if (bad.isEmpty()) return null
        return buildString {
            bad.forEach { e ->
                // Memory is 0 when Android did not measure it (a shell-made crash); "crash" says nothing more
                appendLine(listOfNotNull(BugReport.time(e.timestamp), REASONS[e.reason],
                    e.pss.takeIf { it > 0 }?.let { "PSS ${it / 1024} MB" }, e.rss.takeIf { it > 0 }?.let { "RSS ${it / 1024} MB" },
                    e.description?.takeIf { it.isNotBlank() && it != "crash" }).joinToString(" · "))
            }
            // The newest hang's thread dump says where it was stuck
            bad.firstOrNull { it.reason == ApplicationExitInfo.REASON_ANR }?.let { e ->
                runCatching { e.traceInputStream?.bufferedReader()?.use { r -> appendLine(); appendLine("ANR trace:"); appendLine(r.readText().take(60_000)) } }
            }
        }.trimEnd()
    }

    private fun summary(ctx: Context): List<Pair<String, String>> {
        // An allowlist (core/ReportPrivacy): ids, names, addresses and per-server lists stay out
        val prefs = ReportPrivacy.settings(ctx.getSharedPreferences("bingepilot", 0).all)
        return listOfNotNull(
            // First: the mail shows the start of the report, and the developer adds a device to the list by it
            "Device code" to Testers.shown(Prefs(ctx).installCode),
            "App" to "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})${if (BuildConfig.DEBUG) " debug" else ""}",
            "Platform" to "Android TV",
            "Device" to "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.SUPPORTED_ABIS.joinToString()}",
            "Memory" to Mem.report(ctx).joinToString(" · "),
            // A line per step the last translation ran, as the model's card turned it on, so a complaint shows it at once
            *MachineTranslator.steps.toTypedArray(),
            Crumbs.text().takeIf { it.isNotBlank() }?.let { "Doing" to it.replace("\n", " | ") },
            "Time" to BugReport.time(),
            "Settings" to prefs,
        )
    }

    /** This app's own lines in the system log (an app reads only its own), including the previous run's if still there. */
    private fun log(): String? = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "4000").redirectErrorStream(true).start()
        p.inputStream.bufferedReader().use { r -> r.lineSequence().filterNot { l -> NOISE.any { it in l } }.joinToString("\n") }
            .also { p.waitFor() }
    }.getOrNull()

    /** System lines that say nothing about the app (the Shield's GPU driver asks for ~90 hidden properties on start). */
    private val NOISE = listOf("Access denied finding property", "Autofill Status")
}
