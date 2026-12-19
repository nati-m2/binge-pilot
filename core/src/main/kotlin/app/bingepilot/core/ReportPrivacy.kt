package app.bingepilot.core

/**
 * What a diagnostics report may say about the user's setup: settings from an allowlist only, and the words
 * ([privateWords]) that [BugReport.scrub] must take out wherever they appear (server names and hosts, user names).
 */
object ReportPrivacy {
    /**
     * Settings sent as they are: choices from fixed lists, numbers and switches. Anything not here (ids, names,
     * addresses, per-library or per-server keys, sign-ins) stays out; a new setting is left out until it is added here.
     */
    val SETTINGS = setOf(
        "lang", "accent", "serverKind", "audioMode", "speakers", "surroundVia", "wrapRows", "updateSkipped", "uiSounds",
        "themeMusic", "themeVolume", "skipIntro", "skipCredits", "seekPreviews", "skipCountdown", "skipEarlySec",
        "sleepTimerOption", "nightOption", "demoProfiles", "autoProfile", "nightMode", "autoNext", "statsOverlay",
        "autoDownloadSub", "mtHebrewModel", "mtShowEnglish", "otherSubs", "storeLimitMb", "smartSync",
        "syncAfterDownload", "subScale", "subFont", "subColor", "subEdge", "subLangs", "subLang", "av1Convert",
        "testQuiet", "pcVolume",
    )

    /** Settings that list items by server and id: only how many. */
    val COUNTED = setOf("subsOff", "mtOff")

    /** One line: "key=value, ..." of the [SETTINGS] in [all], then the [COUNTED] ones as "key=<n items>". */
    fun settings(all: Map<String, Any?>): String {
        val safe = all.filterKeys { it in SETTINGS }.toSortedMap().map { (k, v) -> "$k=$v" }
        val counted = all.filterKeys { it in COUNTED }.toSortedMap().map { (k, v) ->
            val n = when (v) {
                is Collection<*> -> v.size
                is String -> v.split(',').count { it.isNotBlank() } // the PC keeps a set as "a,b"
                else -> 0
            }
            "$k=<$n item${if (n == 1) "" else "s"}>"
        }
        return (safe + counted).joinToString(", ")
    }

    /**
     * The words to take out of a report from what the app knows about the user: names as they are, and for an
     * address (a URI) its host. Too short or plain-number values are dropped: they would cut
     * versions, times and code out of the report while saying nothing about anyone.
     */
    fun privateWords(values: Iterable<String?>): List<String> = values.asSequence()
        .filterNotNull().map { it.trim() }.filter { it.isNotEmpty() }
        .map { v -> host(v) ?: v } // an address: its host only, so the port and path stay in the report
        .filter { it.length >= 3 && it.any { c -> c.isLetter() } }
        .distinct().sortedByDescending { it.length }.toList()

    /** The host of a URI ("http://media.example.com:8096/x" -> "media.example.com"); null when there is none. */
    fun host(uri: String): String? {
        val m = Regex("""^[A-Za-z][\w+.-]*://(?:[^@/\s]*@)?(\[[^\]]+\]|[^/:?#\s]+)""").find(uri.trim()) ?: return null
        return m.groupValues[1].removePrefix("[").removeSuffix("]").takeIf { it.isNotEmpty() }
    }
}
