package app.bingepilot.data

import java.util.Locale

/** Languages offered for subtitle search, ISO 639-1. Names in the language itself. */
object SubLangs {
    val codes = listOf("he", "en", "ar", "ru", "es", "fr", "de", "it", "pt", "ja")

    fun name(code: String): String = Locale.forLanguageTag(code).let { l ->
        l.getDisplayLanguage(l).replaceFirstChar { it.titlecase(l) }.ifBlank { code }
    }

    /** The preferred language first, then the rest. */
    fun ordered(preferred: String) = listOf(preferred) + codes.filter { it != preferred }
}
