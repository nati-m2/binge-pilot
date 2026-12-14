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
    /** IPv4 addresses (the server's, in network errors): the report promises the server address stays out. */
    private val IPV4 = Regex("""(?<![\w.])(?:\d{1,3}\.){3}\d{1,3}(?![\w.])""")

    /** [text] without tokens, account e-mails and plex.direct ids. */
    fun scrub(text: String): String {
        var s = text
        s = SECRETS[0].replace(s) { it.groupValues[1] + "<token>" }
        s = SECRETS[1].replace(s) { it.groupValues[1] + "<hidden>" }
        s = SECRETS[2].replace(s) { it.groupValues[1] + ".<id>.plex.direct" }
        s = EMAIL.replace(s, "<email>")
        return IPV4.replace(s, "<ip>")
    }

    /** Short code to tell reports apart ("BP-7K3Q"): no 0/O or 1/I. */
    fun code(random: java.util.Random = java.security.SecureRandom()): String {
        val abc = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
        return "BP-" + (1..4).map { abc[random.nextInt(abc.length)] }.joinToString("")
    }

    /**
     * One plain-text report: summary lines, the user's words, the last crash, more [sections] (title to text),
     * then the log (its end, repeated lines folded: [dedupe]).
     */
    fun build(code: String, summary: List<Pair<String, String>>, message: String?, crash: String?, log: String?,
              sections: List<Pair<String, String?>> = emptyList()): String = scrub(buildString {
        appendLine("Binge Pilot report $code")
        summary.forEach { (k, v) -> appendLine("$k: $v") }
        if (!message.isNullOrBlank()) { appendLine(); appendLine("== What happened =="); appendLine(message.trim()) }
        if (!crash.isNullOrBlank()) { appendLine(); appendLine("== Last crash =="); appendLine(crash.trim()) }
        sections.forEach { (title, text) -> if (!text.isNullOrBlank()) { appendLine(); appendLine("== $title =="); appendLine(text.trim()) } }
        if (!log.isNullOrBlank()) {
            val l = dedupe(log)
            appendLine(); appendLine("== Log ==")
            appendLine(if (l.length > MAX_LOG) "…" + l.takeLast(MAX_LOG) else l)
        }
    })

    private val STAMP = Regex("""^\d\d-\d\d \d\d:\d\d:\d\d\.\d+\s+\d+\s+\d+\s+""")

    /**
     * A line that says what one of the last [WINDOW] kept lines said (time and thread ids aside) is dropped,
     * and that line gets "[×n]": runs and small repeating groups fold into their first line.
     */
    fun dedupe(log: String, window: Int = WINDOW): String {
        val kept = ArrayList<String>(); val count = ArrayList<Int>(); val keys = ArrayList<String>()
        log.lineSequence().forEach { line ->
            val key = line.replace(STAMP, "")
            val from = (keys.size - window).coerceAtLeast(0)
            val i = (keys.size - 1 downTo from).firstOrNull { keys[it] == key }
            if (i != null && key.isNotBlank()) count[i]++ else { kept += line; keys += key; count += 1 }
        }
        return kept.indices.joinToString("\n") { if (count[it] > 1) "${kept[it]} [×${count[it]}]" else kept[it] }
    }

    private const val WINDOW = 8
}
