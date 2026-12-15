package app.bingepilot.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Library
import app.bingepilot.core.LibraryType
import androidx.compose.ui.input.key.*
import app.bingepilot.WATCHLIST_KEY
import app.bingepilot.orderedSections
import app.bingepilot.visibleEntries
import app.bingepilot.watchlistEntry
import app.bingepilot.ui.*

/** Wizard (first run) and settings page: which libraries appear in the app. */
@Composable
fun LibrariesScreen(firstRun: Boolean) {
    val app = LocalContextApp()
    val nav = LocalNav.current
    var reload by remember { mutableIntStateOf(0) }
    val watchlistTitle = stringResource(listRes(LocalServer.current, R.string.watchlist))
    val state by load(reload) {
        val server = app.requireServer()
        server.libraries() + listOfNotNull(server.personalList?.let { watchlistEntry(watchlistTitle) })
    }
    val chosen = remember { mutableStateListOf<String>() }
    /** Every entry (libraries and the Watchlist) in display order. */
    val order = remember { mutableStateListOf<Library>() }
    var seeded by remember { mutableStateOf(false) }
    /** Key of the entry picked up for moving; ↑/↓ move it, OK or Back drops it. */
    var moving by remember { mutableStateOf<String?>(null) }

    val r = state
    when {
        r == null -> LoadingView()
        r.isFailure -> ErrorView(r.exceptionOrNull()!!) { reload++ }
        else -> {
            val all = r.getOrThrow()
            if (!seeded) {
                seeded = true
                order.addAll(app.orderedSections(all))
                // Saved choice (same rule as Home), or on first run the video libraries and the Watchlist
                val saved = app.prefs.visibleSections(app.prefs.serverId)
                chosen.addAll(if (saved != null) app.visibleEntries(all).map { it.id }
                    else all.map { it.id })
            }
            val first = remember { FocusRequester() }
            Column(Modifier.fillMaxSize().padding(horizontal = 96.dp, vertical = 56.dp)) {
                Text(stringResource(R.string.libraries_title), style = Type.H1)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(if (moving != null) R.string.libraries_moving else R.string.libraries_hint),
                    style = Type.Meta.copy(color = if (moving != null) Pal.Accent else Pal.TextDim))
                Spacer(Modifier.height(28.dp))
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(order, key = { _, d -> d.id }) { i, d ->
                        val lifted = moving == d.id
                        Row(Modifier.animateItem(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            LibraryToggle(d, d.id in chosen, lifted,
                                onClick = { if (d.id in chosen) chosen.remove(d.id) else chosen.add(d.id) },
                                modifier = if (i == 0) Modifier.focusRequester(first) else Modifier)
                            RoundButton(Ic.Grip, { moving = if (lifted) null else d.id }, active = lifted,
                                modifier = Modifier.onPreviewKeyEvent { e -> moveKeys(e, lifted, d, order) { moving = null } })
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    PillButton(stringResource(if (firstRun) R.string.libraries_continue else R.string.save), {
                        if (chosen.isEmpty()) return@PillButton
                        app.prefs.setSectionOrder(app.prefs.serverId, order.map { it.id })
                        app.prefs.setVisibleSections(app.prefs.serverId, chosen.toSet())
                        nav.replaceAll(Screen.Home) // tabs and rows change either way
                    })
                    if (chosen.isEmpty()) Text(stringResource(R.string.libraries_pick_one), style = Type.Meta.copy(color = Pal.Danger))
                }
            }
            LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        }
    }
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
        modifier = modifier.width(560.dp),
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
