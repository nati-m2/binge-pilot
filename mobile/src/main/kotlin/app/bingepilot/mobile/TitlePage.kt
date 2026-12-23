package app.bingepilot.mobile

import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.Track
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.Screen
import app.bingepilot.ui.ServerImage
import app.bingepilot.ui.formatDuration
import app.bingepilot.ui.listRes
import app.bingepilot.ui.screens.airDate
import app.bingepilot.ui.screens.techChip
import app.bingepilot.ui.streamLabel
import kotlinx.coroutines.launch

/** The picture at the top of a title's page, fading into it. Scrolls at half speed. */
@Composable
fun Hero(path: String?, height: Dp, scroll: () -> Int) =
    Box(Modifier.fillMaxWidth().height(height).graphicsLayer { translationY = -scroll() * 0.5f; alpha = (1f - scroll() / (height.toPx() * 1.4f)).coerceIn(0f, 1f) }) {
        ServerImage(path, 1080, 720, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x730F1115), 0.25f to Color.Transparent, 0.48f to Color.Transparent, 1f to P.Bg)))
    }

/** Back and more, over the picture and staying there. */
@Composable
fun BoxScope.HeroBar(onMore: () -> Unit) {
    val nav = LocalNav.current
    Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(top = topBar() + 6.dp, start = 12.dp, end = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        IconBtn(Lu.Back, stringResource(R.string.back), { nav.pop() }, glass = true)
        IconBtn(Lu.More, stringResource(R.string.m_more), onMore, glass = true)
    }
}

/** A long text cut to [lines]; a tap shows all of it. */
@Composable
fun Summary(text: String?, lines: Int, modifier: Modifier = Modifier) {
    if (text.isNullOrBlank()) return
    var all by remember(text) { mutableStateOf(false) }
    Txt(text, 15f, color = P.Body, line = 1.55f, content = true, lines = if (all) Int.MAX_VALUE else lines,
        modifier = modifier.fillMaxWidth().tap(RoundedCornerShape(6.dp)) { all = !all })
}

/** An icon over its name. */
@Composable
fun IconLabel(icon: ImageVector, text: String, modifier: Modifier = Modifier, on: Boolean = false, onClick: () -> Unit) =
    Column(modifier.tap(RoundedCornerShape(12.dp), onClick = onClick).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.height(32.dp), contentAlignment = Alignment.Center) { Ico(icon, 24.dp, if (on) P.Accent else P.Text) }
        Txt(text, 12.5f, color = Color(0xFFCDD1D7), align = TextAlign.Center, lines = 2, line = 1.25f)
    }

@Composable
private fun TrackCard(icon: ImageVector, name: String, value: String, modifier: Modifier, onClick: () -> Unit) =
    Row(modifier.height(62.dp).background(P.Surface, RoundedCornerShape(14.dp)).tap(RoundedCornerShape(14.dp), onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Ico(icon, 22.dp, P.Accent)
        Column(Modifier.weight(1f)) {
            Txt(name, 12.5f, color = P.Dim, lines = 1, line = 1.3f, modifier = Modifier.fillMaxWidth())
            Txt(value, 14.5f, 600, lines = 1, line = 1.3f, content = true, modifier = Modifier.fillMaxWidth())
        }
        Ico(Lu.Down, 17.dp, P.Dim)
    }

/** A film's page, or an episode's. */
@Composable
fun TitlePage(id: String) {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val server = app.requireServer()
    val scope = LocalContextScope.current
    var reload by remember { mutableIntStateOf(0) }
    val state by keptLoad("item", reload, backTick()) { server.item(id) ?: error("Not found") }
    val r = state
    if (r?.isFailure == true) { Problem(r.exceptionOrNull()!!, Modifier.fillMaxSize(), back = true) { reload++ }; return }
    val m = r?.getOrNull()
    val episode = m?.type == ItemType.Episode
    LaunchedEffect(m?.id) { if (m != null && (m.showId == null || m.showId != app.theme.currentKey)) app.theme.stop() }
    val siblings by keptLoad("season", m?.parentId, reload) { if (episode) m?.parentId?.let { server.children(it) }.orEmpty() else emptyList() }
    val similar by keptLoad("similar", m?.showId ?: m?.id) { m?.let { server.similar(it.showId ?: it.id) }.orEmpty() }
    val showCast by keptLoad("cast", m?.showId) { m?.showId?.takeIf { m.cast.isEmpty() }?.let { server.item(it)?.cast }.orEmpty() }
    var menu by remember { mutableStateOf<Item?>(null) }
    var info by remember { mutableStateOf(false) }
    var tracks by remember { mutableStateOf<String?>(null) }
    var here by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { app.watchlist.ensureKeys() }

    Box(Modifier.fillMaxSize()) {
        val scroll = rememberScrollState()
        Hero(if (episode) m?.thumb ?: m?.backdropPath else m?.wide(), 350.dp, { scroll.value })
        if (m == null) Waiting()
        else Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
            Spacer(Modifier.height(if (episode) 262.dp else 286.dp))
            Column(Modifier.padding(horizontal = 16.dp)) {
                if (episode && m.showTitle != null) Row(Modifier.tap(RoundedCornerShape(6.dp)) { m.showId?.let { nav.push(Screen.Show(it)) } }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Txt(m.showTitle!!, 15f, 600, P.Accent, lines = 1, content = true)
                    Ico(Lu.Next, 15.dp, P.Accent)
                }
                Txt(m.title, 32f, 800, line = 1.1f, lines = 3, content = true, modifier = Modifier.fillMaxWidth())
                val facts = if (episode) listOfNotNull(episodeText(m), m.durationMs?.let { lengthText(it) }, airDate(m.releaseDate))
                    else listOfNotNull(m.year?.toString(), m.durationMs?.let { lengthText(it) }, m.genres.firstOrNull()?.name?.let { iso(it) }, m.contentRating?.let { iso(it) })
                Txt(facts.joinToString(" · "), 15f, color = Color(0xFFCDD1D7), lines = 2, modifier = Modifier.padding(top = 8.dp).fillMaxWidth())
                techChip(m)?.let { t ->
                    Txt(t, 13f, color = P.Dim, ltr = true, lines = 1, modifier = Modifier.padding(top = 4.dp).fillMaxWidth().tap(RoundedCornerShape(6.dp)) { info = true })
                }
                val v = m.version
                if (server.features.rememberTracks && v != null) {
                    val audio = v.audio.firstOrNull { it.selected } ?: v.audio.firstOrNull()
                    val sub = v.subtitles.firstOrNull { it.selected }
                    Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (audio != null) TrackCard(Lu.Audio, stringResource(R.string.audio), audioLabel(audio), Modifier.weight(1f)) { tracks = "audio" }
                        TrackCard(Lu.Captions, stringResource(R.string.subtitles),
                            sub?.let { it.language ?: streamLabel(it) } ?: if (app.prefs.autoDownloadSub && !app.prefs.subsOff(m.parentId) && !app.prefs.subsOff(m.showId)) "SubPilot"
                                else stringResource(R.string.player_subs_off), Modifier.weight(1f)) { tracks = "subs" }
                    }
                }
                Summary(m.summary, 6, Modifier.padding(top = 18.dp))
                @Composable fun people(name: Int, who: List<String>) { if (who.isNotEmpty()) Txt("${stringResource(name)}: ${who.take(3).joinToString(", ") { iso(it) }}",
                    13.5f, color = P.Dim, lines = 1, modifier = Modifier.padding(top = 6.dp).fillMaxWidth()) }
                if (m.directors.isNotEmpty()) Spacer(Modifier.height(4.dp))
                people(R.string.director, m.directors.map { it.name })
                people(R.string.writer, m.writers.map { it.name })
                Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val w = Modifier.weight(1f)
                    if (episode) IconLabel(Lu.Tv, stringResource(R.string.menu_go_show), w) { m.showId?.let { nav.push(Screen.Show(it)) } }
                    else if (app.watchlist.keyOf(m) != null) {
                        val on = app.watchlist.keys.value?.contains(app.watchlist.keyOf(m)) == true
                        IconLabel(if (on) Lu.BookmarkOn else Lu.Bookmark, stringResource(listRes(server, R.string.watchlist)), w, on) { scope.launch { runCatching { app.watchlist.toggle(m) } } }
                    }
                    IconLabel(Lu.CheckCircle, stringResource(if (m.isWatched) R.string.menu_mark_unwatched else R.string.menu_mark_watched), w, m.isWatched) {
                        scope.launch { runCatching { server.setWatched(m.id, !m.isWatched) }; reload++ }
                    }
                    if (server.features.rememberTracks) IconLabel(Lu.Sliders, stringResource(R.string.playback_settings), w) { tracks = "both" }
                    val state = hereOf(m.id)
                    val off = rememberOffline()
                    IconLabel(hereIcon(state), hereText(state) ?: stringResource(R.string.m_dl_get), w, state != Here.No) { if (state == Here.No) download(ctx, scope, off, m) else here = true }
                }
            }
            val eps = siblings?.getOrNull().orEmpty()
            if (episode && eps.size > 1) {
                RowHead(stringResource(R.string.season_n, m.parentIndex ?: 0), Modifier.padding(top = 20.dp, bottom = 6.dp))
                Season(m, eps, { nav.replace(Screen.Detail(it.id)) }) { menu = it }
            }
            val cast = m.cast.ifEmpty { showCast?.getOrNull().orEmpty() }
            if (cast.isNotEmpty()) { RowHead(stringResource(R.string.cast), Modifier.padding(top = 20.dp, bottom = 6.dp)); Cast(cast) }
            val like = similar?.getOrNull().orEmpty()
            if (like.isNotEmpty()) { RowHead(stringResource(R.string.similar), Modifier.padding(top = 20.dp, bottom = 6.dp)); Posters(like, { menu = it }) }
            Spacer(Modifier.height(dockSpace()))
        }
        if (m != null) {
            val at = m.resumeMs ?: 0
            Dock {
                if (at > 0) {
                    val resume = stringResource(R.string.resume_from, iso(formatDuration(at)))
                    val again = stringResource(R.string.m_from_start)
                    // The time matters more than the second button's name
                    val ruler = rememberTextMeasurer()
                    val (a, b) = with(LocalDensity.current) {
                        ruler.measure(resume, type(17f, 700)).size.width.toDp() + 58.dp to (ruler.measure(again, type(15f, 600)).size.width.toDp() + 56.dp).coerceAtLeast(124.dp)
                    }
                    MainBtn(resume, { playItem(ctx, m) }, Modifier.weight(1f), Lu.Play)
                    if (a + b + 42.dp <= LocalConfiguration.current.screenWidthDp.dp) MainBtn(again, { playItem(ctx, m, fromStart = true) }, Modifier.width(b), Lu.Rewind, second = true, size = 15f)
                    else Box(Modifier.size(52.dp).background(P.Hi, RoundedCornerShape(14.dp)).tap(RoundedCornerShape(14.dp)) { playItem(ctx, m, fromStart = true) }, contentAlignment = Alignment.Center) { Ico(Lu.Rewind, 20.dp, desc = again) }
                } else MainBtn(stringResource(R.string.play), { playItem(ctx, m) }, Modifier.weight(1f), Lu.Play)
            }
        }
        HeroBar { menu = m }
    }
    menu?.let { x -> ItemSheet(x, { menu = null }, onInfo = if (x.id == m?.id) ({ info = true }) else null) { reload++ } }
    if (m != null && here) HereSheet(m) { here = false }
    if (m != null && info) FileSheet(m) { info = false }
    if (m != null) tracks?.let { t -> TracksSheet(m, audio = t != "subs", subs = t != "audio", onDismiss = { tracks = null }) { reload++ } }
}

/** The season's episodes, side by side, the open one marked. */
@Composable
private fun Season(current: Item, eps: List<Item>, onOpen: (Item) -> Unit, onLong: (Item) -> Unit) {
    val list = rememberLazyListState((eps.indexOfFirst { it.id == current.id } - 1).coerceAtLeast(0))
    LazyRow(state = list, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        itemsIndexed(eps, key = { _, e -> e.id }) { _, e ->
            val on = e.id == current.id
            Column(Modifier.width(160.dp)) {
                Box(Modifier.size(160.dp, 90.dp).tap(RoundedCornerShape(12.dp), { onLong(e) }, enabled = !on) { onOpen(e) }) {
                    ServerImage(e.thumb, 480, 270, Modifier.fillMaxSize())
                    if (e.isWatched) Seen()
                    Watched(e.progress)
                }
                Spacer(Modifier.height(7.dp))
                Txt(stringResource(R.string.episode_full, e.index ?: 0), 12f, 600, if (on) P.Accent else P.Dim, lines = 1, line = 1.25f, modifier = Modifier.fillMaxWidth())
                Txt(e.title, 13.5f, 500, if (on) P.Accent else P.Text, lines = 1, line = 1.25f, content = true, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** Language and speakers; the codec is in the line above. */
private fun audioLabel(t: Track) = listOfNotNull(t.language, when (val n = t.channels) { null -> null; 1 -> "1.0"; 6 -> "5.1"; 8 -> "7.1"; else -> "$n.0" })
    .joinToString(" · ").ifEmpty { streamLabel(t) }
