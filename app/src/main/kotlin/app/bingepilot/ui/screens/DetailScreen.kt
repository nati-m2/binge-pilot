@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.bingepilot.ui.screens

import app.bingepilot.ui.CardRowSpace
import app.bingepilot.ui.bleed
import app.bingepilot.ui.wrapItem
import app.bingepilot.ui.rowWrap
import app.bingepilot.ui.rememberRowWrap
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.player.PlayerActivity
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.ui.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val TitleStyle = TextStyle(fontSize = 25.sp, fontWeight = FontWeight.Bold, color = Pal.Text, lineHeight = 28.sp, textDirection = TextDirection.Content)
private val SubStyle = TextStyle(fontSize = 16.sp, color = Color(0xFFD7DCE6), textDirection = TextDirection.Content)
private val LineStyle = TextStyle(fontSize = 13.sp, color = Color(0xFFD7DCE6))
private val InfoStyle = TextStyle(fontSize = 11.5.sp, color = Pal.Text, textDirection = TextDirection.Content)
private val KeyStyle = TextStyle(fontSize = 11.5.sp, color = Color(0xFF9AA3B5), fontWeight = FontWeight.Medium)

/** Movie or episode page, laid out like the Episode mockup. */
@Composable
fun DetailScreen(id: String) {
    val app = LocalContextApp()
    val ctx = LocalContext.current
    val nav = LocalNav.current
    val server = app.requireServer()
    var reload by remember { mutableIntStateOf(0) }
    val tick = resumeTick()
    val state by load(id, reload, tick) { server.item(id) ?: error("Not found") }
    var menu by remember { mutableStateOf(false) }
    var tracks by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var resumeAsk by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val r = state
    when {
        r == null -> { LoadingView(); return }
        r.isFailure -> { ErrorView(r.exceptionOrNull()!!) { reload++ }; return }
    }
    val m = r!!.getOrThrow()
    val playFocus = remember { FocusRequester() }
    val isEpisode = m.type == ItemType.Episode
    // Keep the show's theme on its episodes only
    LaunchedEffect(m.id) { if (m.showId == null || m.showId != app.theme.currentKey) app.theme.stop() }
    var menuFor by remember { mutableStateOf<Item?>(null) }
    val siblings by load(m.parentId, tick, reload) { if (isEpisode) m.parentId?.let { server.children(it) }.orEmpty() else emptyList() }
    // Show seasons (for "other seasons") and show cast when the episode has none of its own
    val showInfo by load(m.showId, tick) {
        val gp = m.showId
        if (!isEpisode || gp == null) null else server.item(gp) to server.children(gp)
    }

    fun onPlay() { if ((m.resumeMs ?: 0) > 0) resumeAsk = true else play(ctx, m, 0) }

    // TV default scrolls focus to a 30% pivot, which fights the page snaps below: scroll only when needed
    CompositionLocalProvider(LocalBringIntoViewSpec provides MinimalScroll) { Box(Modifier.fillMaxSize()) {
        Backdrop(m, sharp = true)
        // PM4K-style paging: focus below the header snaps the rows to the top; back up shows the header whole
        val page = rememberScrollState()
        var lowerY by remember { mutableIntStateOf(0) }
        Column(Modifier.fillMaxSize().verticalScroll(page)
            .padding(start = 40.dp, end = 40.dp, top = 22.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            PageTop()

            Row(Modifier.onFocusChanged { if (it.hasFocus) scope.launch { page.animateScrollTo(0) } },
                horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                // Image and actions share a dark panel
                Column(Modifier.width(400.dp).background(Color(0x8C0B0E14), RoundedCornerShape(3.dp))) {
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))) {
                        ServerImage(if (isEpisode) m.thumb else m.art ?: m.thumb, 800, 450, Modifier.fillMaxSize())
                        if (m.isWatched) WatchedCorner(Modifier.align(Alignment.TopEnd), size = 22.dp)
                        m.progress?.let { ProgressLine(it, Modifier.align(Alignment.BottomCenter)) }
                    }
                    // Entering the action row (e.g. Up from the episodes) lands on Play
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)
                        .focusProperties { enter = { playFocus } }.focusGroup(), horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally)) {
                        IconAction(Ic.Info, { info = true })
                        IconAction(Ic.Play, { onPlay() }, Modifier.focusRequester(playFocus))
                        IconAction(Ic.Tracks, { tracks = true })
                        if (m.type == ItemType.Movie) WatchlistAction(m)
                        IconAction(Ic.More, { menu = true })
                    }
                }

                Column(Modifier.weight(1f).padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(m.title, style = PageTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
                    if (isEpisode) {
                        Text(m.showTitle.orEmpty(), style = PageTitle.copy(fontSize = 17.sp), maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
                        Text(listOfNotNull(
                            stringResource(R.string.season_episode, m.parentIndex ?: 0, m.index ?: 0),
                            airDate(m.releaseDate),
                        ).joinToString(" / "), style = PageLine)
                    }
                    Text(listOfNotNull(metaLine(m).ifEmpty { null }, techChip(m)).joinToString("    "), style = PageLine)
                    Spacer(Modifier.height(2.dp))
                    val part = m.version
                    val audio = part?.audio?.let { a -> a.firstOrNull { it.selected } ?: a.firstOrNull() }
                    val subs = part?.subtitles.orEmpty()
                    val sub = subs.firstOrNull { it.selected }
                    InfoRow(listOfNotNull(
                        audio?.let { stringResource(R.string.audio) to audioShort(it) },
                        if (subs.isEmpty()) null else stringResource(R.string.subtitles) to buildString {
                            append(sub?.let { streamLabel(it) } ?: stringResource(R.string.player_subs_off))
                            val more = subs.size - (if (sub != null) 1 else 0)
                            if (more > 0) append(" · ").append(stringResource(R.string.more_count, more))
                        },
                    ))
                    InfoRow(listOfNotNull(
                        m.directors.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.director) to it.joinToString(" / ") { t -> t.name } },
                        m.writers.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.writer) to it.joinToString(" / ") { t -> t.name } },
                    ))
                    Text(m.summary.orEmpty(), style = PageSummary, maxLines = 5, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp).fillMaxWidth())
                }
            }

            Column(Modifier.onGloballyPositioned { lowerY = it.positionInParent().y.toInt() },
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val eps = siblings?.getOrNull().orEmpty()
                if (isEpisode && eps.isNotEmpty()) WatchedRule(eps.count { it.isWatched }.toFloat() / eps.size) else AccentRule()
                // Episodes fit under the header: keep the page at the top so the big image stays in view
                if (eps.isNotEmpty()) Box(Modifier.onFocusChanged { if (it.hasFocus) scope.launch { page.animateScrollTo(0) } }) {
                    SeasonRow(m, eps, onPlayCurrent = ::onPlay, onMenu = { menuFor = it }) { e -> nav.replace(Screen.Detail(e.id)) }
                }
                // Rows below the episodes: snap so the episode row sits at the top (PM4K)
                Column(Modifier.onFocusChanged { if (it.hasFocus && page.value < lowerY) scope.launch { page.animateScrollTo(lowerY) } },
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val (showMeta, seasons) = showInfo?.getOrNull() ?: (null to emptyList())
                val others = seasons.filter { it.id != m.parentId }
                if (others.isNotEmpty()) Column {
                    SectionHeader("${m.showTitle.orEmpty()} • ${stringResource(R.string.other_seasons)}")
                    SeasonsRow(others, onMenu = {}) { s -> scope.launch { openSeason(server, s)?.let { nav.replace(Screen.Detail(it)) } } }
                }
                }
                // Outside the snapping column: the snap to the episode row cut the cast off at the bottom
                CastRow(m.cast.ifEmpty { showInfo?.getOrNull()?.first?.cast.orEmpty() },
                    Modifier.revealEndOnFocus(page, scope))
                // Episodes show titles like their show
                val similar by produceState(emptyList<Item>(), m.showId ?: m.id) {
                    value = runCatching { server.similar(m.showId ?: m.id) }.getOrDefault(emptyList())
                }
                SimilarRow(similar, Modifier.revealEndOnFocus(page, scope))
            }
        }
    } }
    LaunchedEffect(m.id) { runCatching { playFocus.requestFocus() } }
    if (menu) ContextMenu(m, onDismiss = { menu = false }, onChanged = { reload++ })
    menuFor?.let { ContextMenu(it, onDismiss = { menuFor = null }, onChanged = { reload++ }) }
    if (tracks) TrackDialog(m, onDismiss = { tracks = false }, onChanged = { reload++ })
    if (info) InfoDialog(m) { info = false }
    if (resumeAsk) {
        val offset = m.resumeMs ?: 0L
        ChoiceDialog(m.title, listOf(offset to stringResource(R.string.resume_from, formatDuration(offset)),
            0L to stringResource(R.string.play_from_start)), offset,
            onPick = { play(ctx, m, it) }, onDismiss = { resumeAsk = false })
    }
}

private fun play(ctx: Context, m: Item, offset: Long) = PlayerActivity.start(ctx, m.id, offset)

@Composable
/** What the audio track is ("English · AAC 5.1"): a track's own name in the file can say something else
 *  (an AAC track named "DTS-HD Master Audio / 5.1 / ...", Vikings S6E3). The full name is in the track dialog. */
private fun audioShort(t: app.bingepilot.core.Track): String {
    val codec = when (val c = t.codec?.lowercase()) {
        null -> null; "dca", "dts" -> "DTS"; "dca-ma" -> "DTS-HD MA"; "truehd" -> "TrueHD"; "eac3" -> "E-AC3"; "pcm" -> "PCM"
        else -> c.uppercase()
    }
    val ch = when (val n = t.channels) { null -> null; 1 -> "1.0"; 2 -> "2.0"; 6 -> "5.1"; 8 -> "7.1"; else -> "${n}ch" }
    val tech = listOfNotNull(codec, ch).joinToString(" ").ifEmpty { null }
    return listOfNotNull(t.language, tech).joinToString(" · ").ifEmpty { streamLabel(t) }
}

@Composable
private fun InfoRow(pairs: List<Pair<String, String>>) {
    if (pairs.isEmpty()) return
    // Each pair at most an equal share; the value is cut, never the key. A track name from the file can be
    // very long ("DTS-HD Master Audio / 5.1 / 48 kHz / 2173 kbps / 1 (English AAC)", Vikings S6E3) and
    // squeezed SUBTITLES into one letter per line (2026-12-10)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        pairs.forEach { (k, v) ->
            Row(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(k.uppercase(), style = PageKey, maxLines = 1, softWrap = false)
                Text(v, style = PageLine, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            }
        }
    }
}

/** The season's episodes, current one ringed in the accent colour. */
@Composable
private fun SeasonRow(current: Item, eps: List<Item>, onPlayCurrent: () -> Unit, onMenu: (Item) -> Unit, onOpen: (Item) -> Unit) {
    val idx = eps.indexOfFirst { it.id == current.id }.coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (idx - 1).coerceAtLeast(0))
    // Entering the row returns to the last focused card (initially the current episode)
    var last by remember(current.id) { mutableIntStateOf(idx) }
    val lastFocus = remember { FocusRequester() }
    var focusedEp by remember { mutableIntStateOf(-1) }
    Column {
        SectionHeader("${current.showTitle.orEmpty()} • ${stringResource(R.string.season_n, current.parentIndex ?: 0)}")
        val wrap = rememberRowWrap(list, eps.size)
        // bleed: room for the focused card's frame at both ends; the scroll keeps it there
        CardRowSpace(22.dp) {
        LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(20.dp),
            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 10.dp),
            modifier = Modifier.bleed(16.dp).rowWrap(wrap).focusProperties {
                enter = { if (list.layoutInfo.visibleItemsInfo.any { it.index == last }) lastFocus else FocusRequester.Default }
            }) {
            itemsIndexed(eps, key = { _, e -> e.id }) { i, e ->
                // Current episode: accent label (PM4K style), no extra frame
                val isCur = e.id == current.id
                Column(Modifier.width(164.dp)) {
                    FocusCard({ if (isCur) onPlayCurrent() else onOpen(e) }, Modifier.width(164.dp).aspectRatio(16f / 9f)
                        .then(if (i == last) Modifier.focusRequester(lastFocus) else Modifier).wrapItem(wrap, i)
                        .onFocusChanged { if (it.isFocused) { last = i; focusedEp = i } else if (focusedEp == i) focusedEp = -1 }, onMenu = { onMenu(e) }) {
                        ServerImage(e.thumb, THUMB_W, THUMB_H, Modifier.fillMaxSize())
                        if (e.isWatched) WatchedCorner(Modifier.align(Alignment.TopEnd), size = 20.dp)
                        e.progress?.let { ProgressLine(it, Modifier.align(Alignment.BottomCenter)) }
                    }
                    Spacer(Modifier.height(6.dp))
                    CardLabel(e.title, "S${e.parentIndex ?: current.parentIndex ?: 0} • E${e.index ?: 0}", highlight = isCur, focused = focusedEp == i)
                }
            }
        }
        }
    }
}

/** File and stream details. */
@Composable
private fun InfoDialog(m: Item, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        val v = m.version
        val lines = buildList {
            v?.file?.let { add(it) }
            listOfNotNull(v?.container?.uppercase(), v?.sizeBytes?.let { "%.2f GB".format(it / 1e9) },
                v?.bitrate?.let { "%.1f Mb/s".format(it / 1000f) }).joinToString(" · ").takeIf { it.isNotEmpty() }?.let { add(it) }
            v?.video?.let { add("Video: " + streamLabel(it)) }
            v?.audio?.forEach { add("Audio: " + streamLabel(it)) }
            v?.subtitles?.forEach { add("Subtitles: " + streamLabel(it)) }
        }
        val first = remember { FocusRequester() }
        LazyColumn(Modifier.width(560.dp).heightIn(max = 460.dp).background(Pal.Surface, RoundedCornerShape(10.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item { Text(m.title, style = Type.H2) }
            lines.forEach { l -> item { Text(l, style = Type.Small.copy(color = Pal.Text)) } }
            item { Spacer(Modifier.height(8.dp)); PillButton(stringResource(R.string.done), onDismiss, Modifier.focusRequester(first)) }
        }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    }
}

@Composable
private fun airDate(raw: String?): String? {
    raw ?: return null
    val locale = LocalConfiguration.current.locales[0]
    return runCatching { LocalDate.parse(raw).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale)) }.getOrNull()
}

@Composable
private fun metaLine(m: Item): String = listOfNotNull(
    m.durationMs?.let { d ->
        val min = (d / 60000).toInt()
        if (min >= 60) stringResource(R.string.hours_minutes, min / 60, min % 60) else stringResource(R.string.minutes, min)
    },
    m.genres.firstOrNull()?.name,
    m.year?.toString(),
    m.contentRating,
).joinToString(" · ")

private fun techChip(m: Item): String? {
    val media = m.version ?: return null
    val v = media.video
    val hdr = when { v == null -> null; v.dolbyVision -> "DV"; v.isHdr10 -> "HDR10"; v.colorTransfer == "arib-std-b67" -> "HLG"; else -> "SDR" }
    val ch = when (media.audioChannels) { null -> null; 1 -> "Mono"; 2 -> "2.0"; 6 -> "5.1"; 8 -> "7.1"; else -> "${media.audioChannels}ch" }
    return listOfNotNull(
        media.videoResolution?.let { if (it == "4k") "4K" else if (it.all(Char::isDigit)) "${it}p" else it.uppercase() },
        hdr, media.videoCodec?.uppercase(), media.audioCodec?.uppercase(), ch,
    ).joinToString(" · ").ifEmpty { null }
}

/** Default spec: scroll just enough to reveal the focused item. */
private val MinimalScroll = object : BringIntoViewSpec {}
