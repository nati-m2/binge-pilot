package app.bingepilot.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.data.WatchItem
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.ui.*

/** Watchlist as its own tab. Entries the server lacks are dimmed: details and removal only. */
@Composable
fun WatchlistScreen() {
    val app = LocalContextApp()
    val nav = LocalNav.current
    var reload by remember { mutableIntStateOf(0) }
    val tick = resumeTick()
    val state by load(reload, tick) { app.watchlist.load() }
    var menuFor by remember { mutableStateOf<Item?>(null) }
    var remoteFor by remember { mutableStateOf<Item?>(null) }
    val notInLibrary = stringResource(R.string.not_in_library)

    Column(Modifier.fillMaxSize()) {
        val r = state
        PageHeader(stringResource(listRes(LocalServer.current, R.string.watchlist)), r?.getOrNull()?.size)
        when {
            r == null -> LoadingView()
            r.isFailure -> ErrorView(r.exceptionOrNull()!!) { reload++ }
            r.getOrThrow().isEmpty() -> Centered { Text(stringResource(listRes(LocalServer.current, R.string.watchlist_empty)), style = Type.Body) }
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(6),
                contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 12.dp, bottom = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(26.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                items(r.getOrThrow(), key = { it.remote.id }) { w: WatchItem ->
                    val local = w.local
                    if (local != null) PosterCard(local, { openItem(nav, local) }, { menuFor = local }, width = 120.dp)
                    else PosterCard(w.remote, { remoteFor = w.remote }, { remoteFor = w.remote },
                        width = 120.dp, subtitle = notInLibrary, dim = true)
                }
            }
        }
    }
    menuFor?.let { ContextMenu(it, onDismiss = { menuFor = null }, onChanged = { reload++ }) }
    remoteFor?.let { RemoteWatchDialog(it, onDismiss = { remoteFor = null }, onRemoved = { reload++ }) }
}
