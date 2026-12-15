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
import app.bingepilot.core.ServerKind
import coil3.SingletonImageLoader
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Sign out: tokens, saved connection and image cache go; library order per server stays. */
fun signOut(ctx: Context, nav: Nav) {
    val app = ctx.app
    app.theme.stop()
    app.tokens.clear()
    WatchNext.clear(ctx)
    app.prefs.clearServer()
    app.disconnect()
    SingletonImageLoader.get(ctx).memoryCache?.clear()
    nav.replaceAll(Screen.Login)
}

/** Header server button: name, type and address, Plex Home profiles, and sign out (with a confirm step). */
@Composable
fun ServerDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.app
    val nav = LocalNav.current
    var confirm by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onDismiss) {
        val first = remember { FocusRequester() }
        val profileBtn = remember { FocusRequester() }
        Column(Modifier.width(440.dp).background(Pal.Surface, RoundedCornerShape(10.dp)).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(app.prefs.serverName ?: "-", style = Type.H2.copy(textDirection = TextDirection.Content))
            Text(listOfNotNull(app.server?.kind?.name, app.prefs.serverUri).joinToString(" · "), style = Type.Meta)
            // Plex Home: the full-screen avatar picker. Jellyfin: the signed-in user (switching is signing in again)
            if (app.server?.kind == ServerKind.Plex)
                PillButton(stringResource(R.string.profile_switch) + (app.prefs.profileName?.let { "  ·  $it" } ?: ""),
                    { onDismiss(); nav.push(Screen.Profiles(fromMenu = true)) }, Modifier.padding(top = 6.dp).focusRequester(profileBtn))
            else app.prefs.profileName?.let { Text(it, style = Type.Body, modifier = Modifier.padding(top = 6.dp)) }
            if (confirm) Text(stringResource(R.string.sign_out_confirm), style = Type.Body, modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(stringResource(R.string.sign_out), { if (confirm) { onDismiss(); signOut(ctx, nav) } else confirm = true },
                    Modifier.focusRequester(first), danger = true)
                PillButton(stringResource(R.string.cancel), onDismiss)
            }
        }
        // Start on the harmless button; Sign out only once it asks to confirm
        LaunchedEffect(confirm) { delay(50); runCatching { (if (confirm || app.server?.kind != ServerKind.Plex) first else profileBtn).requestFocus() } }
    }
}

/** Server address typed in: "192.168.0.7", "192.168.0.7:32400" or a full URL; [port] when none is given (Plex's by default). */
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
