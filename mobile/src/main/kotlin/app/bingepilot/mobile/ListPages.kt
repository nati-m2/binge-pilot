package app.bingepilot.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Filter
import app.bingepilot.core.Item
import app.bingepilot.core.SortBy
import app.bingepilot.core.Tag
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.Screen
import app.bingepilot.ui.listRes
import app.bingepilot.ui.screens.openItem
import app.bingepilot.visibleSections
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** The Watchlist (Jellyfin: favorites). What the server doesn't have is dimmed. */
@Composable
fun WatchlistPage() {
    val app = LocalContextApp()
    val nav = LocalNav.current
    var reload by remember { mutableIntStateOf(0) }
    val tick = backTick()
    val state by keptLoad("list", reload, tick) { app.watchlist.load() }
    var menu by remember { mutableStateOf<Item?>(null) }
    var away by remember { mutableStateOf<Item?>(null) }
    val grid = rememberLazyGridState()
    val top = LocalToTop.current
    LaunchedEffect(top) { if (top > 0) grid.animateScrollToItem(0) }
    // Taken off the list on its own page: off this one at once
    val keys = app.watchlist.keys.value
    val list = state?.getOrNull()?.filter { keys == null || it.remote.id in keys }
    Column(Modifier.fillMaxSize().padding(top = topBar() + 8.dp)) {
        Row(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(stringResource(listRes(app.server, R.string.watchlist)), 26f, 800, lines = 1, modifier = Modifier.weight(1f))
            if (list != null && list.isNotEmpty()) Txt("${list.size}", 14f, color = P.Dim)
        }
        when {
            state?.isFailure == true -> Problem(state!!.exceptionOrNull()!!, Modifier.fillMaxSize()) { reload++ }
            list == null -> Waiting()
            list.isEmpty() -> Note(stringResource(listRes(app.server, R.string.watchlist_empty)))
            else -> {
                val cols = maxOf(3, ((screenWidth() - 32.dp) / 125.dp).toInt())
                val w = (screenWidth() - 32.dp - 12.dp * (cols - 1)) / cols
                LazyVerticalGrid(GridCells.Fixed(cols), state = grid, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    items(list, key = { it.remote.id }) { x ->
                        val m = x.local
                        if (m != null) Poster(m, w, { openItem(nav, m) }, { menu = m })
                        else Poster(x.remote, w, { away = x.remote }, { away = x.remote }, under = stringResource(R.string.not_in_library), dim = true)
                    }
                }
            }
        }
    }
    menu?.let { ItemSheet(it, { menu = null }) { reload++ } }
    away?.let { NotHereSheet(it, { away = null }) { reload++ } }
}

/** An actor, and what they appear in, a row per library. */
@Composable
fun PersonPage(p: Screen.Person) {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val server = app.requireServer()
    var reload by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf<Item?>(null) }
    val state by keptLoad("rows", reload, backTick()) {
        val got = coroutineScope {
            app.visibleSections(server.libraries()).map { l ->
                async { l to runCatching { server.browse(l, 0, 100, SortBy.Year, Filter.Person(p.id)).items } }
            }.awaitAll()
        }
        // No library answered: the server, not "nothing with them"
        if (got.isNotEmpty() && got.all { it.second.isFailure }) throw got.first().second.exceptionOrNull()!!
        got.map { it.first to it.second.getOrDefault(emptyList()) }.filter { it.second.isNotEmpty() }
    }
    val r = state
    if (r?.isFailure == true) { Problem(r.exceptionOrNull()!!, Modifier.fillMaxSize(), back = true) { reload++ }; return }
    val rows = r?.getOrNull()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = topBar() + 52.dp, bottom = 24.dp + bottomBar())) {
            item {
                Column(Modifier.fillMaxWidth().padding(bottom = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Face(Tag(p.id, p.name, thumb = p.thumb), 112.dp)
                    Txt(p.name, 24f, 800, modifier = Modifier.padding(top = 14.dp, start = 24.dp, end = 24.dp), align = androidx.compose.ui.text.style.TextAlign.Center, content = true)
                    val n = rows?.sumOf { it.second.size }
                    if (n != null && n > 0) Txt(if (n == 1) stringResource(R.string.m_titles_one) else stringResource(R.string.titles_count, n), 14f, color = P.Dim)
                }
            }
            if (rows == null) item { Waiting(Modifier.fillMaxWidth().height(260.dp)) }
            else if (rows.isEmpty()) item { Note(stringResource(R.string.person_none), Modifier.fillMaxWidth().height(260.dp)) }
            else items(rows, key = { it.first.id }) { (lib, list) ->
                Head(lib.title, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp), content = true)
                Posters(list, { menu = it })
                Spacer(Modifier.height(10.dp))
            }
        }
        IconBtn(Lu.Back, stringResource(R.string.back), { nav.pop() }, Modifier.align(Alignment.TopStart).padding(top = topBar() + 6.dp, start = 12.dp), glass = true)
    }
    menu?.let { ItemSheet(it, { menu = null }) { reload++ } }
}
