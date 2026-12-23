package app.bingepilot.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.bingepilot.AppContainer
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.plex.GdmServer
import app.bingepilot.plex.PlexGdm
import app.bingepilot.plex.Resource
import app.bingepilot.ui.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** An account server (res) or one only found by GDM on the LAN (lan). */
internal data class Found(val res: Resource?, val uri: String?, val lan: GdmServer? = null) {
    val name get() = res?.name ?: lan?.name.orEmpty()
}

/** The account's servers and those answering on the network, reachable ones first. */
internal suspend fun findServers(app: AppContainer): List<Found> {
    val token = app.plexAccount()!!
    return coroutineScope {
        val gdm = async { PlexGdm.discover() }
        val servers = app.account.servers(token)
        val known = servers.map { async { Found(it, app.picker.pick(it)) } }.awaitAll()
        val lan = gdm.await()
        // An account server the picker missed may still answer at its GDM address
        val merged = known.map { f ->
            if (f.uri != null) f else lan.firstOrNull { it.id == f.res?.clientIdentifier }
                ?.let { f.copy(uri = it.uri) } ?: f
        }
        val extra = lan.filter { g -> servers.none { it.clientIdentifier == g.id } }
            .map { Found(null, it.uri, it) }
        (merged + extra).sortedByDescending { it.uri != null }
    }
}

/** Connects to [f]; false when it can't. */
internal suspend fun chooseServer(app: AppContainer, f: Found): Boolean {
    val uri = f.uri ?: return false
    if (f.res == null) return app.connectByAddress(uri)
    app.choosePlex(f.res.clientIdentifier, f.res.name, uri, f.res.accessToken ?: app.plexAccount()!!)
    return true
}

@Composable
fun ServersScreen() {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }

    val state by load(reload) {
        findServers(app)
    }

    var failed by remember { mutableStateOf(false) }

    fun choose(f: Found) {
        if (f.uri == null) return
        scope.launch { if (chooseServer(app, f)) nav.replaceAll(homeOrWizard(app)) else failed = true }
    }

    var address by remember { mutableStateOf(false) }
    if (address) AddressDialog(onDismiss = { address = false }) { address = false; nav.replaceAll(homeOrWizard(app)) }

    val r = state
    when {
        r == null -> Centered { Text(stringResource(R.string.servers_searching), style = Type.Body) }
        r.isFailure -> ErrorView(r.exceptionOrNull()!!) { reload++ }
        else -> {
            val list = r.getOrThrow()
            // Single reachable server: skip the choice
            LaunchedEffect(list) {
                list.singleOrNull { it.uri != null }?.takeIf { list.size == 1 }?.let { scope.launch { choose(it) } }
            }
            val first = remember { FocusRequester() }
            Centered {
                Text(stringResource(R.string.servers_title), style = Type.H1)
                Spacer(Modifier.height(24.dp))
                if (list.none { it.uri != null }) {
                    Text(stringResource(R.string.servers_none), style = Type.Body)
                    Spacer(Modifier.height(16.dp))
                    PillButton(stringResource(R.string.retry), { reload++ }, Modifier.focusRequester(first))
                } else list.forEachIndexed { i, f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PillButton(f.name, { choose(f) }, if (i == 0) Modifier.focusRequester(first) else Modifier)
                        if (f.uri == null) Text("  " + stringResource(R.string.servers_offline), style = Type.Meta)
                    }
                    Spacer(Modifier.height(12.dp))
                }
                if (failed) {
                    Text(stringResource(R.string.address_failed), style = Type.Meta)
                    Spacer(Modifier.height(8.dp))
                }
                Spacer(Modifier.height(12.dp))
                PillButton(stringResource(R.string.add_by_address), { address = true })
            }
            LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        }
    }
}
