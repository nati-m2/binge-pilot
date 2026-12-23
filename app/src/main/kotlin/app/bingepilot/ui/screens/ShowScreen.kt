package app.bingepilot.ui.screens

import app.bingepilot.ui.CardRowSpace
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.itemsIndexed
import app.bingepilot.ui.bleed
import app.bingepilot.ui.wrapItem
import app.bingepilot.ui.rowWrap
import app.bingepilot.ui.rememberRowWrap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.bingepilot.BuildConfig
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.player.PlayerActivity
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.MediaServer
import app.bingepilot.ui.*
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.onFocusChanged

internal val PageTitle = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Light, color = Pal.Text, textDirection = TextDirection.Content)
internal val PageLine = TextStyle(fontSize = 13.sp, color = Color(0xFFE3E7EE), textDirection = TextDirection.Content)
internal val PageKey = TextStyle(fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = Pal.Text)
internal val PageSummary = TextStyle(fontSize = 12.5.sp, lineHeight = 18.sp, color = Color(0xFFE3E7EE), textDirection = TextDirection.Content)

/** Show page (PM4K layout): poster, info, actions, seasons, cast. */
@Composable
fun ShowScreen(id: String) {
    val app = LocalContextApp()
    val ctx = LocalContext.current
    val nav = LocalNav.current
    val server = app.requireServer()
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    val tick = resumeTick()
    val show by load(id, reload, tick) { server.item(id) to server.children(id) }
    var menuFor by remember { mutableStateOf<Item?>(null) }
    var info by remember { mutableStateOf(false) }
    val similar by produceState(emptyList<Item>(), id) {
        value = runCatching { server.similar(id) }.getOrDefault(emptyList())
    }

    val r = show
    when {
        r == null -> { LoadingView(); return }
        r.isFailure -> { ErrorView(r.exceptionOrNull()!!) { reload++ }; return }
    }
    val (meta, seasons) = r!!.getOrThrow()
    LaunchedEffect(meta?.id) {
        val t = meta?.let { server.themeUrl(it) }
        if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "theme for ${meta?.id}: ${t != null}")
        if (meta != null && t != null && app.prefs.themeMusic) app.theme.play(meta.id, t, app.prefs.themeVolume)
    }
    val playFocus = remember { FocusRequester() }

    Box(Modifier.fillMaxSize()) {
        Backdrop(meta, sharp = true)
        val page = rememberScrollState()
        Column(Modifier.fillMaxSize().verticalScroll(page)
            .padding(start = 40.dp, end = 40.dp, top = 22.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            PageTop()

            Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Box(Modifier.width(196.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(3.dp))) {
                    ServerImage(meta?.thumb, POSTER_W, POSTER_H, Modifier.fillMaxSize())
                    if (meta != null) WatchBadge(meta, Modifier.align(Alignment.TopEnd))
                }
                Column(Modifier.weight(1f).padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(meta?.title.orEmpty(), style = PageTitle, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
                    Text(listOfNotNull(
                        meta?.durationMs?.let { stringResource(R.string.minutes, (it / 60000).toInt()) },
                        meta?.genres?.takeIf { it.isNotEmpty() }?.joinToString(" / ") { it.name },
                        meta?.year?.toString(),
                        meta?.contentRating,
                    ).joinToString(" • "), style = PageLine)
                    KeyRows(listOfNotNull(
                        meta?.studio?.let { stringResource(R.string.studio) to it },
                        meta?.cast?.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.cast) to it.take(5).joinToString(" / ") { t -> t.name } },
                    ))
                    Text(meta?.summary.orEmpty(), style = PageSummary, maxLines = 4, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp).fillMaxWidth())
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        IconAction(Ic.Info, { info = true })
                        IconAction(Ic.Play, {
                            scope.launch { nextUp(server, id)?.let { PlayerActivity.start(ctx, it.id, it.resumeMs ?: 0) } }
                        }, Modifier.focusRequester(playFocus))
                        if (meta != null) WatchlistAction(meta)
                        if (meta != null) IconAction(Ic.More, { menuFor = meta })
                    }
                }
            }

            val total = meta?.leafCount ?: 0
            if (total > 0) WatchedRule((meta?.viewedLeafCount ?: 0).toFloat() / total) else AccentRule()
            SeasonsRow(seasons, onMenu = { menuFor = it }) { s -> scope.launch { openSeason(server, s)?.let { nav.push(Screen.Detail(it)) } } }
            // Last row: scroll to the very end so the circles and names aren't cut at the bottom
            CastRow(meta?.cast.orEmpty(), Modifier.revealEndOnFocus(page, scope))
            SimilarRow(similar, Modifier.revealEndOnFocus(page, scope))
        }
    }
    LaunchedEffect(meta?.id) { runCatching { playFocus.requestFocus() } }
    if (info && meta != null) LinesDialog(meta.title, listOfNotNull(meta.summary, meta.studio, meta.releaseDate)) { info = false }
    menuFor?.let { ContextMenu(it, onDismiss = { menuFor = null }, onChanged = { reload++ }) }
}

/** Bookmark toggle; hidden for items the Watchlist can't hold (legacy agents, episodes). */
@Composable
internal fun WatchlistAction(m: Item) {
    val app = LocalContextApp()
    val scope = rememberCoroutineScope()
    if (app.watchlist.keyOf(m) == null) return
    LaunchedEffect(Unit) { app.watchlist.ensureKeys() }
    val on = app.watchlist.keys.value?.contains(app.watchlist.keyOf(m)) == true
    IconAction(if (on) Ic.BookmarkOn else Ic.Bookmark, { scope.launch { runCatching { app.watchlist.toggle(m) } } })
}

/** Home disc on the start side, clock on the end side. */
@Composable
internal fun PageTop() {
    val nav = LocalNav.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        CornerIcon(Ic.Home, { nav.replaceAll(Screen.Home) })
        Spacer(Modifier.weight(1f))
        Clock()
    }
}

@Composable
internal fun KeyRows(pairs: List<Pair<String, String>>) {
    pairs.forEach { (k, v) ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(k.uppercase(), style = PageKey)
            Text(v, style = PageLine, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun SeasonsRow(seasons: List<Item>, onMenu: (Item) -> Unit, onOpen: (Item) -> Unit) {
    if (seasons.isEmpty()) return
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val wrap = rememberRowWrap(list, seasons.size)
    CardRowSpace(22.dp) {
    LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(22.dp), contentPadding = PaddingValues(horizontal = 22.dp, vertical = 10.dp),
        modifier = Modifier.bleed(16.dp).rowWrap(wrap)) {
        itemsIndexed(seasons, key = { _, s -> s.id }) { i, s -> Box(Modifier.wrapItem(wrap, i)) { PosterCard(s, { onOpen(s) }, { onMenu(s) }, width = 100.dp) } }
    }
    }
}

/** Episode to open for a season: first unwatched, else the first. */
internal suspend fun openSeason(server: MediaServer, season: Item): String? {
    val eps = runCatching { server.children(season.id) }.getOrNull().orEmpty()
    return (eps.firstOrNull { (it.resumeMs ?: 0) > 0 } ?: eps.firstOrNull { !it.isWatched } ?: eps.firstOrNull())?.id
}

/** Episode Play starts on the show page: in progress, else first unwatched. */
internal suspend fun nextUp(server: MediaServer, showKey: String): Item? {
    val all = runCatching { server.episodes(showKey) }.getOrNull().orEmpty()
    return all.firstOrNull { (it.resumeMs ?: 0) > 0 } ?: all.firstOrNull { !it.isWatched } ?: all.firstOrNull()
}
