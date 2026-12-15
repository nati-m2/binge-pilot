package app.bingepilot.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.bingepilot.AppContainer
import app.bingepilot.LocalContextApp
import app.bingepilot.chosenLibraries
import app.bingepilot.saveLibraries
import app.bingepilot.R
import app.bingepilot.core.Library
import app.bingepilot.core.LibraryType
import androidx.compose.ui.input.key.*
import app.bingepilot.orderedSections
import app.bingepilot.visibleEntries
import app.bingepilot.watchlistEntry
import app.bingepilot.ui.*

/**
 * The libraries of the profile watching: which show and in what order. Shared by the first-run wizard
 * ([LibrariesScreen]) and Settings > Libraries ([libraryItems], saved as it changes).
 */
class LibraryEdit {
    /** Every entry (libraries and the Watchlist) in display order. */
    val order = mutableStateListOf<Library>()
    val chosen = mutableStateListOf<String>()
    /** Key of the entry picked up for moving; ↑/↓ move it, OK or Back drops it. */
    var moving by mutableStateOf<String?>(null)
    /** Null while loading. */
    var result by mutableStateOf<Result<Unit>?>(null)

    /** Set when hiding the last shown entry was refused; the hint says why. */
    var refused by mutableStateOf(false)

    /** At least one entry stays shown. */
    fun toggle(id: String) {
        refused = id in chosen && chosen.size == 1
        if (id !in chosen) chosen.add(id) else if (!refused) chosen.remove(id)
    }
}

@Composable
fun rememberLibraryEdit(reload: Int = 0, active: Boolean = true): LibraryEdit {
    val app = LocalContextApp()
    val watchlistTitle = stringResource(listRes(LocalServer.current, R.string.watchlist))
    val ed = remember { LibraryEdit() }
    LaunchedEffect(reload, active) {
        if (!active || ed.result?.isSuccess == true && reload == 0) return@LaunchedEffect
        ed.result = try {
            app.ensureProfile() // the profile's id names where its choices are kept
            val server = app.requireServer()
            val all = server.libraries() + listOfNotNull(server.personalList?.let { watchlistEntry(watchlistTitle) })
            ed.order.clear(); ed.order.addAll(app.orderedSections(all))
            // Saved choice (same rule as Home), or at first everything
            ed.chosen.clear(); ed.chosen.addAll(if (app.chosenLibraries() != null) app.visibleEntries(all).map { it.id } else all.map { it.id })
            Result.success(Unit)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { Result.failure(e) }
    }
    return ed
}

fun AppContainer.save(ed: LibraryEdit) {
    if (ed.chosen.isNotEmpty()) saveLibraries(ed.order.map { it.id }, ed.chosen.toSet())
}

/** The entries as rows of a lazy list: a toggle and a grip to move it. [onChange] after a toggle or a move. */
fun LazyListScope.libraryItems(ed: LibraryEdit, first: FocusRequester?, fill: Boolean, onChange: () -> Unit) {
    itemsIndexed(ed.order, key = { _, d -> "lib:${d.id}" }) { i, d ->
        val lifted = ed.moving == d.id
        Row(Modifier.animateItem(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LibraryToggle(d, d.id in ed.chosen, lifted, onClick = { ed.toggle(d.id); onChange() },
                modifier = (if (fill) Modifier.weight(1f) else Modifier.width(560.dp))
                    .then(if (i == 0 && first != null) Modifier.focusRequester(first) else Modifier))
            RoundButton(Ic.Grip, { ed.moving = if (lifted) null else d.id; if (lifted) onChange() }, active = lifted,
                modifier = Modifier.onPreviewKeyEvent { e -> moveKeys(e, lifted, d, ed.order) { ed.moving = null; onChange() } })
        }
    }
}

/** First run, after a new connection: which libraries this profile sees. Later: Settings > Libraries. */
@Composable
fun LibrariesScreen(firstRun: Boolean) {
    val app = LocalContextApp()
    val nav = LocalNav.current
    var reload by remember { mutableIntStateOf(0) }
    val ed = rememberLibraryEdit(reload)
    val r = ed.result
    when {
        r == null -> LoadingView()
        r.isFailure -> ErrorView(r.exceptionOrNull()!!) { reload++ }
        else -> {
            val first = remember { FocusRequester() }
            Column(Modifier.fillMaxSize().padding(horizontal = 96.dp, vertical = 56.dp)) {
                Text(stringResource(R.string.libraries_title), style = Type.H1)
                Spacer(Modifier.height(8.dp))
                LibraryHint(ed)
                Spacer(Modifier.height(28.dp))
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    libraryItems(ed, first, fill = false) {}
                }
                Spacer(Modifier.height(20.dp))
                PillButton(stringResource(if (firstRun) R.string.libraries_continue else R.string.save), {
                    app.save(ed)
                    nav.replaceAll(Screen.Home) // tabs and rows change either way
                })
            }
            LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        }
    }
}

@Composable
fun LibraryHint(ed: LibraryEdit) = when {
    ed.refused -> Text(stringResource(R.string.libraries_pick_one), style = Type.Meta.copy(color = Pal.Danger))
    else -> Text(stringResource(if (ed.moving != null) R.string.libraries_moving else R.string.libraries_hint),
        style = Type.Meta.copy(color = if (ed.moving != null) Pal.Accent else Pal.TextDim))
}

/** While an entry is lifted: ↑/↓ move it, ←/→ are blocked, Back drops it (on key up, so the screen stays). */
private fun moveKeys(e: KeyEvent, lifted: Boolean, d: Library, order: MutableList<Library>, drop: () -> Unit): Boolean {
    if (!lifted) return false
    val down = e.type == KeyEventType.KeyDown
    return when (e.key) {
        Key.DirectionUp, Key.DirectionDown -> {
            if (down) {
                val i = order.indexOf(d)
                val j = if (e.key == Key.DirectionUp) i - 1 else i + 1
                if (i >= 0 && j in order.indices) order.add(j, order.removeAt(i))
            }
            true
        }
        Key.DirectionLeft, Key.DirectionRight -> true
        Key.Back -> { if (!down) drop(); true }
        else -> false
    }
}

@Composable
private fun LibraryToggle(d: Library, checked: Boolean, lifted: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (lifted) Pal.SurfaceHi else Pal.Surface,
            focusedContainerColor = Pal.SurfaceHi,
            contentColor = Pal.Text,
            focusedContentColor = Pal.Text,
        ),
        border = ClickableSurfaceDefaults.border(
            border = if (lifted) androidx.tv.material3.Border(androidx.compose.foundation.BorderStroke(2.dp, Pal.Accent))
                     else androidx.tv.material3.Border.None,
            focusedBorder = androidx.tv.material3.Border(androidx.compose.foundation.BorderStroke(2.dp, Pal.Accent)),
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
    ) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(22.dp)
                    .background(if (checked) Pal.Accent else Color.Transparent, RoundedCornerShape(5.dp))
                    .border(2.dp, if (checked) Pal.Accent else Pal.TextDim, RoundedCornerShape(5.dp)),
                contentAlignment = Alignment.Center,
            ) { if (checked) Text("✓", style = Type.Meta.copy(color = Pal.OnAccent)) }
            Spacer(Modifier.width(16.dp))
            // Wrap-width text in a start-aligned box: direction from content, position from UI
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { Text(d.title, style = Type.Body) }
            Spacer(Modifier.width(16.dp))
            Text(typeLabel(d.type), style = Type.Meta)
        }
    }
}

@Composable
private fun typeLabel(type: LibraryType) = when (type) {
    LibraryType.Movies -> stringResource(R.string.lib_type_movie)
    LibraryType.Shows -> stringResource(R.string.lib_type_show)
    LibraryType.PersonalList -> ""
}
