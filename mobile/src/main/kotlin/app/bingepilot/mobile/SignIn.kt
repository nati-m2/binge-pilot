package app.bingepilot.mobile

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.data.Languages
import app.bingepilot.jellyfin.AuthResult
import app.bingepilot.jellyfin.JellyfinAuth
import app.bingepilot.jellyfin.JellyfinDiscovery
import app.bingepilot.jellyfin.JellyfinException
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.Screen
import app.bingepilot.ui.Spinner
import app.bingepilot.ui.load
import app.bingepilot.ui.screens.Found
import app.bingepilot.ui.screens.chooseServer
import app.bingepilot.ui.screens.findServers
import app.bingepilot.ui.screens.homeOrWizard
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The soft teal light of the way in. */
fun Modifier.wayIn() = background(P.Bg).drawBehind {
    drawRect(Brush.radialGradient(0f to Color(0xFF14403D), 0.38f to Color(0xFF122023), 0.72f to P.Bg, center = Offset(size.width / 2, size.height * 0.22f), radius = size.height * 0.6f))
}

/** Plex or Jellyfin. [firstRun]: nothing on this phone yet (language, and the app's name big). */
@Composable
fun WelcomePage(firstRun: Boolean) {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val ctx = LocalContext.current
    var language by remember { mutableStateOf(false) }
    val near by load { JellyfinDiscovery.discover() }
    Column(Modifier.fillMaxSize().wayIn().padding(top = topBar() + 8.dp, bottom = bottomBar() + 20.dp, start = 16.dp, end = 16.dp)) {
        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
            if (nav.stack.size > 1) IconBtn(Lu.Back, stringResource(R.string.back), { nav.pop() })
            Spacer(Modifier.weight(1f))
            if (firstRun) Pill(Languages.byCode(app.prefs.language).nativeName, { language = true }, icon = Lu.Globe, content = true)
        }
        Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(1f))
            Mark(132.dp, 32.dp, Modifier.shadow(26.dp, RoundedCornerShape(32.dp)))
            Spacer(Modifier.height(26.dp))
            Txt(stringResource(R.string.app_name), 34f, 800, line = 1.1f, align = TextAlign.Center, ltr = true)
            Spacer(Modifier.height(10.dp))
            Txt(stringResource(R.string.welcome_tagline), 17f, color = P.Dim, align = TextAlign.Center)
            Spacer(Modifier.weight(2.6f))
        }
        Txt(stringResource(R.string.welcome_pick), 20f, 700, modifier = Modifier.padding(bottom = 14.dp).fillMaxWidth())
        ServerCard("plex", "Plex", stringResource(R.string.m_plex_note), false) { nav.push(Screen.Login) }
        Spacer(Modifier.height(12.dp))
        val found = near?.getOrNull()?.isNotEmpty() == true
        ServerCard("jellyfin", "Jellyfin", stringResource(if (found) R.string.m_jellyfin_found else R.string.welcome_jellyfin), found) { nav.push(Screen.Jellyfin) }
        if (firstRun) Txt(stringResource(R.string.m_more_later), 13f, color = P.Dim, align = TextAlign.Center, modifier = Modifier.padding(top = 16.dp).fillMaxWidth())
    }
    if (language) LanguageSheet { language = false }
}

@Composable
fun LanguageSheet(onDismiss: () -> Unit) {
    val app = LocalContextApp()
    val ctx = LocalContext.current
    PickSheet(stringResource(R.string.settings_language), Languages.all.map { it.code to it.nativeName }, app.prefs.language, onDismiss) {
        if (it != app.prefs.language) { app.prefs.language = it; ctx.activity()?.recreate() }
    }
}

tailrec fun Context.activity(): Activity? = this as? Activity ?: (this as? android.content.ContextWrapper)?.baseContext?.activity()

/** Plex or Jellyfin as a colored circle. Drawn, not the vendors' artwork. */
@Composable
fun ServerFace(kind: String, size: Dp) =
    if (kind == "jellyfin") Box(Modifier.size(size).background(Brush.linearGradient(listOf(Color(0xFFAA5CC3), Color(0xFF00A4DC))), CircleShape), contentAlignment = Alignment.Center) { Ico(Lu.Play, size / 2, Color.White) }
    else Box(Modifier.size(size).background(Color(0xFFE5A00D), CircleShape), contentAlignment = Alignment.Center) { Ico(Lu.Chevron, size * 0.57f, Color(0xFF1A1204)) }

@Composable
private fun ServerCard(kind: String, name: String, note: String, found: Boolean, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().height(76.dp).background(P.Hi, RoundedCornerShape(16.dp)).tap(RoundedCornerShape(16.dp), onClick = onClick).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        ServerFace(kind, 42.dp)
        Column(Modifier.weight(1f)) {
            Txt(name, 18f, 700, content = true, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (found) Box(Modifier.size(7.dp).background(P.Accent, CircleShape))
                Txt(note, 13.5f, color = if (found) P.Soft else P.Dim, lines = 2, line = 1.25f)
            }
        }
        Ico(Lu.Forward, 22.dp)
    }

/** A step of the way in: back, a title, and the content under it. */
@Composable
private fun Step(title: String, sub: String? = null, onBack: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val nav = LocalNav.current
    Column(Modifier.fillMaxSize().wayIn().imePadding().verticalScroll(rememberScrollState())
        .padding(top = topBar() + 4.dp, start = 16.dp, end = 16.dp, bottom = bottomBar() + 20.dp)) {
        IconBtn(Lu.Back, stringResource(R.string.back), { if (onBack != null) onBack() else if (!nav.pop()) nav.replaceAll(Screen.Welcome()) }, Modifier.offset(x = (-8).dp))
        Txt(title, 28f, 800, line = 1.2f, modifier = Modifier.padding(top = 18.dp).fillMaxWidth())
        if (sub != null) Txt(sub, 15f, color = P.Dim, content = true, modifier = Modifier.padding(top = 4.dp).fillMaxWidth())
        Spacer(Modifier.height(24.dp))
        content()
    }
}

@Composable
fun Field(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, keyboard: KeyboardType = KeyboardType.Text,
          password: Boolean = false, action: ImeAction = ImeAction.Next, ltr: Boolean = false, lines: Int = 1, onAction: (() -> Unit)? = null) =
    Box(modifier.fillMaxWidth().heightIn(min = 52.dp).background(P.Hi, RoundedCornerShape(14.dp)).padding(horizontal = 16.dp, vertical = 14.dp),
        contentAlignment = if (lines > 1) Alignment.TopStart else Alignment.CenterStart) {
        if (value.isEmpty()) Txt(hint, 16f, color = P.Dim, lines = lines, modifier = Modifier.fillMaxWidth())
        BasicTextField(value, onChange, Modifier.fillMaxWidth(), singleLine = lines == 1, minLines = lines, cursorBrush = SolidColor(P.Accent),
            textStyle = type(17f, 500).copy(textDirection = if (ltr && value.isNotEmpty()) TextDirection.Ltr else TextDirection.Content, textAlign = sideAlign()),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboard, imeAction = action, autoCorrectEnabled = false.takeIf { password || keyboard == KeyboardType.Uri }),
            keyboardActions = if (onAction != null) KeyboardActions(onAny = { onAction() }) else KeyboardActions.Default)
    }

/** Plex: approved once in the browser, where this phone is usually signed in already; no code to type. */
@Composable
fun PlexPage() {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val ctx = LocalContext.current
    var url by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<Throwable?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    fun open(u: String) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }.onFailure { error = it } }
    LaunchedEffect(attempt) {
        error = null; url = null
        try {
            while (true) {
                val pin = app.account.createPin(strong = true)
                val first = url == null
                app.account.authUrl(pin).let { url = it; if (first) open(it) }
                val end = System.currentTimeMillis() + (pin.expiresIn ?: 900) * 1000L
                while (System.currentTimeMillis() < end) {
                    delay(2000)
                    // The network can drop while the browser is in front: the next check tells
                    val token = runCatching { app.account.checkPin(pin.id).authToken }.getOrNull()
                    if (!token.isNullOrEmpty()) { app.pendingAccount = token; nav.replaceAll(Screen.Servers); return@LaunchedEffect }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e }
    }
    Step(stringResource(R.string.login_title)) {
        val e = error
        if (e != null) {
            Txt(stringResource(R.string.error_generic, iso(e.message ?: e.javaClass.simpleName)), 15f, color = P.Bad, line = 1.5f)
            Spacer(Modifier.height(20.dp))
            MainBtn(stringResource(R.string.retry), { attempt++ }, Modifier.fillMaxWidth(), Lu.Refresh)
        } else {
            Txt(stringResource(R.string.m_plex_browser), 16f, color = P.Body, line = 1.55f)
            Row(Modifier.padding(vertical = 26.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Spinner(size = 24.dp)
                Txt(stringResource(R.string.jf_qc_waiting), 15f, color = P.Dim)
            }
            MainBtn(stringResource(R.string.m_open_browser), { url?.let { open(it) } }, Modifier.fillMaxWidth(), Lu.External, enabled = url != null)
        }
    }
}

/** The account's servers; one alone is used without asking. */
@Composable
fun ServersPage() {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    val state by load(reload) { findServers(app) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    fun go(f: Found) { if (!busy) { busy = true; failed = false
        scope.launch { if (runCatching { chooseServer(app, f) }.getOrDefault(false)) nav.replaceAll(homeOrWizard(app)) else failed = true; busy = false } } }
    fun byAddress() { val tries = addressesOf(address, 32400).ifEmpty { return }
        if (!busy) { busy = true; failed = false; scope.launch {
            val there = tries.firstOrNull { runCatching { app.connectByAddress(it) }.getOrDefault(false) }
            if (there != null) { app.activeConnection()?.let { app.setAddress(it, there) }; nav.replaceAll(homeOrWizard(app)) } else failed = true
            busy = false } } }
    val r = state
    val list = r?.getOrNull()
    LaunchedEffect(list) { list?.singleOrNull()?.takeIf { it.uri != null }?.let { go(it) } }
    Step(stringResource(R.string.servers_title)) {
        when {
            r == null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Spinner(size = 24.dp); Txt(stringResource(R.string.servers_searching), 15f, color = P.Dim) }
            list == null -> Txt(stringResource(R.string.error_generic, iso(r.exceptionOrNull()!!.message.orEmpty())), 15f, color = P.Bad, line = 1.5f)
            list.none { it.uri != null } -> Txt(stringResource(R.string.servers_none), 15f, color = P.Body)
        }
        list?.forEach { f -> Choice("plex", f.name, if (f.uri == null) stringResource(R.string.servers_offline) else f.uri!!.substringAfter("://"), f.uri != null) { go(f) } }
        if (r != null) {
            Spacer(Modifier.height(14.dp))
            Pill(stringResource(R.string.retry), { reload++ }, icon = Lu.Refresh)
            Txt(stringResource(R.string.add_by_address), 16f, 700, modifier = Modifier.padding(top = 28.dp, bottom = 10.dp).fillMaxWidth())
            Field(address, { address = it }, stringResource(R.string.address_hint), keyboard = KeyboardType.Uri, action = ImeAction.Go, ltr = true) { byAddress() }
            if (failed) Txt(stringResource(R.string.address_failed), 14f, color = P.Bad, modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(12.dp))
            MainBtn(stringResource(if (busy) R.string.loading else R.string.connect), { byAddress() }, Modifier.fillMaxWidth(), second = true, enabled = !busy && address.isNotBlank())
        }
    }
}

@Composable
private fun Choice(kind: String, name: String, note: String, on: Boolean, onClick: () -> Unit) =
    Row(Modifier.padding(top = 10.dp).fillMaxWidth().height(68.dp).background(P.Hi, RoundedCornerShape(16.dp)).tap(RoundedCornerShape(16.dp), enabled = on, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        ServerFace(kind, 36.dp)
        Column(Modifier.weight(1f)) {
            Txt(name, 17f, 600, if (on) P.Text else P.Dim, lines = 1, content = true, modifier = Modifier.fillMaxWidth())
            Txt(note, 13f, color = P.Dim, lines = 1, content = true, modifier = Modifier.fillMaxWidth())
        }
        if (on) Ico(Lu.Next, 20.dp, P.Dim)
    }

private class JfServer(val uri: String, val id: String, val name: String, val typed: Boolean)

/** Jellyfin: the server (found on the network, or typed), then a user's password or Quick Connect. */
@Composable
fun JellyfinPage() {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var picked by remember { mutableStateOf<JfServer?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var went by remember { mutableStateOf(false) } // went on by itself; back from there is to choose another
    val found by load(reload) { JellyfinDiscovery.discover() }
    var address by remember { mutableStateOf(app.prefs.serverUri?.takeIf { app.isJellyfin }?.substringAfter("://").orEmpty()) }
    fun reach(tries: List<String>, typed: Boolean = false) {
        if (busy) return
        busy = true; failed = false
        scope.launch {
            picked = tries.firstNotNullOfOrNull { uri ->
                val info = runCatching { JellyfinAuth(app.http, app.jellyfinClient, uri).publicInfo() }.getOrNull()
                info?.id?.let { JfServer(uri, it, info.serverName ?: uri, typed) }
            }
            busy = false
            failed = picked == null
        }
    }
    val p = picked
    if (p != null) {
        androidx.activity.compose.BackHandler { picked = null }
        JellyfinUser(p, { picked = null }) { auth -> scope.launch { if (app.signedInJellyfin(p.uri, p.id, p.name, auth)) {
            if (p.typed) app.activeConnection()?.let { app.setAddress(it, p.uri) }
            nav.replaceAll(homeOrWizard(app))
        } else { picked = null; failed = true } } }
        return
    }
    val list = found?.getOrNull().orEmpty()
    // One on the network and none typed: straight on
    LaunchedEffect(found) { list.singleOrNull()?.takeIf { address.isEmpty() && !went }?.let { went = true; reach(listOf(it.address)) } }
    Step(stringResource(R.string.jf_find)) {
        when {
            found == null || busy -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Spinner(size = 24.dp); Txt(stringResource(R.string.servers_searching), 15f, color = P.Dim) }
            list.isEmpty() -> Txt(stringResource(R.string.servers_none), 15f, color = P.Body)
        }
        list.forEach { s -> Choice("jellyfin", s.name, s.address.substringAfter("://"), true) { reach(listOf(s.address)) } }
        Spacer(Modifier.height(14.dp))
        Pill(stringResource(R.string.retry), { reload++ }, icon = Lu.Refresh)
        Txt(stringResource(R.string.add_by_address), 16f, 700, modifier = Modifier.padding(top = 28.dp, bottom = 10.dp).fillMaxWidth())
        val go = { addressesOf(address, 8096).let { if (it.isNotEmpty()) reach(it, typed = true) } }
        Field(address, { address = it }, stringResource(R.string.m_jf_address), keyboard = KeyboardType.Uri, action = ImeAction.Go, ltr = true, onAction = go)
        if (failed) Txt(stringResource(R.string.jf_not_jellyfin), 14f, color = P.Bad, modifier = Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(12.dp))
        MainBtn(stringResource(R.string.connect), go, Modifier.fillMaxWidth(), second = true, enabled = !busy && address.isNotBlank())
    }
}

@Composable
private fun JellyfinUser(server: JfServer, onBack: () -> Unit, onSignedIn: (AuthResult) -> Unit) {
    val app = LocalContextApp()
    val scope = rememberCoroutineScope()
    val auth = remember(server) { JellyfinAuth(app.http, app.jellyfinClient, server.uri) }
    val copy = LocalClipboardManager.current
    var code by remember { mutableStateOf<String?>(null) }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val users by load(server) { auth.publicUsers() }
    // Quick Connect beside the password: a code, checked every 3 s until approved in another Jellyfin app
    LaunchedEffect(server) {
        if (!auth.quickConnectEnabled()) return@LaunchedEffect
        while (true) {
            val qc = runCatching { auth.quickConnectStart() }.getOrNull() ?: return@LaunchedEffect
            code = qc.code
            var alive = true
            while (alive) {
                delay(3000)
                val s = runCatching { auth.quickConnectState(qc.secret) }
                if (s.isFailure) { alive = false; continue }
                if (s.getOrThrow().authenticated) {
                    runCatching { auth.quickConnectFinish(qc.secret) }.onSuccess { onSignedIn(it); return@LaunchedEffect }.onFailure { error = it.message }
                    alive = false
                }
            }
        }
    }
    fun signIn() {
        if (busy || user.isBlank()) return
        busy = true; wrong = false; error = null
        scope.launch {
            runCatching { auth.signIn(user.trim(), pass) }.onSuccess { onSignedIn(it) }
                .onFailure { if (it is JellyfinException && it.code == 401) wrong = true else error = it.message }
            busy = false
        }
    }
    Step(stringResource(R.string.jf_title), server.name, onBack) {
        users?.getOrNull()?.takeIf { it.isNotEmpty() }?.let { l ->
            LazyRow(Modifier.padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(l) { u -> Pill(u.name, { user = u.name; if (!u.hasPassword) signIn() }, selected = u.name == user, content = true) }
            }
        }
        Field(user, { user = it; wrong = false }, stringResource(R.string.jf_user))
        Spacer(Modifier.height(10.dp))
        Field(pass, { pass = it; wrong = false }, stringResource(R.string.jf_pass), password = true, action = ImeAction.Go) { signIn() }
        val e = error
        if (wrong) Txt(stringResource(R.string.jf_wrong), 14f, color = P.Bad, modifier = Modifier.padding(top = 8.dp))
        else if (e != null) Txt(stringResource(R.string.error_generic, iso(e)), 14f, color = P.Bad, modifier = Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(14.dp))
        MainBtn(stringResource(if (busy) R.string.loading else R.string.jf_sign_in), { signIn() }, Modifier.fillMaxWidth(), enabled = !busy && user.isNotBlank())
        code?.let { c ->
            Column(Modifier.padding(top = 30.dp).fillMaxWidth().background(P.Surface, RoundedCornerShape(16.dp)).padding(18.dp)) {
                Txt("Quick Connect", 16f, 700, content = true, modifier = Modifier.fillMaxWidth())
                Txt(stringResource(R.string.jf_qc_step), 14f, color = P.Dim, line = 1.5f, modifier = Modifier.padding(top = 4.dp))
                Txt(c.chunked(3).joinToString(" "), 38f, 800, line = 1.2f, ltr = true, align = TextAlign.Center,
                    modifier = Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).tap { copy.setText(AnnotatedString(c)) })
            }
        }
    }
}
