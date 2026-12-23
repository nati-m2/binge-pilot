package app.bingepilot.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.Screen
import app.bingepilot.ui.ServerImage
import app.bingepilot.ui.listRes
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private class Show(val item: Item, val seasons: List<Item>, val episodes: List<Item>) {
    fun of(season: Item) = episodes.filter { it.parentId == season.id }.ifEmpty { episodes.filter { it.parentIndex != null && it.parentIndex == season.index } }
    /** What the page's button plays: in progress, else the first unwatched. */
    val next = episodes.firstOrNull { (it.resumeMs ?: 0) > 0 } ?: episodes.firstOrNull { !it.isWatched } ?: episodes.firstOrNull()
}

/** A show: its seasons to choose from, and the episodes one under the other. */
@Composable
fun ShowPage(id: String) {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val server = app.requireServer()
    val scope = LocalContextScope.current
    var reload by remember { mutableIntStateOf(0) }
    val state by keptLoad("show", reload, backTick()) {
        coroutineScope {
            val item = async { server.item(id) }; val seasons = async { server.children(id) }; val eps = async { server.episodes(id) }
            Show(item.await() ?: error("Not found"), seasons.await(), eps.await())
        }
    }
    val similar by keptLoad("similar") { server.similar(id) }
    var picked by kept("season") { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf<Item?>(null) }
    var keep by remember { mutableStateOf(false) }
    var here by remember { mutableStateOf<Item?>(null) }
    LaunchedEffect(Unit) { app.watchlist.ensureKeys() }
    val r = state
    if (r?.isFailure == true) { Problem(r.exceptionOrNull()!!, Modifier.fillMaxSize(), back = true) { reload++ }; return }
    val show = r?.getOrNull()
    val m = show?.item
    LaunchedEffect(m?.id) {
        val t = m?.let { server.themeUrl(it) }
        if (m != null && t != null && app.prefs.themeMusic) app.theme.play(m.id, t, app.prefs.themeVolume)
    }
    val list = rememberLazyListState()
    // The season being watched, until another is chosen
    val season = show?.let { s -> s.seasons.firstOrNull { it.id == picked } ?: s.seasons.firstOrNull { it.id == s.next?.parentId } ?: s.seasons.firstOrNull() }

    Box(Modifier.fillMaxSize()) {
        Hero(m?.wide(), 330.dp, { if (list.firstVisibleItemIndex > 0) 4000 else list.firstVisibleItemScrollOffset })
        if (m == null) Waiting()
        else LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = dockSpace())) {
            item(key = "head") {
                Column(Modifier.padding(top = 268.dp, start = 16.dp, end = 16.dp)) {
                    Txt(m.title, 32f, 800, line = 1.1f, lines = 3, content = true, modifier = Modifier.fillMaxWidth())
                    val left = m.unwatchedLeaves
                    Txt(listOfNotNull(m.year?.toString(), m.genres.firstOrNull()?.name?.let { iso(it) },
                        if (left != null && left > 0) stringResource(R.string.unwatched_count, left) else m.leafCount?.let { stringResource(R.string.episodes_count, it) })
                        .joinToString(" · "), 15f, color = Color(0xFFCDD1D7), lines = 2, modifier = Modifier.padding(top = 8.dp).fillMaxWidth())
                    Summary(m.summary, 4, Modifier.padding(top = 10.dp))
                }
            }
            item(key = "seasons") {
                Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val at = show.seasons.indexOfFirst { it.id == season?.id }.coerceAtLeast(0)
                    LazyRow(Modifier.weight(1f), rememberLazyListState((at - 1).coerceAtLeast(0)), contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(show.seasons, key = { it.id }) { s ->
                            Pill(s.index?.takeIf { it > 0 }?.let { stringResource(R.string.season_n, it) } ?: s.title, { picked = s.id }, selected = s.id == season?.id,
                                content = true, onLong = { menu = s })
                        }
                    }
                    if (app.watchlist.keyOf(m) != null) {
                        val on = app.watchlist.keys.value?.contains(app.watchlist.keyOf(m)) == true
                        IconBtn(if (on) Lu.BookmarkOn else Lu.Bookmark, stringResource(listRes(server, if (on) R.string.watchlist_remove else R.string.watchlist_add)),
                            { scope.launch { runCatching { app.watchlist.toggle(m) } } }, size = 40.dp, tint = if (on) P.Accent else P.Dim)
                    }
                }
            }
            val eps = season?.let { show.of(it) }.orEmpty()
            itemsIndexed(eps, key = { _, e -> e.id }) { _, e ->
                EpisodeRow(e, current = (e.resumeMs ?: 0) > 0 && e.id == show.next?.id, onPlay = { playItem(ctx, e) }, onOpen = { nav.push(Screen.Detail(e.id)) }, onMore = { menu = e }, onHere = { here = e })
            }
            if (m.cast.isNotEmpty()) item(key = "cast") { RowHead(stringResource(R.string.cast), Modifier.padding(top = 20.dp, bottom = 6.dp)); Cast(m.cast) }
            similar?.getOrNull()?.takeIf { it.isNotEmpty() }?.let { like ->
                item(key = "similar") { RowHead(stringResource(R.string.similar), Modifier.padding(top = 20.dp, bottom = 6.dp)); Posters(like, { menu = it }) }
            }
        }
        show?.next?.let { e ->
            Dock {
                // An episode of a season not on screen is named in full
                val text = if (e.parentId != season?.id && show.seasons.size > 1) episodeText(e)
                    else stringResource(if ((e.resumeMs ?: 0) > 0) R.string.m_resume_episode else R.string.m_play_episode, e.index ?: 0)
                MainBtn(text, { playItem(ctx, e) }, Modifier.weight(1f), Lu.Play)
                val off = rememberOffline()
                val rules by off.store.shows.collectAsState()
                val on = remember(rules) { off.show(id)?.on == true }
                Box(Modifier.size(52.dp).background(P.Hi, RoundedCornerShape(14.dp)).tap(RoundedCornerShape(14.dp)) { keep = true }, contentAlignment = Alignment.Center) {
                    Ico(if (on) Lu.Phone else Lu.Download, 22.dp, if (on) P.Accent else P.Text, desc = stringResource(R.string.m_dl_get))
                }
            }
        }
        HeroBar { menu = m }
    }
    menu?.let { ItemSheet(it, { menu = null }) { reload++ } }
    if (keep && m != null) KeepSheet(m, season) { keep = false }
    here?.let { HereSheet(it) { here = null } }
}

/** The picture plays it, the rest opens its page. [here]: whether it is on the phone; [more]: said there too; [onHere]: a button to download it, which opens this when it is here or on its way. */
@Composable
fun EpisodeRow(e: Item, current: Boolean, onPlay: () -> Unit, onOpen: () -> Unit, onMore: (() -> Unit)?, label: String? = null,
               here: Here = hereOf(e.id), more: String? = null, onHere: (() -> Unit)? = null) =
    Row(Modifier.fillMaxWidth().background(if (current) P.Accent.copy(alpha = 0.10f) else Color.Transparent).tap(onLong = onMore, onClick = onOpen)
        .padding(start = 16.dp, top = 9.dp, bottom = 9.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(142.dp, 80.dp).tap(RoundedCornerShape(10.dp), onMore, onClick = onPlay)) {
            ServerImage(e.thumb ?: e.backdropPath, 426, 240, Modifier.fillMaxSize())
            if (e.isWatched) Seen()
            Watched(e.progress)
        }
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 4.dp)) {
            val n = label ?: stringResource(R.string.episode_full, e.index ?: 0)
            Txt(if (current) "$n · ${stringResource(R.string.m_in_progress)}" else n, 12.5f, 600, if (current) P.Accent else P.Dim, lines = 1, modifier = Modifier.fillMaxWidth())
            Txt(e.title, 16f, 600, lines = 1, content = true, modifier = Modifier.padding(top = 1.dp, bottom = 2.dp).fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                val state = if (here == Here.Yes) null else hereText(here)
                if (here != Here.No && onHere == null) Ico(hereIcon(here), 13.dp, if (here == Here.Failed) P.Bad else P.Accent, desc = hereText(here))
                val length = if (here == Here.Failed || state != null && more != null) null else leftText(e) ?: e.durationMs?.let { lengthText(it) }
                Txt(listOfNotNull(state, length, more).joinToString(" · "), 13f,
                    color = if (here == Here.Failed) P.Bad else P.Dim, lines = if (more != null) 2 else 1, line = 1.25f, modifier = Modifier.weight(1f))
            }
        }
        if (onMore != null && onHere != null) Column {
            IconBtn(Lu.More, stringResource(R.string.m_more), onMore, tint = P.Dim, size = 40.dp, iconSize = 20.dp)
            HereButton(e, here, onHere)
        }
        else if (onMore != null) IconBtn(Lu.More, stringResource(R.string.m_more), onMore, tint = P.Dim, iconSize = 20.dp)
        else Spacer(Modifier.width(10.dp))
    }
