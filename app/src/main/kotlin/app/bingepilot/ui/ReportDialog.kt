package app.bingepilot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import app.bingepilot.R
import app.bingepilot.data.Reports
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** Settings › Diagnostics (PC): what goes in, an optional "what happened", then the saved file to send. */
@Composable
fun ReportDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<File?>(null) }
    var failed by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    fun save() {
        if (busy) return
        busy = true; failed = false
        scope.launch {
            Reports.save(ctx, text).fold({ saved = it; Reports.show(it) }, { failed = true })
            busy = false
        }
    }
    Dialog(onDismissRequest = onDismiss) {
        val field = remember { FocusRequester() }
        val close = remember { FocusRequester() }
        Column(Modifier.width(560.dp).background(Pal.Surface, RoundedCornerShape(10.dp)).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.report_title), style = Type.H2)
            val file = saved
            if (file != null) {
                Text(stringResource(R.string.report_sent), style = Type.Body)
                Text(file.path, style = Type.Meta.copy(textDirection = TextDirection.Ltr))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton(stringResource(R.string.report_open), { Reports.show(file) })
                    PillButton(stringResource(R.string.close), onDismiss, Modifier.focusRequester(close))
                }
                LaunchedEffect(Unit) { delay(50); runCatching { close.requestFocus() } }
            } else {
                Text(stringResource(R.string.report_what), style = Type.Meta)
                BasicTextField(text, { text = it.take(2000) },
                    textStyle = Type.Body.copy(color = Pal.Text, textDirection = TextDirection.Content),
                    cursorBrush = SolidColor(Pal.Accent), minLines = 3, maxLines = 6,
                    modifier = Modifier.fillMaxWidth().focusRequester(field).onFocusChanged { focused = it.isFocused }
                        .border(2.dp, if (focused) Pal.Accent else Pal.TextDim, RoundedCornerShape(6.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp))
                Text(stringResource(R.string.report_note), style = Type.Small)
                when {
                    busy -> Text(stringResource(R.string.report_sending), style = Type.Meta)
                    failed -> Text(stringResource(R.string.report_failed), style = Type.Meta.copy(color = Pal.Danger))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton(stringResource(R.string.report_send), { save() })
                    PillButton(stringResource(R.string.cancel), onDismiss)
                }
                LaunchedEffect(Unit) { delay(50); runCatching { field.requestFocus() } }
            }
        }
    }
}
