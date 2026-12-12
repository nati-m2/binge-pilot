package app.bingepilot.desktop.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.MediaServer
import app.bingepilot.desktop.Container
import app.bingepilot.desktop.Pal
import app.bingepilot.desktop.Screen
import app.bingepilot.desktop.formatTime
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** What opening a card leads to: a show's page, a season's next episode, or the item's own page. */
suspend fun screenFor(server: MediaServer, item: Item): Screen? = when (item.type) {
    ItemType.Show -> Screen.Show(item.id)
    ItemType.Season -> firstToWatch(server.children(item.id))?.let { Screen.Detail(it.id) }
    else -> Screen.Detail(item.id)
}

/** In progress, else the first unwatched, else the first. */
fun firstToWatch(eps: List<Item>): Item? =
    eps.firstOrNull { (it.resumeMs ?: 0) > 0 } ?: eps.firstOrNull { !it.isWatched } ?: eps.firstOrNull()

private suspend fun <T> tryLoad(block: suspend () -> T): Result<T> =
    try { Result.success(block()) } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }

/** Movie or episode page: play or resume, the file's details, and the season's episodes. */
@Composable
fun DetailScreen(app: Container, id: String, open: (Screen) -> Unit, play: (Item, Long) -> Unit) {
    val server = app.server ?: return
    var state by remember(id) { mutableStateOf<Result<Item>?>(null) }
    var episodes by remember(id) { mutableStateOf(emptyList<Item>()) }
    var seasons by remember(id) { mutableStateOf(emptyList<Item>()) }
    LaunchedEffect(id) {
        state = tryLoad { server.item(id) ?: error("Not found") }
        val m = state?.getOrNull()?.takeIf { it.type == ItemType.Episode } ?: return@LaunchedEffect
        m.parentId?.let { s -> tryLoad { server.children(s) }.onSuccess { episodes = it } }
        m.showId?.let { s -> tryLoad { server.children(s) }.onSuccess { all -> seasons = all.filter { it.id != m.parentId } } }
    }
    val m = state?.getOrNull() ?: return Status(state)
    val first = remember(id) { FocusRequester() }
    val scope = rememberCoroutineScope()
    val episode = m.type == ItemType.Episode
    Page(app, m) {
        Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
            Picture(app, if (episode) m.thumb else m.thumb ?: m.art, wide = episode)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Title(m.title)
                if (episode) Line("${m.showTitle.orEmpty()}  ·  S${m.parentIndex ?: 0} · E${m.index ?: 0}")
                Line(listOfNotNull(m.durationMs?.let { "${it / 60_000} min" }, m.genres.firstOrNull()?.name, m.year?.toString(),
                    m.contentRating, tech(m)).joinToString("  ·  "))
                val v = m.version
                v?.audio?.let { a -> a.firstOrNull { it.selected } ?: a.firstOrNull() }?.let { Line("Audio: ${it.displayName}") }
                val subs = v?.subtitles.orEmpty()
                if (subs.isNotEmpty()) Line("Subtitles: ${subs.firstOrNull { it.selected }?.displayName ?: "Off"}  (${subs.size} in all)")
                Summary(m.summary)
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    val resume = m.resumeMs ?: 0
                    if (v == null) Line("No file to play")
                    else if (resume > 0) {
                        ActionButton("Resume from ${formatTime(resume)}", { play(m, resume) }, Modifier.focusRequester(first))
                        ActionButton("Play from the start", { play(m, 0) })
                    } else ActionButton("Play", { play(m, 0) }, Modifier.focusRequester(first))
                }
            }
        }
        CardRow(app, "Season ${m.parentIndex ?: 0}", episodes, m.id) { if (it.id == m.id) play(m, m.resumeMs ?: 0) else open(Screen.Detail(it.id)) }
        CardRow(app, "Other seasons", seasons) { s -> scope.launch { tryLoad { screenFor(server, s) }.getOrNull()?.let(open) } }
    }
    LaunchedEffect(m.id) { runCatching { first.requestFocus() } }
}

/** Show page: plays the next episode, or opens a season. */
@Composable
fun ShowScreen(app: Container, id: String, open: (Screen) -> Unit, play: (Item, Long) -> Unit) {
    val server = app.server ?: return
    var state by remember(id) { mutableStateOf<Result<Pair<Item, List<Item>>>?>(null) }
    var next by remember(id) { mutableStateOf<Item?>(null) }
    LaunchedEffect(id) {
        state = tryLoad { (server.item(id) ?: error("Not found")) to server.children(id) }
        next = tryLoad { firstToWatch(server.episodes(id)) }.getOrNull()
    }
    val (m, seasons) = state?.getOrNull() ?: return Status(state)
    val first = remember(id) { FocusRequester() }
    val scope = rememberCoroutineScope()
    Page(app, m) {
        Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
            Picture(app, m.thumb, wide = false)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Title(m.title)
                Line(listOfNotNull(m.year?.toString(), m.genres.take(3).joinToString(" / ") { it.name }.ifEmpty { null }, m.contentRating,
                    m.leafCount?.let { "${m.viewedLeafCount ?: 0} of $it watched" }).joinToString("  ·  "))
                Summary(m.summary)
                val n = next
                ActionButton(if (n == null) "Play" else "Play S${n.parentIndex ?: 0} · E${n.index ?: 0}",
                    { if (n != null) play(n, n.resumeMs ?: 0) }, Modifier.focusRequester(first))
            }
        }
        CardRow(app, "Seasons", seasons) { s -> scope.launch { tryLoad { screenFor(server, s) }.getOrNull()?.let(open) } }
    }
    LaunchedEffect(m.id) { runCatching { first.requestFocus() } }
}

@Composable
private fun Page(app: Container, m: Item, content: @Composable () -> Unit) = Box(Modifier.fillMaxSize()) {
    app.server?.imageUrl(m.backdropPath, 1920, 1080)?.let {
        AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Color(0xD9111318)))
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 56.dp, top = 48.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(32.dp)) { content() }
}

@Composable
private fun Picture(app: Container, ref: String?, wide: Boolean) =
    Box(Modifier.size(if (wide) 560.dp else 250.dp, if (wide) 315.dp else 375.dp).clip(RoundedCornerShape(10.dp)).background(Pal.Surface)) {
        app.server?.imageUrl(ref, if (wide) 1120 else 500, if (wide) 630 else 750)?.let {
            AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }

@Composable
private fun Status(state: Result<*>?) = Box(Modifier.fillMaxSize(), Alignment.Center) {
    Text(state?.exceptionOrNull()?.let { "Could not load: ${it.message}" } ?: "Loading…", color = Pal.Dim, fontSize = 20.sp)
}

@Composable
private fun Title(text: String) = Text(text, color = Pal.Text, fontSize = 34.sp, fontWeight = FontWeight.Bold)

@Composable
private fun Line(text: String) = Text(text, color = Pal.Dim, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)

@Composable
private fun Summary(text: String?) = Text(text.orEmpty(), Modifier.padding(end = 56.dp), color = Pal.Text, fontSize = 18.sp,
    lineHeight = 26.sp, maxLines = 5, overflow = TextOverflow.Ellipsis)

/** "4K · HDR10 · HEVC" */
private fun tech(m: Item): String? {
    val v = m.version ?: return null
    val hdr = v.video?.let { if (it.dolbyVision) "DV" else if (it.isHdr10) "HDR10" else null }
    return listOfNotNull(v.videoResolution?.let { if (it == "4k") "4K" else if (it.all(Char::isDigit)) "${it}p" else it.uppercase() },
        hdr, v.videoCodec?.uppercase()).joinToString(" · ").ifEmpty { null }
}
