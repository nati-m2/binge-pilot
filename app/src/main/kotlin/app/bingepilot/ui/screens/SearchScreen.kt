package app.bingepilot.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.SearchResults
import app.bingepilot.ui.*
import app.bingepilot.visibleSections
import kotlinx.coroutines.delay

/** Kept while the app runs, so Back from a result shows the same search. */
private object LastSearch { var query by mutableStateOf("") }

/** Search your libraries: the system keyboard (with its microphone), results in a row per kind. */
@Composable
fun SearchScreen() {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val server = app.requireServer()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    var query by remember { mutableStateOf(LastSearch.query) }
    var results by remember { mutableStateOf<Result<SearchResults>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<Item?>(null) }
    val field = remember { FocusRequester() }

    LaunchedEffect(query) {
        LastSearch.query = query
        val q = query.trim()
        if (q.length < 2) { results = null; return@LaunchedEffect }
        delay(400) // typing: search once it pauses
        busy = true
        results = runCatching {
            val shown = app.visibleSections(server.libraries()).map { it.id }.toSet()
            fun List<Item>.mine() = filter { it.libraryId == null || it.libraryId in shown }
            server.search(q, 20).let { it.copy(movies = it.movies.mine(), shows = it.shows.mine(), episodes = it.episodes.mine()) }
        }
        busy = false
    }

    LazyColumn(contentPadding = PaddingValues(start = 48.dp, end = 48.dp, top = 36.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Icon(Ic.Search, null, Modifier.size(28.dp), tint = Pal.TextDim)
                BasicTextField(query, { query = it }, singleLine = true,
                    textStyle = Type.H2.copy(color = Pal.Text, textDirection = TextDirection.Content),
                    cursorBrush = SolidColor(Pal.Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    decorationBox = { inner ->
                        Box {
                            if (query.isEmpty()) Text(stringResource(R.string.search_hint), style = Type.H2.copy(color = Pal.TextDim))
                            inner()
                        }
                    },
                    modifier = Modifier.weight(1f).focusRequester(field).onFocusChanged { focused = it.isFocused }
                        // A text field keeps the arrows for its cursor: Down leaves it for the results
                        .onPreviewKeyEvent { e ->
                            if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown) {
                                keyboard?.hide(); focus.moveFocus(FocusDirection.Down)
                            } else false
                        }
                        .border(2.dp, if (focused) Pal.Accent else Pal.TextDim.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp))
                if (busy) Spinner(size = 28.dp)
            }
        }
        val r = results
        when {
            r == null -> {}
            r.isFailure -> item { ErrorView(r.exceptionOrNull()!!) { query = query.trimEnd() + " " } }
            r.getOrThrow().isEmpty -> item { Text(stringResource(R.string.search_none, query.trim()), style = Type.Body) }
            else -> {
                val s = r.getOrThrow()
                if (s.movies.isNotEmpty()) item(key = "movies") { ResultRow(stringResource(R.string.search_movies), s.movies) { menuFor = it } }
                if (s.shows.isNotEmpty()) item(key = "shows") { ResultRow(stringResource(R.string.search_shows), s.shows) { menuFor = it } }
                if (s.episodes.isNotEmpty()) item(key = "episodes") {
                    Column {
                        SectionHeader(stringResource(R.string.search_episodes))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp)) {
                            items(s.episodes, key = { it.id }) { m -> ThumbCard(m, { openItem(nav, m) }, { menuFor = m }, width = 220.dp) }
                        }
                    }
                }
                if (s.people.isNotEmpty()) item(key = "people") {
                    CastRow(s.people, title = stringResource(R.string.search_people))
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        delay(80)
        runCatching { field.requestFocus() }
        if (LastSearch.query.isEmpty()) keyboard?.show()
    }
    menuFor?.let { ContextMenu(it, onDismiss = { menuFor = null }, onChanged = { }) }
}

@Composable
private fun ResultRow(title: String, items: List<Item>, onMenu: (Item) -> Unit) {
    val nav = LocalNav.current
    Column {
        SectionHeader(title)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp)) {
            items(items, key = { it.id }) { m -> PosterCard(m, { openItem(nav, m) }, { onMenu(m) }, width = 120.dp) }
        }
    }
}
