package app.bingepilot.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.data.Connection
import app.bingepilot.jellyfin.JellyfinDiscovery
import app.bingepilot.plex.PlexGdm
import app.bingepilot.ui.Spinner
import app.bingepilot.ui.load
import app.bingepilot.ui.normalizeAddress
import kotlinx.coroutines.launch

fun portOf(kind: String) = if (kind == "jellyfin") 8096 else 32400

/** What the typed text may mean, to try in this order: a full address without a port may be a site of its own (a reverse proxy). */
fun addressesOf(text: String, port: Int): List<String> {
    val whole = normalizeAddress(text, port) ?: return emptyList()
    val t = text.trim().trimEnd('/')
    return if ("://" in t && t != whole) listOf(t, whole) else listOf(whole)
}

/** Of those, the one to keep when none answers now: a site's own address as typed, else the one with the server's port. */
fun likeliest(tries: List<String>) = tries.firstOrNull { it.startsWith("https://") } ?: tries.last()

/** Where a server is reached: found by itself on the home network, or also at an address typed here. */
@Composable
fun AddressSheet(c: Connection, onDismiss: () -> Unit, onSaved: () -> Unit) {
    val app = LocalContextApp()
    val scope = rememberCoroutineScope()
    var own by remember { mutableStateOf(c.address != null) }
    var text by remember { mutableStateOf(c.address?.removePrefix("http://").orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    /** The address that was tried and didn't answer: it can still be saved, for when the phone is elsewhere. */
    var silent by remember { mutableStateOf<String?>(null) }
    val near by load(c.key) {
        if (c.kind == "jellyfin") JellyfinDiscovery.discover().firstOrNull { it.id == c.serverId }?.address
        else PlexGdm.discover().firstOrNull { it.id == c.serverId }?.uri
    }
    fun save(address: String?) { app.setAddress(c, address); onDismiss(); onSaved() }
    fun go() {
        if (busy) return
        if (!own) { save(null); return }
        val tries = addressesOf(text, portOf(c.kind))
        if (tries.isEmpty()) return
        busy = true; silent = null
        scope.launch {
            val there = tries.firstOrNull { app.answers(c, it) }
            busy = false
            if (there != null) save(there) else silent = likeliest(tries)
        }
    }
    Sheet({ if (!busy) onDismiss() }) {
        SheetTitle(stringResource(R.string.m_address))
        val r = near
        val found = r?.getOrNull()?.substringAfter("://")
        SheetRow(Lu.Wifi, stringResource(R.string.m_address_auto), { own = false; silent = null }, on = !own, detail = when {
            r == null -> stringResource(R.string.servers_searching)
            found != null -> stringResource(R.string.m_address_found, iso(found))
            else -> stringResource(R.string.m_address_auto_note)
        })
        SheetRow(Lu.Globe, stringResource(R.string.m_address_own), { own = true }, on = own, detail = stringResource(R.string.m_address_own_note))
        Column(Modifier.padding(horizontal = 16.dp).padding(top = 10.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (own) {
                Field(text, { text = it; silent = null }, "100.64.0.1", keyboard = KeyboardType.Uri, action = ImeAction.Done, ltr = true) { go() }
                Txt(stringResource(R.string.m_address_both), 13.5f, color = P.Dim, line = 1.5f, modifier = Modifier.padding(horizontal = 6.dp).fillMaxWidth())
            }
            if (silent != null) Txt(stringResource(R.string.m_address_silent), 14f, color = P.Bad, line = 1.45f, modifier = Modifier.padding(horizontal = 6.dp).fillMaxWidth())
            if (busy) Row(Modifier.height(52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Spinner(size = 22.dp); Txt(stringResource(R.string.m_address_checking), 15f, color = P.Dim)
            }
            else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                silent?.let { s -> MainBtn(stringResource(R.string.m_save_anyway), { save(s) }, Modifier.weight(1f), second = true) }
                MainBtn(stringResource(if (silent != null) R.string.retry else R.string.save), { go() }, Modifier.weight(1f), enabled = !own || text.isNotBlank())
            }
        }
    }
}
