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
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.*
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.Library
import app.bingepilot.core.LibraryType
import kotlinx.coroutines.launch

private class MenuItem(val label: Int, val danger: Boolean = false, val run: suspend () -> Unit)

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

    val items = buildList {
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
            add(MenuItem(R.string.playback_settings) { tracks = true })
        if ((item.type == ItemType.Movie || item.type == ItemType.Show) && app.watchlist.keyOf(item) != null) {
            if (app.watchlist.contains(item)) add(MenuItem(R.string.watchlist_remove) { app.watchlist.toggle(item); onChanged() })
            else add(MenuItem(R.string.watchlist_add) { app.watchlist.toggle(item); onChanged() })
        }
        val showKey = if (item.type == ItemType.Episode) item.showId else if (item.type == ItemType.Season) item.parentId else null
        showKey?.let { add(MenuItem(R.string.menu_go_show) { nav.push(Screen.Show(it)) }) }
        item.libraryId?.let { id ->
            val lib = Library(id, item.libraryTitle ?: "",
                if (item.type == ItemType.Movie) LibraryType.Movies else LibraryType.Shows)
            add(MenuItem(R.string.menu_go_library) { nav.push(Screen.Library(lib)) })
        }
        if (f.refresh) add(MenuItem(R.string.menu_refresh) { server.refresh(key); onChanged() })
        if (f.delete) add(MenuItem(R.string.menu_delete, danger = true) { confirmDelete = true })
    }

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
            }.width(420.dp).clip(RoundedCornerShape(10.dp)).background(Pal.Surface).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(cardTitle(item), style = Type.H2, maxLines = 1)
            cardSubtitle(item)?.let { Text(it, style = Type.Meta, maxLines = 1) }
            Spacer(Modifier.height(8.dp))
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
        Text(text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = Type.Body.copy(color = Color.Unspecified))
    }
}
