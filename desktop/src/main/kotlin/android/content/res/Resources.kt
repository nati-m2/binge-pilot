package android.content.res

import android.view.View
import app.bingepilot.desktop.Strings
import java.util.Locale

object Resources { val configuration get() = Configuration }

object Configuration {
    val locales: List<Locale> get() = listOf(Strings.language.locale)
    val layoutDirection: Int get() = if (Strings.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
}
