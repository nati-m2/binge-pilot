package app.bingepilot.core

/**
 * A diagnostics report (Settings › Diagnostics › Save a report, on the PC): a text file the user sends to the
 * developer. Pure text: the app collects the parts, this builds the report and takes secrets out of it.
 */
object BugReport {
    /** Larger logs are cut from the start: the end is what matters. */
    const val MAX_LOG = 300_000

    private val SECRETS = listOf(
        // Plex tokens in URLs and headers
        Regex("""(?i)((?:X-Plex-)?token["']?\s*[=:]\s*["']?)[A-Za-z0-9_\-.~]{8,}"""),
        Regex("""(?i)(Authorization:\s*\w+\s+)\S+"""),
        // plex.direct names carry the server's id
        Regex("""\b(\d{1,3}-\d{1,3}-\d{1,3}-\d{1,3})\.[0-9a-f]{32}\.plex\.direct"""),
    )
    private val EMAIL = Regex("""[\w.+-]+@[\w-]+\.[\w.-]+""")

    /** [text] without tokens, account e-mails and plex.direct ids. */
    fun scrub(text: String): String {
        var s = text
        s = SECRETS[0].replace(s) { it.groupValues[1] + "<token>" }
        s = SECRETS[1].replace(s) { it.groupValues[1] + "<hidden>" }
        s = SECRETS[2].replace(s) { it.groupValues[1] + ".<id>.plex.direct" }
        return EMAIL.replace(s, "<email>")
    }

    /** Short code to tell reports apart ("BP-7K3Q"): no 0/O or 1/I. */
    fun code(random: java.util.Random = java.security.SecureRandom()): String {
        val abc = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
        return "BP-" + (1..4).map { abc[random.nextInt(abc.length)] }.joinToString("")
    }

    /** One plain-text report: summary lines, the user's words, the last crash, then the log (its end). */
    fun build(code: String, summary: List<Pair<String, String>>, message: String?, crash: String?, log: String?): String = scrub(buildString {
        appendLine("Binge Pilot report $code")
        summary.forEach { (k, v) -> appendLine("$k: $v") }
        if (!message.isNullOrBlank()) { appendLine(); appendLine("== What happened =="); appendLine(message.trim()) }
        if (!crash.isNullOrBlank()) { appendLine(); appendLine("== Last crash =="); appendLine(crash.trim()) }
        if (!log.isNullOrBlank()) {
            appendLine(); appendLine("== Log ==")
            appendLine(if (log.length > MAX_LOG) "…" + log.takeLast(MAX_LOG) else log)
        }
    })
}
