package app.bingepilot.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import app.bingepilot.R

/** One accent color set. Adding a color = one more entry in [Accents.all] and a name string. */
data class AccentScheme(val id: String, @StringRes val name: Int, val base: Color, val onAccent: Color = Color.Black)

object Accents {
    val Teal = AccentScheme("teal", R.string.accent_teal, Color(0xFF2EC4B6))
    val Orange = AccentScheme("orange", R.string.accent_orange, Color(0xFFF28C28))
    val Blue = AccentScheme("blue", R.string.accent_blue, Color(0xFF2F7CF6), Color.White)
    /** Teal first: the default and the brand color. */
    val all = listOf(Teal, Orange, Blue)
    fun byId(id: String?) = all.firstOrNull { it.id == id } ?: Teal

    /** Set once per Activity start from Prefs.accent; a change needs recreate(), like language. */
    @Volatile var current: AccentScheme = Teal
}

object Pal {
    val Bg = Color(0xFF0F1115)
    val Surface = Color(0xFF1A1D23)
    val SurfaceHi = Color(0xFF262A32)
    val Text = Color(0xFFEDEDED)
    val TextDim = Color(0xFF9AA0A8)
    val Accent get() = Accents.current.base
    /** Text and icons drawn on the accent. */
    val OnAccent get() = Accents.current.onAccent
    val Danger = Color(0xFFE5484D)
}

/** Server titles can be any language: let the text decide its direction. */
val ContentText = TextStyle(textDirection = TextDirection.Content)

object Type {
    val H1 = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold, color = Pal.Text, textDirection = TextDirection.Content)
    val H2 = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Pal.Text)
    val Body = TextStyle(fontSize = 16.sp, color = Pal.Text, lineHeight = 24.sp, textDirection = TextDirection.Content)
    val Meta = TextStyle(fontSize = 14.sp, color = Pal.TextDim)
    val Small = TextStyle(fontSize = 12.sp, color = Pal.TextDim, textDirection = TextDirection.Content)
}

@Composable
fun BingePilotTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Pal.Accent,
            background = Pal.Bg,
            surface = Pal.Surface,
            onSurface = Pal.Text,
            onBackground = Pal.Text,
            error = Pal.Danger,
        ),
        content = content,
    )
}

val LocalNav = staticCompositionLocalOf<Nav> { error("No Nav") }
