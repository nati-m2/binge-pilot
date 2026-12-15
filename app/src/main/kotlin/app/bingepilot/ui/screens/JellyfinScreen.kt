package app.bingepilot.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.jellyfin.AuthResult
import app.bingepilot.jellyfin.FoundServer
import app.bingepilot.jellyfin.JellyfinAuth
import app.bingepilot.jellyfin.JellyfinDiscovery
import app.bingepilot.jellyfin.JellyfinException
import app.bingepilot.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A Jellyfin server that answered /System/Info/Public. */
private data class Picked(val uri: String, val id: String, val name: String)

/**
 * Jellyfin sign-in: pick the server (found on the home network, or typed in), then Quick Connect
 * (a code approved in another Jellyfin app, like plex.tv/link) or username and password.
 */
@Composable
fun JellyfinScreen() {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var picked by remember { mutableStateOf<Picked?>(null) }
    var checking by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    fun tryServer(uri: String) {
        if (checking) return
        checking = true; failed = false
        scope.launch {
            val info = runCatching { JellyfinAuth(app.http, app.jellyfinClient, uri).publicInfo() }.getOrNull()
            checking = false
            if (info?.id == null) failed = true else picked = Picked(uri, info.id!!, info.serverName ?: uri)
        }
    }

    fun done(p: Picked, auth: AuthResult) = scope.launch {
        if (app.signedInJellyfin(p.uri, p.id, p.name, auth)) nav.replaceAll(homeOrWizard(app)) else failed = true
    }

    val p = picked
    // Back to where this was opened from (the Plex sign-in, or the profiles screen through it)
    if (p == null) FindServer(checking, failed, ::tryServer) { if (!nav.pop()) nav.replaceAll(Screen.Login) }
    else SignIn(p, onBack = { picked = null }) { done(p, it) }
}

@Composable
private fun FindServer(checking: Boolean, failed: Boolean, onPick: (String) -> Unit, onPlex: () -> Unit) {
    val app = LocalContextApp()
    var reload by remember { mutableIntStateOf(0) }
    val found by load(reload) { JellyfinDiscovery.discover() }
    // The last address, or what discovery found first
    var text by remember { mutableStateOf(app.prefs.serverUri?.takeIf { app.isJellyfin }?.substringAfter("://").orEmpty()) }
    val first = remember { FocusRequester() }
    val list: List<FoundServer> = found?.getOrNull().orEmpty()
    // One server on the network and none saved: go straight on
    LaunchedEffect(found) { list.singleOrNull()?.takeIf { text.isEmpty() }?.let { onPick(it.address) } }

    Centered {
        Text(stringResource(R.string.jf_find), style = Type.H1)
        Spacer(Modifier.height(20.dp))
        when {
            found == null -> Text(stringResource(R.string.servers_searching), style = Type.Body)
            list.isEmpty() -> Text(stringResource(R.string.servers_none), style = Type.Body)
            else -> list.forEachIndexed { i, s ->
                PillButton("${s.name}  ·  ${s.address.substringAfter("://")}", { onPick(s.address) },
                    if (i == 0) Modifier.focusRequester(first) else Modifier)
                Spacer(Modifier.height(10.dp))
            }
        }
        Spacer(Modifier.height(18.dp))
        Column(Modifier.width(520.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.jf_address_hint), style = Type.Meta)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                InputField(text, { text = it }, Modifier.weight(1f).then(if (list.isEmpty()) Modifier.focusRequester(first) else Modifier),
                    keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go,
                    onAction = { normalizeAddress(text, 8096)?.let(onPick) })
                PillButton(stringResource(R.string.connect), { normalizeAddress(text, 8096)?.let(onPick) })
            }
            when {
                checking -> Text(stringResource(R.string.servers_searching), style = Type.Meta)
                failed -> Text(stringResource(R.string.jf_not_jellyfin), style = Type.Meta.copy(color = Pal.Danger))
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PillButton(stringResource(R.string.retry), { reload++ })
            PillButton(stringResource(R.string.jf_use_plex), onPlex)
        }
    }
    LaunchedEffect(found) { delay(50); runCatching { first.requestFocus() } }
}

@Composable
private fun SignIn(server: Picked, onBack: () -> Unit, onSignedIn: (AuthResult) -> Unit) {
    val app = LocalContextApp()
    val scope = rememberCoroutineScope()
    val auth = remember(server) { JellyfinAuth(app.http, app.jellyfinClient, server.uri) }
    var code by remember { mutableStateOf<String?>(null) }
    var quickOff by remember { mutableStateOf(false) }
    var usePassword by remember { mutableStateOf(false) }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val users by load(server) { auth.publicUsers() }

    // Quick Connect: a code, checked every 3 s until approved; a new code when the server drops it
    LaunchedEffect(server) {
        if (!auth.quickConnectEnabled()) { quickOff = true; usePassword = true; return@LaunchedEffect }
        while (true) {
            val qc = runCatching { auth.quickConnectStart() }.getOrElse { quickOff = true; usePassword = true; return@LaunchedEffect }
            code = qc.code
            var alive = true
            while (alive) {
                delay(3000)
                val s = runCatching { auth.quickConnectState(qc.secret) }
                if (s.isFailure) { alive = false; continue }
                if (s.getOrThrow().authenticated) {
                    runCatching { auth.quickConnectFinish(qc.secret) }.onSuccess { onSignedIn(it); return@LaunchedEffect }
                        .onFailure { error = it.message }
                    alive = false
                }
            }
        }
    }

    fun signIn() {
        if (busy || user.isBlank()) return
        busy = true; wrong = false; error = null
        scope.launch {
            runCatching { auth.signIn(user.trim(), pass) }
                .onSuccess { onSignedIn(it) }
                .onFailure { if (it is JellyfinException && it.code == 401) wrong = true else error = it.message }
            busy = false
        }
    }

    val firstFocus = remember { FocusRequester() }
    Centered {
        Text(stringResource(R.string.jf_title), style = Type.H1)
        Text(server.name, style = Type.Meta.copy(textDirection = TextDirection.Content))
        Spacer(Modifier.height(20.dp))
        if (!usePassword) {
            Text(stringResource(R.string.jf_qc_step), style = Type.Body)
            Spacer(Modifier.height(16.dp))
            Text(code ?: "······", style = TextStyle(fontSize = 64.sp, fontWeight = FontWeight.Bold, color = Pal.Text, letterSpacing = 12.sp))
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.jf_qc_waiting), style = Type.Meta)
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(stringResource(R.string.jf_password), { usePassword = true }, Modifier.focusRequester(firstFocus))
                PillButton(stringResource(R.string.cancel), onBack)
            }
        } else Column(Modifier.width(460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (quickOff) Text(stringResource(R.string.jf_qc_off), style = Type.Meta)
            // Users the server lists on its sign-in page: one press fills the name
            users?.getOrNull()?.takeIf { it.isNotEmpty() }?.let { list ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    list.take(5).forEach { u -> PillButton(u.name, { user = u.name; if (!u.hasPassword) signIn() }) }
                }
            }
            Text(stringResource(R.string.jf_user), style = Type.Meta)
            InputField(user, { user = it; wrong = false }, Modifier.focusRequester(firstFocus))
            Text(stringResource(R.string.jf_pass), style = Type.Meta)
            InputField(pass, { pass = it; wrong = false }, password = true, imeAction = ImeAction.Go, onAction = { signIn() })
            when {
                busy -> Text(stringResource(R.string.servers_searching), style = Type.Meta)
                wrong -> Text(stringResource(R.string.jf_wrong), style = Type.Meta.copy(color = Pal.Danger))
                error != null -> Text(stringResource(R.string.error_generic, error!!), style = Type.Meta.copy(color = Pal.Danger))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(stringResource(R.string.jf_sign_in), { signIn() })
                if (!quickOff) PillButton(stringResource(R.string.jf_quick_connect), { usePassword = false })
                PillButton(stringResource(R.string.cancel), onBack)
            }
        }
    }
    LaunchedEffect(usePassword) { delay(50); runCatching { firstFocus.requestFocus() } }
}
