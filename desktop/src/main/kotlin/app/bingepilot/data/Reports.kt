package app.bingepilot.data

import android.content.Context
import app.bingepilot.BuildConfig
import app.bingepilot.core.BugReport
import app.bingepilot.core.Crumbs
import app.bingepilot.core.ReportOutcome
import app.bingepilot.core.ReportQueue
import app.bingepilot.desktop.Config
import app.bingepilot.desktop.SavedPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.io.PrintStream

/**
 * Diagnostics reports: device, settings, last crash and what this process printed, without secrets.
 * Sent to the developer when the build has [BuildConfig.REPORT_URL] (and after a crash, by themselves),
 * else saved as a file to send by hand.
 */
object Reports {
    private val ring = ArrayDeque<String>()
    private const val LINES = 3000
    private val line = StringBuilder()

    const val available = true
    val sends get() = BuildConfig.REPORT_URL.isNotBlank()

    private var crumbsBefore: String? = null

    /**
     * Copies stdout/stderr into a ring of the last lines, and keeps the last crash (with that log) in [dir].
     * A crash left by the previous run is reported now, unless the user turned that off.
     */
    fun catchCrashes(config: Config) {
        this.config = config
        val dir = config.dir
        crumbsBefore = Crumbs.start(dir)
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
                File(dir, "last-crash.txt").writeText("${java.util.Date()} · ${BuildConfig.VERSION_NAME} · thread ${t.name}\n${e.stackTraceToString()}")
                File(dir, "last-crash-log.txt").writeText(log())
            }
            if (before != null) before.uncaughtException(t, e) else e.printStackTrace()
        }
        val crash = File(dir, "last-crash.txt")
        if (!crash.exists()) return
        if (SavedPrefs(config).getBoolean("crashReports", true).not() || !sends) return
        Thread {
            runCatching {
                val code = BugReport.code()
                val logFile = File(dir, "last-crash-log.txt")
                val summary = summary() + listOfNotNull(crumbsBefore?.let { "Doing" to it.replace("\n", " | ") })
                queue(dir).add(code, BugReport.build(code, summary, "(sent automatically after a crash)", crash.readText(),
                    logFile.takeIf { it.exists() }?.readText()))
                crash.delete(); logFile.delete()
            }
            runCatching { queue(dir).flush() }
        }.apply { isDaemon = true; name = "reports" }.start()
    }

    private val PRIVATE = setOf("clientId", "serverId", "serverName", "serverUri", "profileName", "accountToken", "serverToken")

    private fun queue(dir: File) = ReportQueue(File(dir, "reports"), BuildConfig.REPORT_URL)
    private fun log() = synchronized(ring) { ring.joinToString("\n") }

    private lateinit var config: Config

    private fun summary(): List<Pair<String, String>> {
        val prefs = SavedPrefs(config).all
            .filterKeys { k -> k !in PRIVATE && !k.contains("token", ignoreCase = true) }.toSortedMap()
            .entries.joinToString(", ") { "${it.key}=${it.value}" }
        val rt = Runtime.getRuntime()
        return listOf(
            "App" to "${BuildConfig.VERSION_NAME}${if (BuildConfig.DEBUG) " debug" else ""}",
            "Platform" to "Windows",
            "System" to "${System.getProperty("os.name")} ${System.getProperty("os.version")} · ${System.getProperty("os.arch")} · Java ${System.getProperty("java.version")}",
            "Memory" to "used ${(rt.totalMemory() - rt.freeMemory()) shr 20} MB of ${rt.maxMemory() shr 20} MB",
            "Time" to java.time.ZonedDateTime.now().toString(),
            "Settings" to prefs,
        )
    }

    /** Sent to the developer when this build can, else written to Downloads (or the settings folder) to send by hand. */
    suspend fun send(ctx: Context, message: String?): Result<ReportOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val code = BugReport.code()
            val crashFile = File(ctx.filesDir, "last-crash.txt")
            val summary = summary() + listOfNotNull(Crumbs.text().takeIf { it.isNotBlank() }?.let { "Doing" to it.replace("\n", " | ") })
            val body = BugReport.build(code, summary, message, crashFile.takeIf { it.exists() }?.readText(), log())
            val out: ReportOutcome = if (sends) {
                val q = queue(ctx.filesDir)
                q.add(code, body)
                check(q.flush() > 0) { "not sent" }
                ReportOutcome.Sent(code)
            } else {
                val downloads = File(System.getProperty("user.home"), "Downloads").takeIf { it.isDirectory } ?: ctx.filesDir
                val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))
                ReportOutcome.Saved(File(downloads, "BingePilot-report-$stamp-$code.txt").apply { writeText(body) })
            }
            // In the report now: the next one starts clean
            crashFile.delete(); File(ctx.filesDir, "last-crash-log.txt").delete()
            out
        }
    }

    /** The file selected in Explorer (elsewhere: its folder opened). */
    fun show(file: File) {
        runCatching {
            if (System.getProperty("os.name").startsWith("Windows")) ProcessBuilder("explorer.exe", "/select,", file.absolutePath).start()
            else java.awt.Desktop.getDesktop().open(file.parentFile)
        }
    }
}
