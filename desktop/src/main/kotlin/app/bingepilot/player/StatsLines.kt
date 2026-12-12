package app.bingepilot.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.bingepilot.ui.Pal
import app.bingepilot.ui.Type

/** The statistics as a table. They are in English, so it reads left to right in every language. */
@Composable
fun StatsLines(lines: List<String>) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    val style = Type.Small.copy(color = Pal.Text, textDirection = TextDirection.Ltr)
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        lines.forEach { line ->
            Row {
                Text(line.substringBefore(": "), style = style.copy(color = Pal.Accent), maxLines = 1, modifier = Modifier.width(96.dp))
                Text(line.substringAfter(": "), style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 380.dp))
            }
        }
    }
}
