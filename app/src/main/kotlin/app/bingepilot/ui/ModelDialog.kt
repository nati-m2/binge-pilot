package app.bingepilot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import app.bingepilot.R
import app.bingepilot.core.ModelCard
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * A translation model: its number, [facts] (recommended, size), what it does and who made it, in [lang]; after them the download,
 * or for one that is [here] the delete ([onTurn] true or false). Where they don't fit, the arrows scroll them first, and get to the buttons at their end.
 */
@Composable
fun ModelDialog(card: ModelCard, name: String, facts: List<String>, lang: String, here: Boolean, onTurn: (Boolean) -> Unit, onDismiss: () -> Unit) {
    // Wider than Android's own width for a dialog; on the PC a click on such a one goes to what is behind it, unless taken here
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val text = remember { FocusRequester() }
        val first = remember { FocusRequester() }
        val scroll = rememberScrollState()
        val scope = rememberCoroutineScope()
        val step = with(LocalDensity.current) { 96.dp.toPx() }
        var reading by remember { mutableStateOf(false) }
        // MAX_VALUE: not measured yet
        fun long() = scroll.maxValue in 1 until Int.MAX_VALUE
        Column(Modifier.width(600.dp).heightIn(max = 490.dp).background(Pal.Surface, RoundedCornerShape(10.dp))
            .pointerInput(Unit) { detectTapGestures { } }.padding(22.dp)) {
            Text(name, style = Type.H2)
            Text((listOf(card.generation) + facts).joinToString(" · "), style = Type.Meta.copy(color = Pal.Accent), modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
            Column(Modifier.weight(1f, fill = false).fillMaxWidth()
                .focusRequester(text).focusProperties { down = first }.onFocusChanged { reading = it.isFocused }
                .onPreviewKeyEvent { e ->
                    val by = when (e.key) { Key.DirectionDown -> step; Key.DirectionUp -> -step; else -> 0f }
                    val more = if (by > 0) scroll.canScrollForward else scroll.canScrollBackward
                    if (by == 0f || !more) return@onPreviewKeyEvent false
                    if (e.type == KeyEventType.KeyDown) scope.launch { scroll.animateScrollBy(by) }
                    true
                }
                .focusable(long()).then(if (long()) Modifier.border(1.dp, if (reading) Pal.Accent else Pal.SurfaceHi, RoundedCornerShape(6.dp)).padding(10.dp) else Modifier)
                .verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                card.about(lang)?.let { Text(it, style = Type.Body) }
                card.credits(lang)?.let {
                    Text(stringResource(R.string.mt_model_credits), style = Type.Meta.copy(color = Pal.Accent), modifier = Modifier.padding(top = 8.dp))
                    Text(it, style = Type.Meta.copy(color = Pal.Text, lineHeight = 21.sp, textDirection = TextDirection.Content))
                }
            }
            Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // One that is here opens on Close: a second OK must not delete it
                if (here) {
                    PillButton(stringResource(R.string.close), onDismiss, Modifier.focusRequester(first))
                    PillButton(stringResource(R.string.menu_delete), { onDismiss(); onTurn(false) }, danger = true)
                } else {
                    PillButton(stringResource(R.string.mt_model_dl), { onDismiss(); onTurn(true) }, Modifier.focusRequester(first))
                    PillButton(stringResource(R.string.cancel), onDismiss)
                }
            }
        }
        LaunchedEffect(Unit) {
            snapshotFlow { scroll.maxValue }.first { it < Int.MAX_VALUE }
            delay(50); runCatching { (if (long()) text else first).requestFocus() }
        }
    }
}
