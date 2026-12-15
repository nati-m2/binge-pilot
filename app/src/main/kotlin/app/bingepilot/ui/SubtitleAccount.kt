package app.bingepilot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import app.bingepilot.R
import app.bingepilot.app
import app.bingepilot.core.OpenSubtitles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings › Subtitles: the user's own OpenSubtitles account on this device (as in Kodi). Signed in, downloads
 * come from it first, on any server; the server's own downloads are used only when it finds nothing.
 */
@Composable
fun SubtitleAccountRow() {
    val app = LocalContext.current.app
    val os = app.openSubtitles
    val scope = rememberCoroutineScope()
    var signedIn by remember { mutableStateOf(os.signedIn) }
    var account by remember { mutableStateOf<OpenSubtitles.Account?>(null) }
    var dialog by remember { mutableStateOf(false) }
    LaunchedEffect(signedIn) { account = if (signedIn) withContext(Dispatchers.IO) { os.account() } else null }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.os_account), style = Type.Body)
        Text(when {
            !os.usable -> stringResource(R.string.os_unavailable)
            !signedIn -> stringResource(R.string.os_signed_out)
            else -> accountLine(os.user.orEmpty(), account)
        }, style = Type.Meta)
        if (os.usable) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!signedIn) PillButton(stringResource(R.string.jf_sign_in), { dialog = true })
            else PillButton(stringResource(R.string.sign_out), {
                scope.launch {
                    withContext(Dispatchers.IO) { os.signOut() }
                    app.subtitleAccountChanged()
                    signedIn = false
                }
            })
        }
    }
    if (dialog) SubtitleSignIn(onDismiss = { dialog = false }) { a ->
        dialog = false; account = a; signedIn = true
        app.subtitleAccountChanged()
    }
}

@Composable
private fun accountLine(user: String, a: OpenSubtitles.Account?): String {
    val left = a?.remaining
    return when {
        a == null -> stringResource(R.string.os_signed_in, user)
        a.vip -> stringResource(R.string.os_signed_in_vip, user) + (left?.let { " · " + stringResource(R.string.os_left, it) } ?: "")
        else -> stringResource(R.string.os_signed_in, user) + (left?.let { " · " + stringResource(R.string.os_left, it) } ?: "")
    }
}

@Composable
private fun SubtitleSignIn(onDismiss: () -> Unit, onDone: (OpenSubtitles.Account) -> Unit) {
    val app = LocalContext.current.app
    val scope = rememberCoroutineScope()
    var user by remember { mutableStateOf(app.openSubtitles.user.orEmpty()) }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun signIn() {
        if (busy || user.isBlank() || pass.isEmpty()) return
        busy = true; wrong = false; error = null
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { app.openSubtitles.signIn(user.trim(), pass) } }
            busy = false
            r.onSuccess(onDone).onFailure { e ->
                if (e is OpenSubtitles.Failure && (e.code == 401 || e.code == 400)) wrong = true
                else error = e.message ?: e.javaClass.simpleName
            }
        }
    }
    Dialog(onDismissRequest = onDismiss) {
        val first = remember { FocusRequester() }
        Column(Modifier.width(480.dp).background(Pal.Surface, RoundedCornerShape(10.dp)).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.os_account), style = Type.H2)
            Text(stringResource(R.string.os_sign_in_hint), style = Type.Meta)
            Text(stringResource(R.string.jf_user), style = Type.Meta)
            InputField(user, { user = it; wrong = false }, Modifier.focusRequester(first))
            Text(stringResource(R.string.jf_pass), style = Type.Meta)
            InputField(pass, { pass = it; wrong = false }, password = true, imeAction = ImeAction.Go, onAction = { signIn() })
            when {
                busy -> Text(stringResource(R.string.os_signing_in), style = Type.Meta)
                wrong -> Text(stringResource(R.string.jf_wrong), style = Type.Meta.copy(color = Pal.Danger))
                error != null -> Text(stringResource(R.string.error_generic, error!!), style = Type.Meta.copy(color = Pal.Danger))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(stringResource(R.string.jf_sign_in), { signIn() })
                PillButton(stringResource(R.string.cancel), onDismiss)
            }
        }
        LaunchedEffect(Unit) { delay(50); runCatching { first.requestFocus() } }
    }
}
