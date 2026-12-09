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
import app.playlon.core.Filter
import app.playlon.core.SortBy
import app.playlon.core.Item
import app.playlon.core.ItemType
import app.playlon.ui.*
import app.playlon.visibleSections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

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
    // One loop per library/sort/filter: wait until more is needed, fetch a page, repeat.
    // (Keying the effect on a "loading" flag cancelled the request it had just started.)
    LaunchedEffect(section.id, reload, sort, filter) {
        while (true) {
            snapshotFlow { needMore }.first { it }
            val page = try {
                server.browse(section, items.size, PAGE, sort, filterOf(filter))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failed next page keeps what is already shown
                if (items.isEmpty()) error = e
                break
            }
            items.addAll(page.items)
            total = page.total
            if (page.items.isEmpty() || items.size >= total) break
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
            DropPill(stringResource(R.string.filter_label, filterLabel), { picker = "filter" })
            DropPill(stringResource(R.string.sort_label, stringResource(sorts.firstOrNull { it.first == sort }?.second ?: sorts[0].second)), { picker = "sort" })
        }
        when {
            err != null -> ErrorView(err) { error = null; reload++ }
            total == 0 -> Centered { Text(stringResource(R.string.empty_library), style = Type.Body) }
            items.isEmpty() -> LoadingView()
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(6),
                state = grid,
                contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 12.dp, bottom = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(26.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                itemsIndexed(items, key = { _, m -> m.id }) { _, m ->
                    PosterCard(m, { openItem(nav, m) }, { menuFor = m }, width = 120.dp)
                }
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
