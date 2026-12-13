package app.bingepilot.data

import android.content.Context
import app.bingepilot.BuildConfig
import app.bingepilot.core.BugReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.io.PrintStream

/** "Save a report" (PC only for now): device, settings, last crash and what this process printed, without secrets. */
object Reports {
    private val ring = ArrayDeque<String>()
    private const val LINES = 3000
    private val line = StringBuilder()

    /** Copies stdout/stderr into a ring of the last lines, and keeps the last crash in [dir]. */
    fun catchCrashes(dir: File) {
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
            runCatching { File(dir, "last-crash.txt").writeText("${java.util.Date()} · ${BuildConfig.VERSION_NAME} · thread ${t.name}\n${e.stackTraceToString()}") }
            if (before != null) before.uncaughtException(t, e) else e.printStackTrace()
        }
    }

    private val PRIVATE = setOf("clientId", "serverId", "serverName", "serverUri", "profileName", "accountToken", "serverToken")

    const val available = true

    /** Writes the report to Downloads (else the settings folder); the user sends the file to the developer. */
    suspend fun save(ctx: Context, message: String?): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val code = BugReport.code()
            val prefs = ctx.getSharedPreferences("bingepilot", 0).all
                .filterKeys { k -> k !in PRIVATE && !k.contains("token", ignoreCase = true) }.toSortedMap()
                .entries.joinToString(", ") { "${it.key}=${it.value}" }
            val rt = Runtime.getRuntime()
            val summary = listOf(
                "App" to "${BuildConfig.VERSION_NAME}${if (BuildConfig.DEBUG) " debug" else ""}",
                "Platform" to "Windows",
                "System" to "${System.getProperty("os.name")} ${System.getProperty("os.version")} · ${System.getProperty("os.arch")} · Java ${System.getProperty("java.version")}",
                "Memory" to "used ${(rt.totalMemory() - rt.freeMemory()) shr 20} MB of ${rt.maxMemory() shr 20} MB",
                "Time" to java.time.ZonedDateTime.now().toString(),
                "Settings" to prefs,
            )
            val crashFile = File(ctx.filesDir, "last-crash.txt")
            val log = synchronized(ring) { ring.joinToString("\n") }
            val body = BugReport.build(code, summary, message, crashFile.takeIf { it.exists() }?.readText(), log)
            val downloads = File(System.getProperty("user.home"), "Downloads").takeIf { it.isDirectory } ?: ctx.filesDir
            val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))
            val out = File(downloads, "BingePilot-report-$stamp-$code.txt")
            out.writeText(body)
            // In the file now: the next report starts clean
            crashFile.delete()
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
