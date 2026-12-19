package app.bingepilot.core

/**
 * A diagnostics report (Settings › Diagnostics › Send a report): text the user sends to the developer. Pure text:
 * the app collects the parts, this builds the report and takes out secrets and whatever says who or where the user is.
 */
object BugReport {
    /** Larger logs are cut from the start: the end is what matters. */
    const val MAX_LOG = 300_000

    private val SECRETS = listOf(
        // Plex tokens in URLs and headers
        Regex("""(?i)((?:X-Plex-)?token["']?\s*[=:]\s*["']?)[A-Za-z0-9_\-.~]{8,}"""),
        Regex("""(?i)(Authorization:\s*\w+\s+)\S+"""),
        // Jellyfin's key in player URLs
        Regex("""(?i)((?:api_?key)["']?\s*[=:]\s*["']?)[A-Za-z0-9_\-.~]{8,}"""),
    )
    private val EMAIL = Regex("""(?<![\w.+-])[\w.+-]+@[\w-]+\.[\w.-]+""")

    /** A plex.direct name: the dashed address (it can be a public one) and the server's id, all of it out. */
    private val PLEX_DIRECT = Regex("""(?i)\b[0-9a-z-]+\.[0-9a-f]{32}\.plex\.direct\b""")

    /** The host of a URL: everything between "scheme://" (and a user@) and the port, path or end. */
    private val URL_HOST = Regex("""(?i)\b([a-z][a-z0-9+.\-]*://)([^\s/?#@"'<>]*@)?(\[[0-9a-f:.%\w]*\]|[^\s/?#:"'<>()\[\],;]+)""")

    /** Places where errors name a host without a URL (Android, OkHttp, Java, TLS). */
    private val NAMED_HOST = listOf(
        Regex("""(?i)(resolve host\s+")([^"]+)(")"""),
        Regex("""(UnknownHostException:\s*)([\w-]+(?:\.[\w-]+)+|[\w-]+(?=:\s))()"""),
        Regex("""(?i)(connect to\s+)([A-Za-z0-9][\w-]*(?:\.[\w-]+)+|[A-Za-z0-9][\w-]*(?=/|:\d))()"""),
        Regex("""(?i)(Hostname\s+)([\w.-]+)(\s+not verified)"""),
        Regex("""(?i)(\bhost\s*[=:]\s*"?)([A-Za-z0-9][\w-]*(?:\.[\w-]+)+|[A-Za-z0-9][\w-]*(?=:\d))()"""),
        Regex("""(\bCN=)([\w.*-]+)()"""),
    )

    /** Services every user's app talks to: not about anyone, and they say which part failed. */
    private val PUBLIC_HOSTS = listOf("plex.tv", "github.com", "githubusercontent.com", "opensubtitles.com", "opensubtitles.org")
    private fun isPublic(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        return h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "0.0.0.0" ||
            PUBLIC_HOSTS.any { h == it || h.endsWith(".$it") }
    }

    /** The user's folder in a path names the user: C:\Users\<name>\, /home/<name>/, /Users/<name>/. */
    private val HOME = listOf(
        // Windows names may hold spaces: up to the next separator
        Regex("""(?i)(\b[a-z]:[\\/]+(?:Users|Documents and Settings)[\\/]+)([^\\/\r\n"'<>:|*?]+)(?=[\\/])"""),
        Regex("""(?i)(\b[a-z]:[\\/]+(?:Users|Documents and Settings)[\\/]+|(?<![\w.])/(?:home|Users)/)([^\\/\s"'<>:]+)"""),
    )

    /** IPv4 addresses (the server's, in network errors). Loopback stays: it is this device. */
    private val IPV4 = Regex("""(?<![\w.])(?:\d{1,3}\.){3}\d{1,3}(?!\w|\.\w)""")

    /** Candidates for IPv6 addresses, checked by [isIpv6] (times like 12:34:56 and "Foo::bar" are not). */
    private val IPV6 = Regex("""(?<![\w:.%])[0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7}(?::(?:\d{1,3}\.){3}\d{1,3})?(?:%[\w.-]+)?(?![\w:]|\.\d)""")

    private fun isIpv6(s: String): Boolean {
        val a = s.substringBefore('%')
        val v4 = Regex("""(?:\d{1,3}\.){3}\d{1,3}$""").find(a)
        val head = if (v4 != null) a.removeSuffix(v4.value).removeSuffix(":") else a
        val groups = head.split(':')
        if (a.indexOf("::") != a.lastIndexOf("::")) return false
        if (!groups.all { it.length <= 4 && it.all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' } }) return false
        val full = groups.size + (if (v4 != null) 2 else 0)
        return if ("::" in a) a != "::" && full <= 9 && groups.any { it.isNotEmpty() } else full == 8
    }

    private fun address(host: String): String {
        val h = host.removePrefix("[").removeSuffix("]")
        return when {
            isPublic(h) -> host
            h.endsWith(".plex.direct", ignoreCase = true) -> "<host>.plex.direct"
            IPV4.matches(h) -> "<ip>"
            ':' in h -> "<ip>"
            else -> "<host>"
        }
    }

    /**
     * [text] without secrets or anything that says who or where the user is: tokens, account e-mails, the
     * [private] words (server names and hosts, user names: [ReportPrivacy.privateWords]) wherever they appear,
     * plex.direct names, the host of every URL, hosts named in network errors, and IPv4/IPv6 addresses.
     * Ports and paths stay; so do versions ("1.2.3"), times ("12:34:56") and stack traces.
     */
    fun scrub(text: String, private: Collection<String?> = emptyList()): String {
        var s = text
        s = SECRETS[0].replace(s) { it.groupValues[1] + "<token>" }
        s = SECRETS[1].replace(s) { it.groupValues[1] + "<hidden>" }
        s = SECRETS[2].replace(s) { it.groupValues[1] + "<token>" }
        // Known names first, longest first: a server name can hold a space, a host can hold dots
        ReportPrivacy.privateWords(private).forEach { w ->
            val placeholder = if (' ' !in w && ('.' in w || ':' in w)) address(w) else "<name>"
            if (placeholder == w) return@forEach
            // Letters of any script spelled out: Android's regex engine (ICU) rejects (?U), the JVM's way to say it
            s = Regex("""(?<![\p{L}\p{N}_.<-])""" + Regex.escape(w) + """(?![\p{L}\p{N}_>-]|\.[\p{L}\p{N}_])""", RegexOption.IGNORE_CASE)
                .replace(s, Regex.escapeReplacement(placeholder))
        }
        HOME.forEach { r -> s = r.replace(s) { m -> if (m.groupValues[2].lowercase() in SHARED_HOMES) m.value else m.groupValues[1] + "<user>" } }
        s = PLEX_DIRECT.replace(s, "<host>.plex.direct")
        s = URL_HOST.replace(s) { m ->
            val (scheme, user, host) = m.destructured
            if (host.startsWith("<") || scheme.lowercase() in LOCAL_SCHEMES) m.value
            else scheme + (if (user.isNotEmpty()) "<user>@" else "") + address(host)
        }
        s = EMAIL.replace(s, "<email>")
        NAMED_HOST.forEach { r ->
            s = r.replace(s) { m ->
                val host = m.groupValues[2]
                val out = if (host.startsWith("<") || host.endsWith(".plex.direct")) host else address(host)
                m.groupValues[1] + out + m.groupValues[3]
            }
        }
        s = DATE_ZONE.replace(s) { it.groupValues[1] + " " + it.groupValues[2] }
        s = IPV6.replace(s) { if (isIpv6(it.value) && !isPublic(it.value)) "<ip>" else it.value }
        return IPV4.replace(s) { if (isPublic(it.value)) it.value else "<ip>" }
    }

    /** java.util.Date's text names the time zone ("Fri Dec 18 21:04:20 IST 2026"): that says where the user is. */
    private val DATE_ZONE = Regex("""\b((?:Mon|Tue|Wed|Thu|Fri|Sat|Sun) (?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec) [ \d]\d \d\d:\d\d:\d\d) (?:[A-Z]{2,5}|GMT[+-]\d\d:\d\d) (\d{4})\b""")

    /** A moment as the report writes it: local time with its offset from UTC, no zone name ("2026-12-18T21:04:20+02:00"). */
    fun time(ms: Long = System.currentTimeMillis()): String =
        java.time.OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(ms), java.time.ZoneId.systemDefault()).withNano(0).toString()

    private val SHARED_HOMES = setOf("public", "default", "all users", "<user>")
    private val LOCAL_SCHEMES = setOf("file://", "content://", "jar:file://", "android.resource://", "data://")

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
              sections: List<Pair<String, String?>> = emptyList(), private: Collection<String?> = emptyList()): String = scrub(buildString {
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
    }, private)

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
