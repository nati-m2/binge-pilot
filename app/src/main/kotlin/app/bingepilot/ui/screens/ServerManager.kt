package app.bingepilot.ui.screens

import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import app.bingepilot.R
import app.bingepilot.app
import app.bingepilot.data.Connection
import app.bingepilot.data.Connections
import app.bingepilot.ui.*
import kotlinx.coroutines.delay

/**
 * Settings > Server: the server connections on this device, where the profiles come from. The one in use is
 * marked; each can be signed out of (confirmed); "Add a server" makes a new one. Switching who watches, on
 * any of them, is the profile button in the Home header, not here.
 */
@Composable
fun ServerManager() {
    val ctx = LocalContext.current
    val app = ctx.app
    val nav = LocalNav.current
    var reload by remember { mutableIntStateOf(0) }
    val active = remember(reload) { if (app.server != null) app.activeConnection() else null }
    // The active one too, in case it was never saved to the list
    val list = remember(reload) { active?.let { Connections.upsert(app.connections(), it) } ?: app.connections() }
    var remove by remember { mutableStateOf<Connection?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        list.forEach { c -> ConnectionRow(c, c.key == active?.key, onSignOut = { remove = c }) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 4.dp)) {
            PillButton("+  " + stringResource(R.string.profile_add), { nav.push(Screen.Welcome(firstRun = false)) })
            PillButton(stringResource(R.string.profile_switch), { nav.push(Screen.Profiles(fromMenu = true)) })
        }
    }

    remove?.let { c ->
        ForgetDialog(c, onDismiss = { remove = null }) {
            remove = null
            if (c.key == app.activeConnection()?.key) signOut(ctx, nav) else { app.removeConnection(c); reload++ }
        }
    }
}

/** One connection: its server type's mark, server and profile, type and address; "In use" and Sign out. */
@Composable
private fun ConnectionRow(c: Connection, current: Boolean, onSignOut: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(if (current) Pal.SurfaceHi else Pal.Surface, RoundedCornerShape(10.dp))
        .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Canvas(Modifier.size(34.dp)) { drawServerMark(c.kind) }
        Column(Modifier.weight(1f)) {
            Text(listOfNotNull(c.serverName, c.userName?.takeIf { it != c.serverName }).joinToString("  ·  "),
                style = Type.Body.copy(fontWeight = FontWeight.SemiBold, textDirection = TextDirection.Content),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${if (c.kind == "jellyfin") "Jellyfin" else "Plex"}  ·  ${c.uri.substringAfter("://")}",
                style = Type.Meta.copy(color = Pal.TextDim), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (current) Text(stringResource(R.string.server_connected), style = Type.Meta.copy(color = Pal.Accent, fontWeight = FontWeight.SemiBold),
            modifier = Modifier.padding(horizontal = 8.dp))
        PillButton(stringResource(R.string.sign_out), onSignOut, danger = true)
    }
}

/** Sign out of one server, after a confirm; the others on this device stay. */
@Composable
private fun ForgetDialog(l: Connection, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        val cancel = remember { FocusRequester() }
        Column(Modifier.width(460.dp).background(Pal.Surface, RoundedCornerShape(10.dp)).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(l.serverName, style = Type.H2.copy(textDirection = TextDirection.Content))
            Text(stringResource(R.string.server_forget_confirm), style = Type.Body)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(stringResource(R.string.sign_out), onConfirm, danger = true)
                // Start on the harmless one
                PillButton(stringResource(R.string.cancel), onDismiss, Modifier.focusRequester(cancel))
            }
        }
        LaunchedEffect(Unit) { delay(50); runCatching { cancel.requestFocus() } }
    }
}
