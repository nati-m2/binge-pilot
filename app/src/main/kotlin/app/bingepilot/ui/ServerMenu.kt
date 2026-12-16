package app.bingepilot.ui

import app.bingepilot.data.WatchNext
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import app.bingepilot.R
import app.bingepilot.app
import coil3.SingletonImageLoader
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Sign out of the active connection: it and the image cache go; library order per server stays.
 * The other connections stay, and the profiles screen offers their profiles; with none left, sign-in starts over.
 */
fun signOut(ctx: Context, nav: Nav) {
    val app = ctx.app
    app.theme.stop()
    WatchNext.clear(ctx)
    app.removeActiveConnection()
    SingletonImageLoader.get(ctx).memoryCache?.clear()
    nav.replaceAll(if (app.connections().isNotEmpty()) Screen.Profiles() else Screen.Welcome())
}

/** Server address typed in: "192.168.1.20", "192.168.1.20:32400" or a full URL; [port] when none is given (Plex's by default). */
fun normalizeAddress(text: String, port: Int = 32400): String? {
    val t = text.trim().trimEnd('/')
    if (t.isEmpty()) return null
    val withScheme = if ("://" in t) t else "http://$t"
    val host = withScheme.substringAfter("://")
    return if (':' in host.substringBefore('/')) withScheme else "$withScheme:$port"
}

/** One-line text field in the app's style: accent border when focused. */
@Composable
fun InputField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, password: Boolean = false,
               keyboardType: KeyboardType = KeyboardType.Text, imeAction: ImeAction = ImeAction.Next, onAction: () -> Unit = {}) {
    var focused by remember { mutableStateOf(false) }
    BasicTextField(value, onChange, singleLine = true,
        textStyle = Type.Body.copy(color = Pal.Text, textDirection = TextDirection.Ltr),
        cursorBrush = SolidColor(Pal.Accent),
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboardType, imeAction = imeAction),
        keyboardActions = KeyboardActions(onAny = { onAction() }),
        modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
            .border(2.dp, if (focused) Pal.Accent else Pal.TextDim, RoundedCornerShape(6.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp))
}

@Composable
fun AddressDialog(onDismiss: () -> Unit, onConnected: () -> Unit) {
    val app = LocalContext.current.app
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf(app.prefs.serverUri?.substringAfter("://").orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    fun go() {
        val uri = normalizeAddress(text) ?: return
        if (busy) return
        busy = true; failed = false
        scope.launch {
            val ok = app.connectByAddress(uri)
            busy = false
            if (ok) onConnected() else failed = true
        }
    }
    Dialog(onDismissRequest = onDismiss) {
        val field = remember { FocusRequester() }
        Column(Modifier.width(480.dp).background(Pal.Surface, RoundedCornerShape(10.dp)).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.add_by_address), style = Type.H2)
            Text(stringResource(R.string.address_hint), style = Type.Meta)
            BasicTextField(text, { text = it; failed = false }, singleLine = true,
                textStyle = Type.Body.copy(color = Pal.Text, textDirection = TextDirection.Ltr),
                cursorBrush = SolidColor(Pal.Accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { go() }),
                modifier = Modifier.fillMaxWidth().focusRequester(field).onFocusChanged { focused = it.isFocused }
                    .border(2.dp, if (focused) Pal.Accent else Pal.TextDim, RoundedCornerShape(6.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp))
            when {
                busy -> Text(stringResource(R.string.servers_searching), style = Type.Meta)
                failed -> Text(stringResource(R.string.address_failed), style = Type.Meta.copy(color = Pal.Danger))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(stringResource(R.string.connect), { go() })
                PillButton(stringResource(R.string.cancel), onDismiss)
            }
        }
        LaunchedEffect(Unit) { delay(50); runCatching { field.requestFocus() } }
    }
}
