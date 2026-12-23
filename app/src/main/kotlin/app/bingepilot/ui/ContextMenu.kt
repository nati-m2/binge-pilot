package app.bingepilot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.*
import app.bingepilot.AppContainer
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.player.SubPilot
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.Library
import app.bingepilot.core.LibraryType
import app.bingepilot.core.MediaServer
import kotlinx.coroutines.launch

internal class MenuItem(val label: Int, val danger: Boolean = false, val run: suspend () -> Unit)

/** What can be done with [item], here and in the phone app. [onTracks], [onDelete]: a window of the caller's own. */
internal fun menuItems(app: AppContainer, nav: Nav, server: MediaServer, item: Item, onChanged: () -> Unit,
                       onTracks: () -> Unit, onDelete: () -> Unit): List<MenuItem> = buildList {
    val key = item.id
    val f = server.features
    // In progress counts as started: offer both (unwatched also clears the resume point)
    val started = item.isWatched || (item.resumeMs ?: 0) > 0 || (item.viewedLeafCount ?: 0) > 0
    if (!item.isWatched) add(MenuItem(R.string.menu_mark_watched) { server.setWatched(key, true); onChanged() })
    if (started) add(MenuItem(R.string.menu_mark_unwatched) { server.setWatched(key, false); onChanged() })
    if (item.type == ItemType.Episode) item.parentId?.let { season ->
        add(MenuItem(R.string.menu_season_watched) { server.setWatched(season, true); onChanged() })
        add(MenuItem(R.string.menu_season_unwatched) { server.setWatched(season, false); onChanged() })
    }
    if (f.rememberTracks && (item.type == ItemType.Movie || item.type == ItemType.Episode))
        add(MenuItem(R.string.playback_settings) { onTracks() })
    // As in the player: what is kept on the device for it, and the downloads on the server
    if (item.type == ItemType.Episode) add(MenuItem(R.string.sub_forget) {
        SubPilot.forget(app.store, item)
        server.item(key)?.let { fresh -> fresh.version?.subtitles.orEmpty().filter { it.external && it.temporary }
            .forEach { t -> runCatching { server.removeSubtitle(fresh, t) } } }
        onChanged()
    })
    if ((item.type == ItemType.Movie || item.type == ItemType.Show) && app.watchlist.keyOf(item) != null) {
        if (app.watchlist.contains(item)) add(MenuItem(listRes(server, R.string.watchlist_remove)) { app.watchlist.toggle(item); onChanged() })
        else add(MenuItem(listRes(server, R.string.watchlist_add)) { app.watchlist.toggle(item); onChanged() })
    }
    // Subtitles off for a whole show or season (the player starts its episodes with none).
    // The show's items only on the show itself; a season or episode offers the season's
    val season = when (item.type) { ItemType.Season -> item.id; ItemType.Episode -> item.parentId; else -> null }
    val show = if (item.type == ItemType.Show) item.id else null
    season?.let { id -> val off = app.prefs.subsOff(id)
        add(MenuItem(if (off) R.string.subs_on_season else R.string.subs_off_season) { app.prefs.setSubsOff(id, !off) }) }
    show?.let { id -> val off = app.prefs.subsOff(id)
        add(MenuItem(if (off) R.string.subs_on_show else R.string.subs_off_show) { app.prefs.setSubsOff(id, !off) }) }
    // No automatic translation for a season or show (human subtitles still come); a library's is in Settings
    season?.let { id -> val off = app.prefs.mtOff(id)
        add(MenuItem(if (off) R.string.mt_on_season else R.string.mt_off_season) { app.prefs.setMtOff(id, !off) }) }
    show?.let { id -> val off = app.prefs.mtOff(id)
        add(MenuItem(if (off) R.string.mt_on_show else R.string.mt_off_show) { app.prefs.setMtOff(id, !off) }) }
    val showKey = if (item.type == ItemType.Episode) item.showId else if (item.type == ItemType.Season) item.parentId else null
    showKey?.let { add(MenuItem(R.string.menu_go_show) { nav.push(Screen.Show(it)) }) }
    item.libraryId?.let { id ->
        val lib = Library(id, item.libraryTitle ?: "",
            if (item.type == ItemType.Movie) LibraryType.Movies else LibraryType.Shows)
        add(MenuItem(R.string.menu_go_library) { nav.push(Screen.Library(lib)) })
    }
    if (f.refresh) add(MenuItem(R.string.menu_refresh) { server.refresh(key); onChanged() })
    if (f.delete) add(MenuItem(R.string.menu_delete, danger = true) { onDelete() })
}

/**
 * PM4K-style item menu. [onChanged] is called after anything that alters
 * the item so the caller can reload.
 */
@Composable
fun ContextMenu(item: Item, onDismiss: () -> Unit, onChanged: () -> Unit) {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val server = app.requireServer()
    var confirmDelete by remember { mutableStateOf(false) }
    var tracks by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { app.watchlist.ensureKeys() }
    app.watchlist.keys.value // recompose when the Watchlist loads
    if (tracks) { TrackDialog(item, onDismiss = onDismiss, onChanged = onChanged); return }

    val items = menuItems(app, nav, server, item, onChanged, onTracks = { tracks = true }, onDelete = { confirmDelete = true })

    Dialog(onDismissRequest = onDismiss) {
        val first = remember { FocusRequester() }
        // Opened by a long press: the same OK is still held, and its release would pick the first row.
        // Swallow OK until a fresh press (repeatCount 0) arrives.
        var armed by remember { mutableStateOf(false) }
        Column(
            Modifier.onPreviewKeyEvent { e ->
                val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                when {
                    armed || !ok -> { if (!ok && e.type == KeyEventType.KeyDown) armed = true; false }
                    e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0 -> { armed = true; false }
                    else -> true
                }
            // Compact, and scrolls when long: it used to fill the screen
            }.width(320.dp).heightIn(max = 460.dp).clip(RoundedCornerShape(10.dp)).background(Pal.Surface)
                .verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            Text(cardTitle(item), style = Type.Body.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold), maxLines = 1,
                modifier = Modifier.padding(horizontal = 10.dp))
            cardSubtitle(item)?.let { Text(it, style = Type.Meta.copy(fontSize = 12.sp), maxLines = 1, modifier = Modifier.padding(horizontal = 10.dp)) }
            Spacer(Modifier.height(6.dp))
            if (!confirmDelete) items.forEachIndexed { i, mi ->
                MenuRow(stringResource(mi.label), mi.danger, if (i == 0) Modifier.focusRequester(first) else Modifier) {
                    scope.launch {
                        runCatching { mi.run() }
                        if (mi.label != R.string.menu_delete && mi.label != R.string.playback_settings) onDismiss()
                    }
                }
            } else {
                Text(stringResource(R.string.delete_confirm, item.title), style = Type.Body)
                Spacer(Modifier.height(8.dp))
                MenuRow(stringResource(R.string.cancel), false, Modifier.focusRequester(first)) { confirmDelete = false }
                MenuRow(stringResource(R.string.menu_delete), true) {
                    scope.launch {
                        runCatching { server.delete(item.id) }
                        onDismiss(); onChanged()
                        if (nav.current is Screen.Detail) nav.pop()
                    }
                }
            }
        }
        LaunchedEffect(confirmDelete) { runCatching { first.requestFocus() } }
    }
}

@Composable
private fun MenuRow(text: String, danger: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(6.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            focusedContainerColor = if (danger) Pal.Danger else Pal.Accent,
            contentColor = if (danger) Pal.Danger else Pal.Text,
            focusedContentColor = Pal.OnAccent,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = Type.Body.copy(fontSize = 14.sp, lineHeight = 18.sp, color = Color.Unspecified))
    }
}
