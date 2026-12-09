package app.playlon.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.playlon.LocalContextApp
import app.playlon.R
import app.playlon.core.Library
import app.playlon.core.LibraryType
import app.playlon.player.PlayerActivity
import app.playlon.core.Filter
import app.playlon.core.SortBy
import app.playlon.core.Item
import app.playlon.core.ItemType
import app.playlon.ui.*
import app.playlon.visibleSections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester

private const val PAGE = 50

private val MovieSorts = listOf(
    SortBy.Title to R.string.sort_title, SortBy.Added to R.string.sort_added,
    SortBy.Released to R.string.sort_release, SortBy.Year to R.string.sort_year,
    SortBy.Rating to R.string.sort_rating, SortBy.LastViewed to R.string.sort_viewed,
    SortBy.Duration to R.string.sort_duration,
)
private val ShowSorts = listOf(
    SortBy.Title to R.string.sort_title, SortBy.EpisodeAdded to R.string.sort_episode_added,
    SortBy.Added to R.string.sort_added, SortBy.Released to R.string.sort_release,
    SortBy.Year to R.string.sort_year, SortBy.Rating to R.string.sort_rating,
    SortBy.LastViewed to R.string.sort_viewed,
)

/** Saved filter: "all" | "unwatched" | "inprogress" | "genre:<id>:<title>". */
private fun filterOf(f: String): Filter = when {
    f == "unwatched" -> Filter.Unwatched
    f == "inprogress" -> Filter.InProgress
    f.startsWith("genre:") -> Filter.Genre(f.split(':')[1])
    else -> Filter.All
}

/** Letters down the side; OK jumps to the first title with that letter. */
@Composable
private fun LetterBar(letters: List<Pair<String, Int>>, onJump: (Int) -> Unit) {
    val starts = remember(letters) { letters.runningFold(0) { acc, l -> acc + l.second } }
    LazyColumn(Modifier.fillMaxHeight().width(44.dp).padding(end = 12.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(1.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        items(letters.size) { i ->
            androidx.tv.material3.Surface(
                onClick = { onJump(starts[i]) },
                modifier = Modifier.size(30.dp, 26.dp),
                shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(androidx.compose.foundation.shape.RoundedCornerShape(5.dp)),
                colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
                    containerColor = androidx.compose.ui.graphics.Color.Transparent, focusedContainerColor = Pal.Accent,
                    contentColor = Pal.TextDim, focusedContentColor = Pal.OnAccent,
                ),
                scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1.1f),
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(letters[i].first, style = Type.Small.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium,
                        color = androidx.compose.ui.graphics.Color.Unspecified))
                }
            }
        }
    }
}

@Composable
fun LibraryScreen(section: Library) {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val server = app.requireServer()
    val isShow = section.type == LibraryType.Shows
    val sorts = if (isShow) ShowSorts else MovieSorts
    // Saved by enum name; older Plex sort keys fall back to the default
    var sort by remember(section.id) {
        mutableStateOf(app.prefs.libSort(section.id, sorts[0].first.name).let { n -> sorts.firstOrNull { it.first.name == n }?.first ?: sorts[0].first })
    }
    var filter by remember(section.id) { mutableStateOf(app.prefs.libFilter(section.id)) }
    var reload by remember { mutableIntStateOf(0) }
    val items = remember(section.id, reload, sort, filter) { mutableStateListOf<Item>() }
    var total by remember(section.id, reload, sort, filter) { mutableIntStateOf(-1) }
    var error by remember(section.id, sort, filter) { mutableStateOf<Throwable?>(null) }
    // New state per sort/filter starts at the top. (scrollToItem before the grid's first
    // layout suspends forever: the grid only appears once items arrive.)
    val grid = remember(section.id, sort, filter) { LazyGridState() }
    val genres by load(section.id) { server.genres(section) }
    var menuFor by remember { mutableStateOf<Item?>(null) }
    var picker by remember { mutableStateOf<String?>(null) } // "sort" | "filter"

    // Load the next page when the user gets near the end
    val needMore by remember(section.id, reload, sort, filter) {
        derivedStateOf {
            val last = grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total < 0 || (items.size < total && last >= items.size - 20)
        }
    }
    // Pages are added by the scroll loop and by a letter jump: one at a time
    val pageLock = remember(section.id, reload, sort, filter) { Mutex() }
    /** Fetches the next page; false at the end or on failure. */
    suspend fun nextPage(): Boolean = pageLock.withLock {
        if (total >= 0 && items.size >= total) return false
        val page = try {
            server.browse(section, items.size, PAGE, sort, filterOf(filter))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A failed next page keeps what is already shown
            if (items.isEmpty()) error = e
            return false
        }
        items.addAll(page.items)
        total = page.total
        page.items.isNotEmpty() && items.size < total
    }
    // One loop per library/sort/filter: wait until more is needed, fetch a page, repeat.
    // (Keying the effect on a "loading" flag cancelled the request it had just started.)
    LaunchedEffect(section.id, reload, sort, filter) {
        while (true) {
            snapshotFlow { needMore }.first { it }
            if (!nextPage()) break
        }
    }
    // Letter bar, for title order only
    val letters by load(section.id, reload, sort, filter) {
        if (sort == SortBy.Title) server.letters(section, filterOf(filter)) else emptyList()
    }
    var jumpTarget by remember(section.id, sort, filter) { mutableIntStateOf(-1) }
    var jumps by remember { mutableIntStateOf(0) }
    val jumpFocus = remember { FocusRequester() }
    // After the card is placed
    LaunchedEffect(jumps) { if (jumps > 0) { kotlinx.coroutines.delay(60); runCatching { jumpFocus.requestFocus() } } }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    fun jumpTo(index: Int) {
        scope.launch {
            while (items.size <= index && nextPage()) { /* load up to the letter */ }
            val i = index.coerceAtMost(items.lastIndex)
            if (i < 0) return@launch
            grid.scrollToItem(i)
            jumpTarget = i; jumps++
        }
    }

    val filterOptions = buildList {
        add("all" to stringResource(R.string.filter_all))
        add("unwatched" to stringResource(R.string.filter_unwatched))
        if (!isShow) add("inprogress" to stringResource(R.string.filter_in_progress))
        genres?.getOrNull().orEmpty().forEach { g -> add("genre:${g.id}:${g.name}" to g.name) }
    }
    val filterLabel = filterOptions.firstOrNull { it.first == filter }?.second
        ?: filter.split(':', limit = 3).getOrNull(2) ?: stringResource(R.string.filter_all)

    val err = error
    Column(Modifier.fillMaxSize()) {
        PageHeader(section.title, total)
        Row(Modifier.fillMaxWidth().padding(start = 48.dp, end = 48.dp, top = 2.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Spacer(Modifier.weight(1f))
            // Movies in random order, within the current filter
            if (section.type == LibraryType.Movies && total > 0) DropPill(stringResource(R.string.shuffle), {
                scope.launch {
                    runCatching { server.browse(section, 0, total.coerceAtMost(2000), sort, filterOf(filter)).items }
                        .getOrNull()?.let { all -> PlayerActivity.shuffle(ctx, all.shuffled().map { it.id }) }
                }
            }, icon = Ic.Shuffle)
            DropPill(stringResource(R.string.filter_label, filterLabel), { picker = "filter" })
            DropPill(stringResource(R.string.sort_label, stringResource(sorts.firstOrNull { it.first == sort }?.second ?: sorts[0].second)), { picker = "sort" })
        }
        when {
            err != null -> ErrorView(err) { error = null; reload++ }
            total == 0 -> Centered { Text(stringResource(R.string.empty_library), style = Type.Body) }
            items.isEmpty() -> LoadingView()
            else -> Row(Modifier.fillMaxSize()) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(6),
                    state = grid,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(start = 48.dp, end = 24.dp, top = 12.dp, bottom = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(26.dp),
                    verticalArrangement = Arrangement.spacedBy(22.dp),
                ) {
                    itemsIndexed(items, key = { _, m -> m.id }) { i, m ->
                        // The same call for every card: switching it away would drop the focus just given
                        PosterCard(m, { openItem(nav, m) }, { menuFor = m }, width = 120.dp,
                            focusRequester = if (i == jumpTarget) jumpFocus else null)
                    }
                }
                letters?.getOrNull()?.takeIf { it.size > 1 }?.let { ls -> LetterBar(ls, ::jumpTo) }
            }
        }
    }
    when (picker) {
        "sort" -> ChoiceDialog(stringResource(R.string.sort), sorts.map { it.first to stringResource(it.second) }, sort,
            onPick = { sort = it; app.prefs.setLibSort(section.id, it.name) }, onDismiss = { picker = null })
        "filter" -> ChoiceDialog(stringResource(R.string.filter), filterOptions, filter,
            onPick = { filter = it; app.prefs.setLibFilter(section.id, it) }, onDismiss = { picker = null })
    }
    menuFor?.let { ContextMenu(it, onDismiss = { menuFor = null }, onChanged = { reload++ }) }
}
