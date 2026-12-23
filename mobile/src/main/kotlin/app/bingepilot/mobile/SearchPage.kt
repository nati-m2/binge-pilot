package app.bingepilot.mobile

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Filter
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.SearchResults
import app.bingepilot.core.SortBy
import app.bingepilot.core.Tag
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.Screen
import app.bingepilot.ui.ServerImage
import app.bingepilot.ui.Spinner
import app.bingepilot.ui.cardTitle
import app.bingepilot.ui.screens.nextUp
import app.bingepilot.ui.screens.openItem
import app.bingepilot.visibleSections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Search as you type; results are short rows that fit above the keyboard. */
@Composable
fun SearchPage() {
    val app = LocalContextApp()
    val server = app.requireServer()
    val focus = LocalFocusManager.current
    var text by kept("text") { mutableStateOf(TextFieldValue("")) }
    var results by kept("results") { mutableStateOf<Pair<String, Result<SearchResults>>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf<Item?>(null) }
    val field = remember { FocusRequester() }
    val list = rememberLazyListState()
    val q = text.text.trim()

    LaunchedEffect(q, retry) {
        if (q.length < 2) { results = null; busy = false; return@LaunchedEffect }
        if (results?.first == q && results?.second?.isSuccess == true) return@LaunchedEffect
        delay(400) // once the typing pauses
        busy = true
        val r = try {
            val shown = app.visibleSections(server.libraries()).map { it.id }.toSet()
            fun List<Item>.mine() = filter { it.libraryId == null || it.libraryId in shown }
            Result.success(server.search(q, 20).let { it.copy(movies = it.movies.mine(), shows = it.shows.mine(), episodes = it.episodes.mine()) })
        } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
        results = q to r
        busy = false
        list.scrollToItem(0)
    }
    val top = LocalToTop.current
    LaunchedEffect(top) { if (top > 0) { list.animateScrollToItem(0); runCatching { field.requestFocus() } } }
    LaunchedEffect(Unit) { if (text.text.isEmpty()) { delay(200); runCatching { field.requestFocus() } } }
    // Scrolling the results puts the keyboard away
    LaunchedEffect(list) { snapshotFlow { list.isScrollInProgress }.collect { if (it) focus.clearFocus() } }

    var mic by remember { mutableStateOf(true) }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            ?.let { text = TextFieldValue(it, TextRange(it.length)); focus.clearFocus() }
    }

    Column(Modifier.fillMaxSize().imePadding().padding(top = topBar() + 8.dp)) {
        Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(52.dp).background(P.Hi, RoundedCornerShape(16.dp)).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Ico(Lu.Search, 21.dp, P.Dim)
            Box(Modifier.weight(1f).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                if (text.text.isEmpty()) Txt(stringResource(R.string.search_hint), 16f, color = P.Dim, lines = 1, modifier = Modifier.fillMaxWidth())
                BasicTextField(text, { text = it }, singleLine = true, cursorBrush = SolidColor(P.Accent),
                    textStyle = type(18f, 500).copy(textDirection = TextDirection.Content, textAlign = sideAlign()),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(field))
            }
            if (busy) Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Spinner(size = 20.dp) }
            if (text.text.isNotEmpty()) IconBtn(Lu.X, stringResource(R.string.m_clear), { text = TextFieldValue(""); runCatching { field.requestFocus() } }, size = 40.dp, tint = P.Dim)
            if (mic) IconBtn(Lu.Mic, stringResource(R.string.m_voice), {
                runCatching { speech.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)) }.onFailure { mic = false }
            }, size = 42.dp, iconSize = 21.dp)
        }
        val r = results?.takeIf { q.length >= 2 }
        val found = r?.second?.getOrNull()
        when {
            r == null -> {}
            r.second.isFailure -> Problem(r.second.exceptionOrNull()!!, Modifier.fillMaxSize()) { results = null; retry++ }
            found!!.isEmpty -> Note(stringResource(R.string.search_none, r.first))
            else -> LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(top = 14.dp, bottom = 20.dp)) {
                kind(R.string.search_movies, found.movies) { Hit(it, r.first) { menu = it } }
                kind(R.string.search_shows, found.shows) { Hit(it, r.first) { menu = it } }
                kind(R.string.search_episodes, found.episodes) { Hit(it, r.first) { menu = it } }
                if (found.people.isNotEmpty()) {
                    item(key = "people") { Kind(stringResource(R.string.search_people)) }
                    items(found.people, key = { "p" + (it.id ?: it.name) }) { PersonHit(it, r.first) }
                }
            }
        }
    }
    menu?.let { ItemSheet(it, { menu = null }) {} }
}

private fun LazyListScope.kind(name: Int, list: List<Item>, row: @Composable (Item) -> Unit) {
    if (list.isEmpty()) return
    item(key = name) { Kind(stringResource(name)) }
    items(list, key = { it.id }) { row(it) }
}

@Composable private fun Kind(name: String) = Txt(name, 14f, 600, P.Dim, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 2.dp).fillMaxWidth())

@Composable
fun sideAlign() = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left

/** [text] with what was typed in the accent. */
@Composable
private fun Marked(text: String, typed: String) {
    val at = text.indexOf(typed, ignoreCase = true)
    BasicText(buildAnnotatedString {
        append(text)
        if (at >= 0) addStyle(SpanStyle(P.Accent, fontWeight = FontWeight.Bold), at, at + typed.length)
    }, Modifier.fillMaxWidth().tight(16.5f, 1.35f), style = type(16.5f, 500).copy(textDirection = TextDirection.Content, textAlign = sideAlign()),
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Hit(m: Item, typed: String, onLong: () -> Unit) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val server = LocalContextApp().requireServer()
    val scope = rememberCoroutineScope()
    Row(Modifier.fillMaxWidth().tap(onLong = onLong) { openItem(nav, m) }.height(86.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        ServerImage(m.posterPath, 150, 225, Modifier.size(50.dp, 75.dp).clip(RoundedCornerShape(8.dp)))
        Column(Modifier.weight(1f)) {
            Marked(if (m.type == ItemType.Episode) m.title else cardTitle(m), typed)
            val sub = if (m.type == ItemType.Episode) listOfNotNull(m.showTitle?.let { iso(it) }, episodeText(m))
                else listOfNotNull(m.year?.toString(), leftText(m) ?: if (m.type == ItemType.Movie) m.durationMs?.let { lengthText(it) }
                    else m.unwatchedLeaves?.takeIf { it > 0 }?.let { stringResource(R.string.unwatched_count, it) })
            Txt(sub.joinToString(" · "), 13.5f, color = P.Dim, lines = 1, modifier = Modifier.padding(top = 2.dp).fillMaxWidth())
        }
        IconBtn(Lu.Play, stringResource(R.string.play), {
            if (m.type == ItemType.Show) scope.launch { nextUp(server, m.id)?.let { playItem(ctx, it) } } else playItem(ctx, m)
        }, tint = P.Accent, back = P.Hi, iconSize = 19.dp)
    }
}

@Composable
private fun PersonHit(t: Tag, typed: String) {
    val nav = LocalNav.current
    val app = LocalContextApp()
    val server = app.requireServer()
    // How much there is of them here
    val count by kept("person" + t.id) { mutableStateOf<Int?>(null) }.also { st ->
        LaunchedEffect(t.id) {
            val id = t.id ?: return@LaunchedEffect
            if (st.value == null) st.value = runCatching {
                coroutineScope { app.visibleSections(server.libraries()).map { l -> async { server.browse(l, 0, 1, SortBy.Title, Filter.Person(id)).total } }.awaitAll().sum() }
            }.getOrNull()
        }
    }
    Row(Modifier.fillMaxWidth().tap(enabled = t.id != null) { nav.push(Screen.Person(t.id!!, t.name, t.thumb)) }.height(76.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Face(t, 58.dp)
        Column(Modifier.weight(1f)) {
            Marked(t.name, typed)
            count?.takeIf { it > 0 }?.let { n ->
                Txt(if (n == 1) stringResource(R.string.m_titles_one) else stringResource(R.string.titles_count, n), 13.5f, color = P.Dim,
                    modifier = Modifier.padding(top = 2.dp).fillMaxWidth())
            }
        }
        Box(Modifier.size(44.dp).clip(CircleShape), contentAlignment = Alignment.Center) { Ico(Lu.Next, 18.dp, P.Dim) }
    }
}
