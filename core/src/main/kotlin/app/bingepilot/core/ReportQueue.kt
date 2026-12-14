package app.bingepilot.core

import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Reports waiting to be sent, one text file each in [dir], posted as plain text to [url]
 * (a Google Apps Script web app that mails them to the developer). Kept until a send works.
 */
class ReportQueue(private val dir: File, private val url: String) {
    val enabled get() = url.isNotBlank()

    /** Keeps [report] for sending; returns its file. */
    fun add(code: String, report: String): File {
        dir.mkdirs()
        // Only the newest few: a crash loop must not fill the disk
        dir.listFiles { f -> f.name.endsWith(".txt") }?.sortedBy { it.lastModified() }?.dropLast(KEEP - 1)?.forEach { it.delete() }
        return File(dir, "$code.txt").apply { writeText(report) }
    }

    /** Sends every waiting report (oldest first); returns how many went. Blocking: call off the main thread. */
    fun flush(): Int {
        if (!enabled) return 0
        var sent = 0
        dir.listFiles { f -> f.name.endsWith(".txt") }?.sortedBy { it.lastModified() }?.forEach { f ->
            if (post(url, f.readText())) { f.delete(); sent++ } else return sent
        }
        return sent
    }

    companion object {
        private const val KEEP = 5

        /** Why the last [post] failed, for the log. */
        @Volatile var lastError: String? = null

        /**
         * POSTs [text] to [url]. Apps Script answers a POST with a redirect to its result, after the script ran,
         * so a redirect counts as sent (not followed: that would be a second, empty request).
         */
        fun post(url: String, text: String): Boolean = runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.requestMethod = "POST"
                c.instanceFollowRedirects = false
                c.doOutput = true
                c.connectTimeout = 15_000; c.readTimeout = 30_000
                c.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                c.outputStream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                val code = c.responseCode
                if (code !in 200..399) lastError = "HTTP $code"
                code in 200..399
            } finally { c.disconnect() }
        }.getOrElse { lastError = it.toString(); false }
    }
}

/** What a report became: sent (by its code), or saved to a file to send by hand. */
sealed interface ReportOutcome {
    data class Sent(val code: String) : ReportOutcome
    data class Saved(val file: File) : ReportOutcome
}
