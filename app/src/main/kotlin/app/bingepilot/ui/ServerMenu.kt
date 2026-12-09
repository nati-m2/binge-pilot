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
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import app.bingepilot.R
import app.bingepilot.app
import app.bingepilot.AppContainer
import app.bingepilot.Profile
import app.bingepilot.ui.screens.homeOrWizard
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
        Column(Modifier.width(440.dp).background(Pal.Surface, RoundedCornerShape(10.dp)).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(app.prefs.serverName ?: "-", style = Type.H2.copy(textDirection = TextDirection.Content))
            Text(listOfNotNull(app.server?.kind?.name, app.prefs.serverUri).joinToString(" · "), style = Type.Meta)
            ProfileChooser(onSwitched = onDismiss)
            if (confirm) Text(stringResource(R.string.sign_out_confirm), style = Type.Body, modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(stringResource(R.string.sign_out), { if (confirm) { onDismiss(); signOut(ctx, nav) } else confirm = true },
                    Modifier.focusRequester(first), danger = true)
                PillButton(stringResource(R.string.cancel), onDismiss)
            }
        }
        LaunchedEffect(confirm) { delay(50); runCatching { first.requestFocus() } }
    }
}

/**
 * Plex Home profiles as pills, the current one marked; a protected one asks for its PIN.
 * After a switch: Home of the new profile. [pickCurrent]: choosing the current profile also goes on
 * (start-up "who is watching"); otherwise it does nothing. Draws nothing for an account without profiles.
 */
@Composable
fun ProfileChooser(onSwitched: () -> Unit, pickCurrent: Boolean = false, title: String? = null, loaded: (List<Profile>) -> Unit = {}) {
    val ctx = LocalContext.current
    val app = ctx.app
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var profiles by remember { mutableStateOf<List<Profile>>(emptyList()) }
    LaunchedEffect(Unit) { profiles = runCatching { app.profiles() }.getOrDefault(emptyList()); loaded(profiles) }
    var pinFor by remember { mutableStateOf<Profile?>(null) }
    var pin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val firstPill = remember { FocusRequester() }
    fun done() {
        onSwitched()
        nav.replaceAll(homeOrWizard(app))
    }
    fun switch(p: Profile, code: String?) {
        if (busy) return
        busy = true; problem = null
        scope.launch {
            val ok = try { app.switchProfile(p, code) }
                catch (e: AppContainer.WrongPin) { problem = R.string.profile_wrong_pin; pin = ""; null }
                catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; false }
            busy = false
            when (ok) {
                true -> {
                    app.theme.stop()
                    SingletonImageLoader.get(ctx).memoryCache?.clear() // watched marks differ per profile
                    WatchNext.refresh(app, ctx)
                    done()
                }
                false -> problem = R.string.profile_failed
                null -> {}
            }
        }
    }
    if (profiles.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title ?: stringResource(R.string.profile), style = if (title != null) Type.H1 else Type.Meta,
            modifier = Modifier.padding(top = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            profiles.forEachIndexed { i, p ->
                PillButton((if (p.current) "✓ " else "") + p.name + (if (p.hasPin && !p.current) " 🔒" else ""), {
                    when {
                        p.current -> if (pickCurrent) done()
                        p.hasPin -> { pinFor = p; pin = ""; problem = null }
                        else -> switch(p, null)
                    }
                }, if (pickCurrent && p.current) Modifier.focusRequester(firstPill) else Modifier)
            }
        }
        if (pickCurrent) LaunchedEffect(profiles) { delay(80); runCatching { firstPill.requestFocus() } }
        val target = pinFor
        if (target != null) {
            val pinFocus = remember { FocusRequester() }
            var focused by remember { mutableStateOf(false) }
            Text(stringResource(R.string.profile_pin, target.name), style = Type.Body.copy(textDirection = TextDirection.Content))
            BasicTextField(pin, { v -> pin = v.filter(Char::isDigit).take(4); if (pin.length == 4) switch(target, pin) },
                singleLine = true,
                textStyle = Type.H2.copy(color = Pal.Text, textDirection = TextDirection.Ltr),
                cursorBrush = SolidColor(Pal.Accent),
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                modifier = Modifier.width(160.dp).focusRequester(pinFocus).onFocusChanged { focused = it.isFocused }
                    .border(2.dp, if (focused) Pal.Accent else Pal.TextDim, RoundedCornerShape(6.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp))
            LaunchedEffect(target) { delay(50); runCatching { pinFocus.requestFocus() } }
        }
        if (busy) Text(stringResource(R.string.profile_switching), style = Type.Meta)
        problem?.let { Text(stringResource(it), style = Type.Meta.copy(color = Pal.Danger)) }
    }
}

/** Start-up "who is watching" (Settings > Server: automatic profile off). */
@Composable
fun ProfilesScreen() {
    val nav = LocalNav.current
    val app = LocalContext.current.app
    Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
        ProfileChooser(onSwitched = {}, pickCurrent = true, title = stringResource(R.string.profile_who),
            // Nothing to choose after all: straight on
            loaded = { if (it.size < 2) nav.replaceAll(homeOrWizard(app)) })
    }
}

/** Server address typed in: "192.168.0.7", "192.168.0.7:32400" or a full URL. */
fun normalizeAddress(text: String): String? {
    val t = text.trim().trimEnd('/')
    if (t.isEmpty()) return null
    val withScheme = if ("://" in t) t else "http://$t"
    val host = withScheme.substringAfter("://")
    return if (':' in host) withScheme else "$withScheme:32400"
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
