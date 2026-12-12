package app.bingepilot.data

import java.util.Locale

/**
 * The one list of UI languages. To add one: res/values-<code>/strings.xml,
 * an entry here, and the code in app/build.gradle.kts resourceConfigurations.
 * See docs/TRANSLATIONS.md.
 */
data class Language(
    /** Saved in Prefs and used as the values-<code> folder name. */
    val code: String,
    /** BCP-47 tag for formatting and layout direction. */
    val tag: String,
    /** Shown in the picker, in the language itself. */
    val nativeName: String,
) {
    val locale: Locale get() = Locale.forLanguageTag(tag)
}

object Languages {
    val English = Language("en", "en", "English")
    val all = listOf(
        English,
        Language("iw", "he", "עברית"), // Android keeps the legacy "iw" folder name
        Language("es", "es", "Español"),
        Language("fr", "fr", "Français"),
        Language("de", "de", "Deutsch"),
        Language("pt", "pt", "Português"),
        Language("ru", "ru", "Русский"),
        Language("ar", "ar", "العربية"),
    )

    fun byCode(code: String?) = all.firstOrNull { it.code == code } ?: English
}
