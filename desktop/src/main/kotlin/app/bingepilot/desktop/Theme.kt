package app.bingepilot.desktop

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

/** Same palette as the TV app: dark, teal accent (#2EC4B6). */
object Pal {
    val Bg = Color(0xFF111318)
    val Surface = Color(0xFF1B1E25)
    val Accent = Color(0xFF2EC4B6)
    val OnAccent = Color(0xFF0B0D10)
    val Text = Color(0xFFECEDEF)
    val Dim = Color(0xFF9AA0A8)
}

@Composable
fun BpTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Pal.Accent, onPrimary = Pal.OnAccent, background = Pal.Bg, surface = Pal.Surface,
        onBackground = Pal.Text, onSurface = Pal.Text,
    ),
    // The interface is English: left to right also on a Hebrew or Arabic Windows
    content = { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content) },
)
