package app.bingepilot.core

import java.net.HttpURLConnection
import java.net.URL
import kotlin.random.Random

/**
 * The devices that get the developer tools. The list is the developer's own, kept in the script that takes the reports
 * (scripts/report-webapp.gs): the app asks it about its own code, which its reports show, and hears true or false, nothing of the others.
 */
object Testers {
    /** What is read off a screen and typed: without those that look alike (0 O, 1 I L, U V). */
    private const val LETTERS = "23456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val LENGTH = 8

    fun newCode(random: Random = Random): String = String(CharArray(LENGTH) { LETTERS[random.nextInt(LETTERS.length)] })

    /** As it is shown: K7QF-2MXP. */
    fun shown(code: String): String = code.chunked(4).joinToString("-")

    /** Whether [code] is in the list of the script at [url]. Blocking; throws when it gives no answer (offline, or a script from before the list). */
    fun ask(url: String, code: String): Boolean {
        // Apps Script answers with a redirect to its output, followed here
        val c = URL("$url?tester=$code").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            check(c.responseCode == 200) { "testers: HTTP ${c.responseCode}" }
            return c.inputStream.bufferedReader().use { it.readText() }.trim().toBooleanStrict()
        } finally { c.disconnect() }
    }
}
