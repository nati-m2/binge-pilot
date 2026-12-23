package app.bingepilot.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.Library
import app.bingepilot.core.LibraryType
import app.bingepilot.core.MediaServer
import app.bingepilot.core.SortBy
import app.bingepilot.core.Tag
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.Spinner
import app.bingepilot.ui.screens.MovieSorts
import app.bingepilot.ui.screens.ShowSorts
import app.bingepilot.ui.screens.filterOf
import app.bingepilot.ui.screens.openItem
import app.bingepilot.visibleSections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private const val PAGE = 60

/**
 * One library's titles under a sort and a filter. All its places exist from the first answer; a page of titles is
 * fetched when it comes into view, so a jump to a letter doesn't wait for everything before it.
 */
private class Shelf(val lib: Library, private val server: MediaServer, sort: SortBy, filter: String) {
    var sort by mutableStateOf(sort)
    var filter by mutableStateOf(filter)
    val slots = mutableStateListOf<Item?>()
    var total by mutableIntStateOf(-1)
    var error by mutableStateOf<Throwable?>(null)
    var letters by mutableStateOf<List<Pair<String, Int>>>(emptyList())
    var genres by mutableStateOf<List<Tag>>(emptyList())
    var grid by mutableStateOf(LazyGridState())
    private val asked = HashSet<Int>()
    /** Goes up with each fresh start; an answer from before it is dropped. */
    private var round = 0

    fun restart() {
        round++; asked.clear(); slots.clear(); total = -1; error = null; letters = emptyList(); grid = LazyGridState()
    }

    suspend fun page(n: Int, again: Boolean = false) {
        if (!asked.add(n) && !again) return
        val r = round
        try {
            val got = server.browse(lib, n * PAGE, PAGE, sort, filterOf(filter))
            if (r != round) return
            if (got.total != total) {
                while (slots.size > got.total) slots.removeAt(slots.lastIndex)
                while (slots.size < got.total) slots.add(null)
                total = got.total
            }
            got.items.forEachIndexed { i, m -> val at = n * PAGE + i; if (at < slots.size && slots[at] != m) slots[at] = m }
            error = null
        } catch (e: CancellationException) {
            if (r == round) asked.remove(n)
            throw e
        } catch (e: Exception) {
            // What is already shown stays; the page is asked for again when next in view
            if (r == round) { asked.remove(n); if (total < 0) error = e }
        }
    }

    suspend fun loadLetters() {
        val r = round
        val got = if (sort != SortBy.Title) emptyList() else runCatching { server.letters(lib, filterOf(filter)) }.getOrNull() ?: return
        if (r == round) letters = got
    }

    /** The pages in view, and one screen ahead. */
    fun inView(): List<Int> {
        if (total < 0) return listOf(0)
        val seen = grid.layoutInfo.visibleItemsInfo
        val first = seen.firstOrNull()?.index ?: 0
        val last = seen.lastOrNull()?.index ?: 0
        return ((first - 6).coerceAtLeast(0) / PAGE..((last + 24).coerceAtMost(total - 1).coerceAtLeast(0) / PAGE)).toList()
    }
}

/** The libraries as titles to switch between, and the open one's posters. [section] is [AnyLibrary] from the tab. */
@OptIn(FlowPreview::class)
@Composable
fun LibraryPage(section: Library) {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val server = app.requireServer()
    val memo = rememberMemo()
    var retry by remember { mutableIntStateOf(0) }
    val libs by keptLoad("libs", retry) { app.visibleSections(server.libraries()) }
    var chosen by kept("chosen") { mutableStateOf(section.takeIf { it != AnyLibrary }?.id ?: memo.lastLibrary) }
    val shelves = kept("shelves") { HashMap<String, Shelf>() }
    val l = libs
    if (l?.isFailure == true) { Problem(l.exceptionOrNull()!!, Modifier.fillMaxSize()) { retry++ }; return }
    val list = l?.getOrNull() ?: run { Waiting(); return }
    // A library reached from a title may be one that is hidden from Home
    val shown = if (section != AnyLibrary && list.none { it.id == section.id }) list + section else list
    val lib = shown.firstOrNull { it.id == chosen } ?: shown.firstOrNull()
    if (lib == null) { Note(stringResource(R.string.empty_library)); return }

    val sorts = if (lib.type == LibraryType.Shows) ShowSorts else MovieSorts
    val shelf = remember(lib.id) {
        shelves.getOrPut(lib.id) {
            val s = app.prefs.libSort(lib.id, sorts[0].first.name)
            Shelf(lib, server, sorts.firstOrNull { it.first.name == s }?.first ?: sorts[0].first, app.prefs.libFilter(lib.id))
        }
    }
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf<Item?>(null) }
    var picker by remember { mutableStateOf<String?>(null) }
    var again by remember { mutableIntStateOf(0) }
    val tick = backTick()
    val top = LocalToTop.current
    LaunchedEffect(top) { if (top > 0) shelf.grid.animateScrollToItem(0) }
    LaunchedEffect(shelf) { if (shelf.genres.isEmpty()) shelf.genres = runCatching { server.genres(lib) }.getOrDefault(emptyList()) }
    LaunchedEffect(shelf, shelf.sort, shelf.filter) {
        launch { shelf.loadLetters() }
        // Requests go on while scrolling: each page is asked for once
        snapshotFlow { shelf.inView() }.distinctUntilChanged().debounce { if (shelf.total < 0) 0L else 80L }
            .collect { pages -> pages.forEach { launch { shelf.page(it) } } }
    }
    // Back from a title: its marks may have changed
    val firstShow = remember(shelf) { booleanArrayOf(shelf.total < 0) }
    LaunchedEffect(shelf, tick, again) {
        if (firstShow[0]) { firstShow[0] = false; return@LaunchedEffect }
        shelf.inView().forEach { shelf.page(it, again = true) }
    }

    fun open(id: String) { chosen = id; if (section == AnyLibrary) memo.lastLibrary = id }
    fun change(sort: SortBy = shelf.sort, filter: String = shelf.filter) {
        if (sort == shelf.sort && filter == shelf.filter) return
        shelf.sort = sort; shelf.filter = filter
        app.prefs.setLibSort(lib.id, sort.name); app.prefs.setLibFilter(lib.id, filter)
        shelf.restart()
    }
    val filters = buildList {
        add("all" to stringResource(R.string.filter_all))
        add("unwatched" to stringResource(R.string.filter_unwatched))
        if (lib.type != LibraryType.Shows) add("inprogress" to stringResource(R.string.filter_in_progress))
        shelf.genres.forEach { g -> add("genre:${g.id}:${g.name}" to g.name) }
    }
    val filterName = filters.firstOrNull { it.first == shelf.filter }?.second ?: shelf.filter.split(':', limit = 3).getOrNull(2) ?: filters[0].second
    val sortName = stringResource(sorts.firstOrNull { it.first == shelf.sort }?.second ?: sorts[0].second)

    Column(Modifier.fillMaxSize().padding(top = topBar() + 8.dp)) {
        Row(Modifier.fillMaxWidth().height(44.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            shown.forEach { x ->
                val on = x.id == lib.id
                Txt(x.title, if (on) 26f else 20f, if (on) 800 else 600, if (on) P.Text else P.Dim, lines = 1, content = true,
                    modifier = Modifier.tap(RoundedCornerShape(8.dp), role = Role.Tab) { open(x.id) })
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(stringResource(R.string.filter_label, filterName), { picker = "filter" }, Modifier.weight(1f, fill = false), arrow = true)
                Pill(stringResource(R.string.sort_label, sortName), { picker = "sort" }, Modifier.weight(1f, fill = false), arrow = true)
            }
            if (shelf.total >= 0) Txt("${shelf.total}", 14f, color = P.Dim, modifier = Modifier.padding(start = 10.dp))
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val err = shelf.error
            when {
                err != null && shelf.total < 0 -> Problem(err, Modifier.fillMaxSize()) { shelf.restart(); scope.launch { shelf.loadLetters() }; scope.launch { shelf.page(0) } }
                shelf.total < 0 -> Waiting()
                shelf.total == 0 -> Note(stringResource(R.string.empty_library))
                else -> {
                    val rail = shelf.letters.size > 1
                    val end = if (rail) 36.dp else 16.dp
                    val cols = maxOf(3, ((screenWidth() - 16.dp - end) / 125.dp).toInt())
                    val w: Dp = (screenWidth() - 16.dp - end - 12.dp * (cols - 1)) / cols
                    LazyVerticalGrid(GridCells.Fixed(cols), state = shelf.grid, modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = end, top = 10.dp, bottom = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        items(shelf.slots.size) { i ->
                            val m = shelf.slots.getOrNull(i)
                            if (m != null) Poster(m, w, { openItem(nav, m) }, { menu = m })
                            else Column(Modifier.width(w)) {
                                Box(Modifier.size(w, w * 1.5f).background(P.Surface, RoundedCornerShape(10.dp)))
                                Under(" ", " ")
                            }
                        }
                    }
                    if (rail) Letters(shelf.letters, shelf.grid) { i -> scope.launch { shelf.grid.scrollToItem(i) } }
                }
            }
        }
    }
    when (picker) {
        "sort" -> PickSheet(stringResource(R.string.sort), sorts.map { it.first to stringResource(it.second) }, shelf.sort, { picker = null }) { change(sort = it) }
        "filter" -> PickSheet(stringResource(R.string.filter), filters, shelf.filter, { picker = null }) { change(filter = it) }
    }
    menu?.let { ItemSheet(it, { menu = null }) { again++ } }
}

/** First letters down the side: a finger on them moves the list, with the letter shown big beside it. */
@Composable
private fun BoxScope.Letters(letters: List<Pair<String, Int>>, grid: LazyGridState, onJump: (Int) -> Unit) {
    val starts = remember(letters) { letters.runningFold(0) { a, l -> a + l.second } }
    var held by remember { mutableIntStateOf(-1) }
    val buzz = LocalHapticFeedback.current
    val here by remember(letters, grid) { derivedStateOf { starts.indexOfLast { it <= grid.firstVisibleItemIndex }.coerceIn(0, letters.lastIndex) } }
    val current = if (held >= 0) held else here
    BoxWithConstraints(Modifier.align(Alignment.TopEnd).fillMaxHeight().padding(top = 16.dp, bottom = 12.dp, end = 4.dp)) {
        val step = minOf(52.dp, maxHeight / letters.size)
        // Too many for the height: every second (third...) one is written, a finger still reaches them all
        val every = kotlin.math.ceil(16.dp / step).toInt().coerceAtLeast(1)
        Column(Modifier.width(26.dp).pointerInput(letters) {
            val h = step.toPx()
            fun at(y: Float) { val i = (y / h).toInt().coerceIn(0, letters.lastIndex)
                if (i != held) { held = i; buzz.performHapticFeedback(HapticFeedbackType.TextHandleMove); onJump(starts[i]) } }
            awaitEachGesture {
                val down = awaitFirstDown(); down.consume(); at(down.position.y)
                while (true) {
                    val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!c.pressed) { c.consume(); break }
                    if (c.positionChange() != androidx.compose.ui.geometry.Offset.Zero) { c.consume(); at(c.position.y) }
                }
                held = -1
            }
        }) {
            letters.forEachIndexed { i, (c, _) ->
                Box(Modifier.size(26.dp, step), contentAlignment = Alignment.Center) {
                    if (i == current) Txt(c, 16f, 800, P.Accent, lines = 1, line = 1f)
                    else if (i % every == 0 && (every == 1 || kotlin.math.abs(i - current) >= every)) Txt(c, 13f, 600, P.Dim, lines = 1, line = 1f)
                }
            }
        }
        if (held >= 0) {
            // A drop with its tip towards the finger
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            Box(Modifier.offset(x = (-40).dp, y = (step * held + step / 2 - 38.dp).coerceIn(0.dp, maxHeight - 76.dp)).size(76.dp)
                .rotate(if (rtl) 45f else -45f)
                .shadow(14.dp, androidx.compose.foundation.shape.AbsoluteRoundedCornerShape(38.dp, 38.dp, if (rtl) 38.dp else 0.dp, if (rtl) 0.dp else 38.dp))
                .background(P.Accent, androidx.compose.foundation.shape.AbsoluteRoundedCornerShape(38.dp, 38.dp, if (rtl) 38.dp else 0.dp, if (rtl) 0.dp else 38.dp)),
                contentAlignment = Alignment.Center) {
                Box(Modifier.rotate(if (rtl) -45f else 45f)) { Txt(letters[held].first, 36f, 800, P.OnAccent, lines = 1, line = 1f) }
            }
        }
    }
}

@Composable
fun Waiting(modifier: Modifier = Modifier.fillMaxSize()) = Box(modifier, contentAlignment = Alignment.Center) { Spinner() }

@Composable
fun Note(text: String, modifier: Modifier = Modifier.fillMaxSize()) = Box(modifier.padding(36.dp), contentAlignment = Alignment.Center) {
    Txt(text, 16f, color = P.Dim, align = TextAlign.Center, line = 1.5f)
}
