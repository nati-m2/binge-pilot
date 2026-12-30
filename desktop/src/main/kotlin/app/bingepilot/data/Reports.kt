package app.bingepilot.data

import android.content.Context
import app.bingepilot.BuildConfig
import app.bingepilot.core.BugReport
import app.bingepilot.core.Crumbs
import app.bingepilot.core.PlaybackIssues
import app.bingepilot.core.ReportPost
import app.bingepilot.core.ReportPrivacy
import app.bingepilot.core.SubTries
import app.bingepilot.core.Testers
import app.bingepilot.desktop.Config
import app.bingepilot.desktop.SavedPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.io.PrintStream

/**
 * Diagnostics reports, sent to the developer only when the user presses "Send a report": device, settings, last crash,
 * playback problems, the last subtitle searches (with titles) and what this process printed, without secrets.
 */
object Reports {
    private val ring = ArrayDeque<String>()
    private const val LINES = 3000
    private val line = StringBuilder()

    /** Only in a build with the address reports go to (BuildConfig.REPORT_URL). */
    val available get() = BuildConfig.REPORT_URL.isNotBlank()

    private var crumbsBefore: String? = null

    /** Copies stdout/stderr into a ring of the last lines, and keeps the last crash (with that log) for the next report. */
    fun catchCrashes(config: Config) {
        this.config = config
        val dir = config.dir
        crumbsBefore = Crumbs.start(dir)
        PlaybackIssues.start(dir)
        SubTries.start(dir)
        fun tee(to: PrintStream) = PrintStream(object : OutputStream() {
            override fun write(b: Int) {
                to.write(b)
                synchronized(ring) {
                    if (b == '\n'.code) { ring.addLast(line.toString()); line.setLength(0); if (ring.size > LINES) ring.removeFirst() }
                    else if (line.length < 4000) line.append(b.toChar())
                }
            }
        }, true, Charsets.UTF_8)
        System.setOut(tee(System.out)); System.setErr(tee(System.err))
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                File(dir, "last-crash.txt").writeText("${BugReport.time()} · ${BuildConfig.VERSION_NAME} · thread ${t.name}\n${e.stackTraceToString()}")
                File(dir, "last-crash-log.txt").writeText(log())
            }
            if (before != null) before.uncaughtException(t, e) else e.printStackTrace()
        }
    }

    private fun log() = synchronized(ring) { ring.joinToString("\n") }

    private lateinit var config: Config

    private fun summary(ctx: Context): List<Pair<String, String>> {
        // An allowlist (core/ReportPrivacy): ids, names, addresses and per-server lists stay out
        val prefs = ReportPrivacy.settings(SavedPrefs(config).all)
        val rt = Runtime.getRuntime()
        return listOfNotNull(
            // First: the mail shows the start of the report, and the developer adds a computer to the list by it
            "Device code" to Testers.shown(Prefs(ctx).installCode),
            "App" to "${BuildConfig.VERSION_NAME}${if (BuildConfig.DEBUG) " debug" else ""}",
            "Platform" to "Windows",
            "System" to "${System.getProperty("os.name")} ${System.getProperty("os.version")} · ${System.getProperty("os.arch")} · Java ${System.getProperty("java.version")}",
            "Memory" to "used ${(rt.totalMemory() - rt.freeMemory()) shr 20} MB of ${rt.maxMemory() shr 20} MB",
            // The model of the last translation and what of it ran: one line, so a complaint shows it at once
            MachineTranslator.last?.let { "Translation" to it },
            "Time" to BugReport.time(),
            "Settings" to prefs,
        )
    }

    /** "Send a report": returns its code once the developer's script took it; not sent, nothing is lost. */
    suspend fun send(ctx: Context, message: String?): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val code = BugReport.code()
            val crashFile = File(ctx.filesDir, "last-crash.txt")
            val crashLog = File(ctx.filesDir, "last-crash-log.txt")
            val summary = summary(ctx) + listOfNotNull(Crumbs.text().takeIf { it.isNotBlank() }?.let { "Doing" to it.replace("\n", " | ") })
            val body = BugReport.build(code, summary, message, crashFile.takeIf { it.exists() }?.readText(), log(), listOf(
                "Playback problems" to PlaybackIssues.text(),
                "Last subtitle searches" to SubTries.text(),
                "Before the last start, the app was" to crumbsBefore,
                "Log of the run that crashed" to crashLog.takeIf { it.exists() }?.readText()?.let { BugReport.dedupe(it).takeLast(100_000) },
            ), Connections.privateValues(Prefs(ctx), TokenStore(ctx)) + System.getProperty("user.name"))
            check(ReportPost.send(BuildConfig.REPORT_URL, body)) { "not sent: ${ReportPost.lastError}" }
            // Sent: the next report starts clean
            crashFile.delete(); crashLog.delete(); PlaybackIssues.clear(); SubTries.clear(); crumbsBefore = null
            code
        }.onFailure { System.err.println("BP-Report: $it") }
    }
}
