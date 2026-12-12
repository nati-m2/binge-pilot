package app.bingepilot.desktop

import app.bingepilot.RNames
import app.bingepilot.data.Language
import app.bingepilot.data.Languages
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** The TV app's strings.xml files, in the language chosen in the app. */
object Strings {
    var language: Language = Languages.English; private set
    val rtl get() = language.tag == "he" || language.tag == "ar"
    private val english by lazy { load("values") }
    private var texts: Map<String, String> = emptyMap()

    fun use(code: String) {
        language = Languages.byCode(code)
        Locale.setDefault(language.locale)
        texts = if (language == Languages.English) english else load("values-${language.code}")
    }

    fun get(id: Int): String { val name = RNames.string[id]; return texts[name] ?: english[name] ?: name }
    fun get(id: Int, vararg args: Any?): String = String.format(language.locale, get(id), *args)

    private fun load(folder: String): Map<String, String> {
        val doc = Strings::class.java.getResourceAsStream("/res/$folder/strings.xml")!!.use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }
        val all = doc.getElementsByTagName("string")
        return (0 until all.length).associate { i -> all.item(i).let { it.attributes.getNamedItem("name").nodeValue to unescape(it.textContent) } }
    }

    /** Android's rules: spaces run together unless quoted, and backslash escapes. */
    internal fun unescape(raw: String): String {
        val out = StringBuilder()
        var quoted = false; var i = 0
        val s = raw.trim()
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' && i + 1 < s.length -> {
                    i++
                    when (s[i]) {
                        'n' -> out.append('\n'); 't' -> out.append('\t')
                        'u' -> { out.append(s.substring(i + 1, i + 5).toInt(16).toChar()); i += 4 }
                        else -> out.append(s[i])
                    }
                }
                c == '"' -> quoted = !quoted
                c.isWhitespace() && !quoted -> if (!out.endsWith(' ') && !out.endsWith('\n')) out.append(' ')
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }
}
