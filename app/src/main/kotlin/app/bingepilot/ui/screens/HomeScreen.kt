package app.bingepilot.ui.screens

import app.bingepilot.ui.CardRowSpace
import app.bingepilot.ui.wrapItem
import app.bingepilot.ui.rowWrap
import app.bingepilot.ui.rememberRowWrap
import app.bingepilot.data.WatchNext
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.tv.material3.Icon
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.launch
import androidx.tv.material3.Text
import androidx.tv.material3.Surface
import androidx.tv.material3.ClickableSurfaceDefaults
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Library
import app.bingepilot.core.LibraryType
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.ui.*
import app.bingepilot.WATCHLIST_KEY
import app.bingepilot.visibleEntries
import app.bingepilot.watchlistEntry
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

private data class HomeData(val sections: List<Library>, val rows: List<Pair<String, List<Item>>>)

@Composable
fun HomeScreen() {
    val app = LocalContextApp()
    val ctxApp = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val nav = LocalNav.current
    var reload by remember { mutableIntStateOf(0) }
    val tick = resumeTick()
    val recentFmt = stringResource(R.string.recently_added_in, "%s")
    val continueLabel = stringResource(R.string.continue_watching)
    val watchlistTitle = stringResource(listRes(LocalServer.current, R.string.watchlist))

    val state by load(reload, tick) {
        val server = app.requireServer()
        val entries = app.visibleEntries(server.libraries() + listOfNotNull(server.personalList?.let { watchlistEntry(watchlistTitle) }))
        val sections = entries.filter { it.id != WATCHLIST_KEY }
        val keys = sections.map { it.id }.toSet()
        coroutineScope {
            // On Deck is server-wide: drop items from hidden libraries
            val deck = async { server.continueWatching().filter { it.libraryId == null || it.libraryId in keys } }
            // The TV's home screen gets the same list
            WatchNext.post(app, ctxApp, deck.await())
            val recent = sections.map { s -> async { recentFmt.format(s.title) to server.recentlyAdded(s) } }
            HomeData(entries, listOf(continueLabel to deck.await()) + recent.awaitAll())
        }
    }
    var menuFor by remember { mutableStateOf<Item?>(null) }
    var focused by remember { mutableStateOf<Item?>(null) }
    val firstCard = remember { FocusRequester() }
    var placedFocus by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        Backdrop(focused)
        Column(Modifier.fillMaxSize()) {
            // Until content is there the gear would be the only focus target: OK would open Settings
            HomeHeader(interactive = state != null) // on error Settings must stay reachable (change server)
            val r = state
            when {
                r == null -> LoadingView()
                r.isFailure -> ErrorView(r.exceptionOrNull()!!) { reload++ }
                else -> {
                    val data = r.getOrThrow()
                    val rows = data.rows.filter { it.second.isNotEmpty() }
                    // Fixed above the rows: inside the list, focusing a card scrolled the tiles' tops off
                    LibraryTiles(data.sections, current = TAB_HOME)
                    LazyColumn(
                        contentPadding = PaddingValues(top = 12.dp, bottom = 48.dp),
                        verticalArrangement = Arrangement.spacedBy(22.dp),
                    ) {
                        rows.forEachIndexed { rowIndex, (title, list) ->
                            item(key = title) {
                                Column {
                                    Text(title, style = Type.H2, modifier = Modifier.padding(horizontal = 48.dp, vertical = 8.dp))
                                    val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
                                    val wrap = rememberRowWrap(rowState, list.size)
                                    CardRowSpace(48.dp) {
                                    LazyRow(
                                        state = rowState,
                                        contentPadding = PaddingValues(horizontal = 48.dp),
                                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                                        modifier = Modifier.rowWrap(wrap),
                                    ) {
                                        itemsIndexed(list, key = { _, m -> m.id }) { i, m ->
                                            var mod = Modifier.onFocusChanged { if (it.hasFocus) focused = m }.wrapItem(wrap, i)
                                            if (rowIndex == 0 && i == 0) mod = mod.focusRequester(firstCard)
                                            Box(mod) {
                                                if (title == continueLabel) ThumbCard(m, { openItem(nav, m) }, { menuFor = m }, width = 280.dp)
                                                else PosterCard(m, { openItem(nav, m) }, { menuFor = m })
                                            }
                                        }
                                    }
                                    }
                                }
                            }
                        }
                    }
                    // Start on the first card (continue watching), once; reloads keep the user's focus
                    LaunchedEffect(rows.isNotEmpty()) {
                        if (rows.isNotEmpty() && !placedFocus) { placedFocus = true; runCatching { firstCard.requestFocus() } }
                    }
                }
            }
        }
    }
    menuFor?.let { ContextMenu(it, onDismiss = { menuFor = null }, onChanged = { reload++ }) }
}

/** Watchlist entry the server doesn't have: details and removal only, no streaming links. */
@Composable
fun RemoteWatchDialog(m: Item, onDismiss: () -> Unit, onRemoved: () -> Unit) {
    val app = LocalContextApp()
    val scope = rememberCoroutineScope()
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        val first = remember { androidx.compose.ui.focus.FocusRequester() }
        Row(Modifier.width(600.dp).background(Pal.Surface, androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).padding(20.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            ServerImage(m.thumb, POSTER_W, POSTER_H, Modifier.width(120.dp).aspectRatio(2f / 3f))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(m.title, style = Type.H2.merge(ContentText))
                Text(listOfNotNull(m.year?.toString(), stringResource(if (m.type == ItemType.Show) R.string.lib_type_show else R.string.lib_type_movie))
                    .joinToString(" · "), style = Type.Meta)
                Text(stringResource(R.string.not_in_library), style = Type.Meta.copy(color = Pal.Accent))
                Text(m.summary.orEmpty(), style = Type.Body.copy(fontSize = 13.sp, lineHeight = 19.sp), maxLines = 6,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton(stringResource(R.string.done), onDismiss, Modifier.focusRequester(first))
                    PillButton(stringResource(listRes(LocalServer.current, R.string.watchlist_remove)), {
                        scope.launch {
                            runCatching { app.watchlist.setByKey(m.id, false) }
                            onDismiss(); onRemoved()
                        }
                    }, danger = true)
                }
            }
        }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    }
}

fun openItem(nav: Nav, m: Item) = when (m.type) {
    ItemType.Show -> nav.push(Screen.Show(m.id))
    ItemType.Season -> nav.push(Screen.Show(m.parentId ?: m.id))
    else -> nav.push(Screen.Detail(m.id))
}

/** Blurred art of the focused item, loaded after focus settles. */
@Composable
fun Backdrop(item: Item?, sharp: Boolean = false) {
    var shown by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(item?.backdropPath) { if (!sharp) delay(350); shown = item?.backdropPath }
    Box(Modifier.fillMaxSize()) {
        if (shown != null) ServerImage(shown, 960, 540, Modifier.fillMaxSize(), blur = if (sharp) 0 else 18)
        // Sharp art (show/episode pages, PM4K-like) gets a flat dim so text stays readable
        Box(Modifier.fillMaxSize().background(if (sharp) Brush.verticalGradient(
            0f to Color(0x990B0E14), 0.6f to Color(0xA60B0E14), 1f to Color(0xD90B0E14))
            else Brush.verticalGradient(0f to Color(0xB30F1115), 0.5f to Color(0xE60F1115), 1f to Pal.Bg)))
    }
}

const val TAB_HOME = "\u0000home"
const val TAB_WATCHLIST = WATCHLIST_KEY

fun sectionIcon(d: Library): ImageVector = when (d.type) {
    LibraryType.PersonalList -> Ic.Bookmark
    LibraryType.Movies -> Ic.Film
    LibraryType.Shows -> Ic.Tv
}

/** App mark: launcher art plus the name. */
@Composable
fun BrandMark(big: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Image(painterResource(R.drawable.ic_launcher_fg), null,
            Modifier.size(if (big) 34.dp else 26.dp).clip(RoundedCornerShape(7.dp)))
        Text(stringResource(R.string.app_name),
            style = Type.H2.copy(fontWeight = FontWeight.Bold, fontSize = if (big) 24.sp else 19.sp))
    }
}

/** Home header: mark on the start side; profile, search, settings and clock on the end side (mockup). */
@Composable
private fun HomeHeader(interactive: Boolean) {
    val app = LocalContextApp()
    val nav = LocalNav.current
    Row(
        Modifier.fillMaxWidth().padding(start = 48.dp, end = 48.dp, top = 24.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BrandMark()
        Spacer(Modifier.weight(1f))
        // Who is watching: switching profiles (on any server connection) starts here
        app.prefs.serverName?.let { server ->
            var profile by remember { mutableStateOf(app.prefs.profileName?.let { it to app.prefs.profileThumb }) }
            LaunchedEffect(Unit) { if (profile == null) profile = app.ensureProfile() }
            val name = profile?.first ?: server
            Surface(
                onClick = { nav.push(Screen.Profiles(fromMenu = true)) },
                modifier = Modifier.focusProperties { canFocus = interactive },
                shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
                colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Pal.Accent,
                    contentColor = Pal.Text, focusedContentColor = Pal.Bg),
                scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
            ) {
                Row(Modifier.padding(start = 6.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProfileAvatar(name, profile?.second, Modifier.size(26.dp), 13.sp, px = 64)
                    Text(name, style = ContentText.merge(Type.Meta.copy(color = Color.Unspecified, textDirection = TextDirection.Content)))
                }
            }
            Spacer(Modifier.width(10.dp))
        }
        IconAction(Ic.Search, { nav.push(Screen.Search) },
            Modifier.focusProperties { canFocus = interactive })
        Spacer(Modifier.width(18.dp))
        IconAction(Ic.Settings, { nav.push(Screen.Settings) },
            Modifier.focusProperties { canFocus = interactive })
        Spacer(Modifier.width(18.dp))
        Clock()
    }
}

/** Big library tiles (mockup): Home, then your libraries (Watchlist included) in your order. */
@Composable
fun LibraryTiles(sections: List<Library>, current: String) {
    val nav = LocalNav.current
    LazyRow(
        contentPadding = PaddingValues(horizontal = 48.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = TAB_HOME) {
            LibraryTile(Ic.Home, stringResource(R.string.home), current == TAB_HOME) { goTab(nav, current, TAB_HOME, null) }
        }
        items(sections, key = { it.id }) { s ->
            LibraryTile(sectionIcon(s), s.title, current == s.id) { goTab(nav, current, s.id, s) }
        }
    }
}

/** Tabs replace each other on top of Home, so Back always returns Home. */
private fun goTab(nav: Nav, current: String, target: String, section: Library?) {
    if (current == target) return
    if (target == TAB_HOME) { nav.replaceAll(Screen.Home); return }
    val screen = if (target == WATCHLIST_KEY) Screen.Watchlist else Screen.Library(section!!)
    if (current == TAB_HOME) nav.push(screen) else nav.replace(screen)
}

@Composable
private fun LibraryTile(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    androidx.tv.material3.Surface(
        onClick = onClick,
        modifier = Modifier.size(width = 112.dp, height = 76.dp),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Pal.Accent else Pal.Surface.copy(alpha = 0.85f),
            focusedContainerColor = Pal.Accent,
            contentColor = if (selected) Pal.OnAccent else Pal.Text,
            focusedContentColor = Pal.OnAccent,
        ),
        border = androidx.tv.material3.ClickableSurfaceDefaults.border(
            focusedBorder = androidx.tv.material3.Border(BorderStroke(2.dp, Pal.Text.copy(alpha = 0.7f)), shape = RoundedCornerShape(10.dp)),
        ),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 8.dp), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, Modifier.size(24.dp))
            Spacer(Modifier.height(6.dp))
            Text(label, style = ContentText.merge(Type.Meta.copy(color = Color.Unspecified, fontSize = 13.sp)),
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

/** Header of a single page (library, Watchlist): Home button, title and count; clock on the end side. */
@Composable
fun PageHeader(title: String, count: Int? = null) {
    val nav = LocalNav.current
    Row(
        Modifier.fillMaxWidth().padding(start = 48.dp, end = 48.dp, top = 24.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        RoundButton(Ic.Home, { nav.replaceAll(Screen.Home) })
        Text(title, style = Type.H2.copy(fontWeight = FontWeight.Bold).merge(ContentText))
        if (count != null && count >= 0) Text("($count)", style = Type.H2.copy(fontWeight = FontWeight.Normal, color = Pal.TextDim))
        Spacer(Modifier.weight(1f))
        Clock()
    }
}
