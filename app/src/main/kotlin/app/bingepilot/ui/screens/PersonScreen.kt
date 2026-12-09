package app.bingepilot.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Library
import app.bingepilot.core.Filter
import app.bingepilot.core.SortBy
import app.bingepilot.core.LibraryType
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.ui.*
import app.bingepilot.visibleSections
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** An actor and what they appear in, one row per library. */
@Composable
fun PersonScreen(p: Screen.Person) {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val server = app.requireServer()
    val tick = resumeTick()
    var reload by remember { mutableIntStateOf(0) }
    val rows by load(p.id, tick, reload) {
        val sections = app.visibleSections(server.libraries())
        val results = coroutineScope {
            sections.map { s ->
                async {
                    s to runCatching {
                        server.browse(s, 0, 100, SortBy.Year, Filter.Person(p.id)).items
                    }
                }
            }.awaitAll()
        }
        // Every library failed: that's a server problem, not "no titles"
        if (results.isNotEmpty() && results.all { it.second.isFailure }) throw results.first().second.exceptionOrNull()!!
        results.map { it.first to it.second.getOrDefault(emptyList()) }.filter { it.second.isNotEmpty() }
    }
    var menuFor by remember { mutableStateOf<Item?>(null) }
    val firstFocus = remember { FocusRequester() }

    LazyColumn(contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 32.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ServerImage(p.thumb, 240, 240, Modifier.size(96.dp).clip(CircleShape))
                Spacer(Modifier.width(20.dp))
                Column {
                    Text(p.name, style = Type.H1)
                    rows?.getOrNull()?.let { r ->
                        Text(stringResource(R.string.titles_count, r.sumOf { it.second.size }), style = Type.Meta)
                    }
                }
            }
        }
        val r = rows
        when {
            r == null -> item { LoadingView() }
            r.isFailure -> item { ErrorView(r.exceptionOrNull()!!) { reload++ } }
            r.getOrThrow().isEmpty() -> item { Text(stringResource(R.string.person_none), style = Type.Body) }
            else -> r.getOrThrow().forEachIndexed { rowIdx, (section: Library, items) ->
                item(key = section.id) {
                    Column {
                        Text(section.title, style = Type.H2.merge(ContentText))
                        Spacer(Modifier.height(8.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp)) {
                            items(items, key = { it.id }) { m ->
                                Box(if (rowIdx == 0 && m === items.first()) Modifier.focusRequester(firstFocus) else Modifier) {
                                    PosterCard(m, { openItem(nav, m) }, { menuFor = m }, width = 120.dp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(rows) { if (rows?.getOrNull()?.isNotEmpty() == true) runCatching { firstFocus.requestFocus() } }
    menuFor?.let { ContextMenu(it, onDismiss = { menuFor = null }, onChanged = { }) }
}
