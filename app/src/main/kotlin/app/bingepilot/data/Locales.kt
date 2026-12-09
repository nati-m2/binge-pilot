package app.bingepilot.data

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** In-app language, applied in attachBaseContext (no AppCompat needed). */
object Locales {
    fun wrap(base: Context): Context {
        val locale = Languages.byCode(Prefs(base).language).locale
        Locale.setDefault(locale)
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(locale)
        cfg.setLayoutDirection(locale)
        return base.createConfigurationContext(cfg)
    }
}
