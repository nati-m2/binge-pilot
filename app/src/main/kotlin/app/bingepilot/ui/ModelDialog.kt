package app.bingepilot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import app.bingepilot.R
import app.bingepilot.core.ModelCard
import kotlinx.coroutines.delay

/** Before a translation model is downloaded: its number, [facts] (recommended, size) and what is new in it, in [lang]. */
@Composable
fun ModelDialog(card: ModelCard, name: String, facts: List<String>, lang: String, onGet: () -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        val first = remember { FocusRequester() }
        Column(Modifier.width(520.dp).background(Pal.Surface, RoundedCornerShape(10.dp)).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(name, style = Type.H2)
            Text((listOf(card.generation) + facts).joinToString(" · "), style = Type.Meta.copy(color = Pal.Accent))
            card.about(lang)?.let {
                // The first one has nothing to be new beside
                if (card.version > 1) Text(stringResource(R.string.mt_model_new), style = Type.Meta, modifier = Modifier.padding(top = 6.dp))
                Text(it, style = Type.Body)
            }
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(stringResource(R.string.mt_model_dl), { onDismiss(); onGet() }, Modifier.focusRequester(first))
                PillButton(stringResource(R.string.cancel), onDismiss)
            }
        }
        LaunchedEffect(Unit) { delay(50); runCatching { first.requestFocus() } }
    }
}
