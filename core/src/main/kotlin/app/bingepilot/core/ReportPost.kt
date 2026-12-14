package app.bingepilot.core

import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Sends a report as plain text to the developer's address (a Google Apps Script web app that mails it). */
object ReportPost {
    /** Why the last [send] failed, for the log and the report dialog. */
    @Volatile var lastError: String? = null

    /**
     * POSTs [text] to [url]; sent only when the script answers "ok". Apps Script answers a POST with a redirect
     * to the script's output (its "ok", or an error page when the script failed), read here with a GET. Blocking.
     */
    fun send(url: String, text: String): Boolean = runCatching {
        lastError = null
        val c = URL(url).openConnection() as HttpURLConnection
        val answer = try {
            c.requestMethod = "POST"
            c.instanceFollowRedirects = false
            c.doOutput = true
            c.connectTimeout = 15_000; c.readTimeout = 60_000
            c.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            c.outputStream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val next = c.getHeaderField("Location")
            when {
                code in 300..399 && next != null -> read(URL(URL(url), next))
                code in 200..299 -> body(c)
                else -> { lastError = "HTTP $code"; return@runCatching false }
            }
        } finally { c.disconnect() }
        val ok = answer.trim() == "ok"
        if (!ok) lastError = "script answered: " + answer.replace(Regex("<[^>]*>"), " ").replace(Regex("\\s+"), " ").trim().take(300)
        ok
    }.getOrElse { lastError = it.toString(); false }

    private fun body(c: HttpURLConnection) =
        (if (c.responseCode < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText().take(20_000) }.orEmpty()

    private fun read(u: URL): String {
        val g = u.openConnection() as HttpURLConnection
        return try { g.connectTimeout = 15_000; g.readTimeout = 30_000; body(g) } finally { g.disconnect() }
    }
}

/** What a report became: sent (by its code), or saved to a file to send by hand. */
sealed interface ReportOutcome {
    data class Sent(val code: String) : ReportOutcome
    data class Saved(val file: File) : ReportOutcome
}
