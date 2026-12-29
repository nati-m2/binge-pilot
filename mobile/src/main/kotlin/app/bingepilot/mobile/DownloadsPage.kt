package app.bingepilot.mobile

import android.content.Context
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.offline.Fetcher
import app.bingepilot.offline.Halt
import app.bingepilot.offline.Kept
import app.bingepilot.offline.Offline
import app.bingepilot.offline.Saved
import app.bingepilot.offline.goesOnAway
import app.bingepilot.offline.ofSeason
import app.bingepilot.offline.window
import app.bingepilot.ui.Downloads
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.Nav
import app.bingepilot.ui.Screen
import app.bingepilot.ui.ServerImage
import app.bingepilot.ui.Spinner
import app.bingepilot.ui.cardTitle
import app.bingepilot.ui.load
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable fun rememberOffline(): Offline { val c = LocalContext.current; return remember { Offline.of(c) } }

/** The number and its unit stay on one line. */
@Composable fun sizeText(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes).replace(' ', '\u00a0')

fun Nav.toDownloads() { replaceAll(Screen.Home); push(Downloads) }

/** Where a title is between the server and this phone. */
sealed interface Here {
    data object No : Here
    data object Waiting : Here
    /** [part]: 0 to 1. */
    data class Coming(val part: Float) : Here
    data object Failed : Here
    data object Yes : Here
}

@Composable
fun hereOf(id: String?): Here {
    val off = rememberOffline()
    val all by off.store.saved.collectAsState()
    val r = remember(all, id, off.scope) { off.saved(id) } ?: return Here.No
    if (r.done) return Here.Yes
    if (r.error != null) return Here.Failed
    val now by off.going.collectAsState()
    return now?.takeIf { it.id == id }?.let { Here.Coming(if (it.size > 0) (it.got.toFloat() / it.size).coerceIn(0f, 1f) else 0f) } ?: Here.Waiting
}

@Composable
fun hereText(h: Here): String? = when (h) {
    Here.No -> null
    Here.Waiting -> stringResource(R.string.m_dl_wait)
    is Here.Coming -> "${(h.part * 100).toInt()}%"
    Here.Failed -> stringResource(R.string.m_dl_error)
    Here.Yes -> stringResource(R.string.m_dl_here)
}

fun hereIcon(h: Here): ImageVector = when (h) { Here.Waiting -> Lu.Clock; Here.Failed -> Lu.Alert; Here.Yes -> Lu.Phone; else -> Lu.Download }

fun download(ctx: Context, scope: CoroutineScope, off: Offline, m: Item) {
    scope.launch { if (!off.add(m)) Toast.makeText(ctx, R.string.m_dl_no_file, Toast.LENGTH_LONG).show() }
}

/** A show here: its rule, if it has one, and its episodes. */
private class Row(val show: Item, val rule: Kept?, val eps: List<Saved>, count: Int) {
    /** The next ones to watch by the rule, those watched here without the server left out. */
    val next = rule?.takeIf { it.on }?.let { k -> val mine = eps.associate { it.id to it.item }; window(k.follows.map { mine[it.id] ?: it }, count) }
    val ready = next?.count { n -> eps.any { it.id == n.id && it.done } } ?: 0
}

private fun rows(off: Offline, all: List<Saved>, rules: List<Kept>): List<Row> {
    val eps = all.filter { it.item.type == ItemType.Episode }.groupBy { it.item.showId.orEmpty() }
    return (rules.filter { it.on }.map { it.id } + eps.keys).distinct().map { id ->
        val rule = rules.firstOrNull { it.id == id }
        val mine = eps[id].orEmpty()
        val m = mine.firstOrNull()?.item
        Row(rule?.show ?: Item(id, ItemType.Show, m?.showTitle ?: m?.title.orEmpty(), thumb = m?.showThumb, art = m?.showArt), rule, mine, rule?.let { off.count(it) } ?: 0)
    }.sortedBy { it.show.title }
}

/** Everything on this phone, playing with or without the server; what is on its way, and why it waits. */
@Composable
fun DownloadsPage() {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val off = rememberOffline()
    val everyone by off.store.saved.collectAsState()
    val rules by off.store.shows.collectAsState()
    val online by off.online.collectAsState()
    val all = remember(everyone, off.scope) { everyone.filter { off.mine(it.scope) } }
    val shows = remember(all, rules, off.keepCount) { rows(off, all, rules.filter { off.mine(it.scope) }) }
    val films = all.filter { it.item.type != ItemType.Episode }
    var menu by remember { mutableStateOf<Item?>(null) }
    var keep by remember { mutableStateOf<Item?>(null) }
    val list = rememberLazyListState()
    val top = LocalToTop.current
    LaunchedEffect(top) { if (top > 0) list.animateScrollToItem(0) }

    Column(Modifier.fillMaxSize().padding(top = topBar() + 8.dp)) {
        Txt(stringResource(R.string.m_downloads), 26f, 800, lines = 1, modifier = Modifier.padding(horizontal = 16.dp).height(44.dp).wrapContentHeight().fillMaxWidth())
        if (shows.isEmpty() && films.isEmpty()) { Empty(online); return@Column }
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "space") { Space(all.count { it.done }) }
            if (!online) item(key = "away") { NoServer(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp)) }
            item(key = "now") { Now(off, all) }
            shows.forEach { s ->
                item(key = "s" + s.show.id) { ShowHead(s, { nav.push(Screen.Show(s.show.id)) }) { keep = s.show } }
                items(s.eps, key = { "e" + it.scope + it.id }) { r -> SavedRow(r, episodeText(r.item), online, { nav.push(Screen.Detail(r.id)) }) { menu = r.item } }
            }
            if (films.isNotEmpty()) {
                item(key = "films") { RowHead(stringResource(R.string.m_films), Modifier.padding(top = 22.dp, bottom = 4.dp)) }
                items(films, key = { "f" + it.scope + it.id }) { r -> SavedRow(r, r.item.year?.toString().orEmpty(), online, { nav.push(Screen.Detail(r.id)) }) { menu = r.item } }
            }
        }
    }
    menu?.let { m -> ItemSheet(m, { menu = null }) {} }
    keep?.let { m -> KeepSheet(m, onDismiss = { keep = null }) }
}

@Composable
private fun SavedRow(r: Saved, label: String, online: Boolean, onOpen: () -> Unit, onMore: () -> Unit) {
    val ctx = LocalContext.current
    val m = r.item
    val here = hereOf(r.id)
    EpisodeRow(m, current = false, onPlay = { if (r.done || online) playItem(ctx, m) }, onOpen = onOpen, onMore = onMore, label = label, here = if (here == Here.Yes) Here.No else here,
        more = r.size.takeIf { it > 0 }?.let { iso(sizeText(it)) })
}

@Composable
private fun Empty(online: Boolean) = Column(Modifier.fillMaxSize().padding(horizontal = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Spacer(Modifier.weight(1f))
    Badge(Lu.Download)
    Spacer(Modifier.height(26.dp))
    Txt(stringResource(R.string.m_dl_empty), 22f, 800, line = 1.25f, align = TextAlign.Center)
    Spacer(Modifier.height(10.dp))
    Txt(stringResource(R.string.m_dl_empty_note), 15.5f, color = P.Dim, line = 1.55f, align = TextAlign.Center)
    Spacer(Modifier.weight(1.4f))
    if (!online) NoServer(Modifier.padding(bottom = 16.dp))
}

/** What the downloads take, against what is free. */
@Composable
private fun Space(done: Int) {
    val off = rememberOffline()
    var space by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    LaunchedEffect(done) { while (true) { space = withContext(Dispatchers.IO) { off.store.usedBytes() to off.store.freeBytes() }; delay(4_000) } }
    val (used, free) = space ?: (0L to 0L)
    Column(Modifier.padding(horizontal = 16.dp)) {
        Txt(if (space == null) "" else stringResource(R.string.m_dl_space, iso(sizeText(used)), iso(sizeText(free))), 14f, color = P.Dim, lines = 1, modifier = Modifier.fillMaxWidth())
        Bar(if (used + free > 0) used.toFloat() / (used + free) else 0f, Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun Bar(part: Float, modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(5.dp).background(P.Hi, CircleShape)) {
    Box(Modifier.fillMaxWidth(part.coerceIn(0f, 1f)).fillMaxHeight().background(P.Accent, CircleShape))
}

@Composable
private fun Box2(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) =
    Row(modifier.fillMaxWidth().background(P.Surface, RoundedCornerShape(18.dp)).padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically, content = content)

/** The server isn't there: said once, small, since everything here works without it. */
@Composable
private fun NoServer(modifier: Modifier) {
    val off = rememberOffline()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    Box2(modifier) {
        Ico(Lu.WifiOff, 22.dp, P.Dim)
        Txt(stringResource(R.string.m_dl_away), 13.5f, color = P.Body, line = 1.45f, modifier = Modifier.weight(1f).padding(horizontal = 14.dp))
        if (busy) Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Spinner(size = 20.dp) }
        else IconBtn(Lu.Refresh, stringResource(R.string.retry), { busy = true; scope.launch { off.look(force = true); busy = false } }, iconSize = 20.dp)
    }
}

/** The download going on, or what holds up the next one. */
@Composable
private fun Now(off: Offline, all: List<Saved>) {
    val going by off.going.collectAsState()
    val halt by off.halt.collectAsState()
    val preparing by off.preparing.collectAsState()
    var paused by remember { mutableStateOf(off.paused) }
    val left = all.filter { !it.done && it.error == null }
    val g = going?.takeIf { x -> left.any { it.id == x.id } }
    val m = (left.firstOrNull { it.id == g?.id } ?: left.firstOrNull() ?: all.firstOrNull { it.id == preparing })?.item ?: return
    // Before Android 14 the screen going dark would soon stop them
    if (!goesOnAway && (g != null || left.isEmpty())) KeepScreenOn()
    Box2(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp)) {
        Column(Modifier.weight(1f).padding(vertical = 2.dp)) {
            val stop = if (paused) Halt.Paused else halt
            Txt(stringResource(when {
                left.isEmpty() -> R.string.m_dl_subs
                g != null -> R.string.m_dl_now
                else -> when (stop) {
                    Halt.NoServer -> R.string.m_dl_halt_server
                    Halt.NoWifi -> R.string.m_dl_halt_wifi
                    Halt.NoSpace -> R.string.m_dl_halt_space
                    Halt.Paused -> R.string.m_dl_halt_paused
                    null -> R.string.m_dl_wait
                }
            }), 12.5f, 600, if (g == null && stop == Halt.NoSpace) P.Bad else P.Accent, lines = 1, modifier = Modifier.fillMaxWidth())
            Txt(listOfNotNull(iso(cardTitle(m)), if (m.type == ItemType.Episode) episodeText(m) else null).joinToString(" · "), 16f, 600, lines = 1, modifier = Modifier.padding(top = 2.dp).fillMaxWidth())
            if (g != null) {
                Bar(if (g.size > 0) g.got.toFloat() / g.size else 0f, Modifier.padding(top = 8.dp, bottom = 6.dp, end = 8.dp))
                Txt("${iso(sizeText(g.got))} / ${iso(sizeText(g.size))}", 13f, color = P.Dim, lines = 1, ltr = true, modifier = Modifier.fillMaxWidth())
                if (!goesOnAway) Txt(stringResource(R.string.m_dl_open), 13f, color = P.Dim, line = 1.45f, modifier = Modifier.padding(top = 6.dp).fillMaxWidth())
            }
        }
        if (left.isEmpty()) Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Spinner(size = 20.dp) }
        else IconBtn(if (paused) Lu.Play else Lu.Pause, stringResource(if (paused) R.string.m_dl_resume else R.string.m_dl_halt_paused), { paused = !paused; off.paused = paused }, back = P.Hi, iconSize = 18.dp)
    }
}

@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
}

@Composable
private fun ShowHead(s: Row, onOpen: () -> Unit, onKeep: () -> Unit) =
    Row(Modifier.padding(top = 18.dp).fillMaxWidth().tap(onClick = onOpen).padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        ServerImage(s.show.posterPath, 300, 450, Modifier.size(40.dp, 60.dp).clip(RoundedCornerShape(8.dp)))
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Txt(s.show.title, 18f, 700, lines = 1, content = true, modifier = Modifier.fillMaxWidth())
            val next = s.next
            Txt(when {
                next == null -> episodesText(s.eps.size)
                next.isEmpty() -> stringResource(R.string.m_keep_none_left)
                else -> stringResource(R.string.m_keep_state, s.ready, next.size)
            }, 13.5f, color = if (next != null && s.ready == next.size) P.Soft else P.Dim, lines = 1, modifier = Modifier.fillMaxWidth())
        }
        IconBtn(Lu.Sliders, stringResource(R.string.m_keep), onKeep, tint = P.Dim, iconSize = 20.dp)
    }

/** Offline mode in a menu, of [show] or of one [season]: the switch works at once, the row opens the rest ([onOpen]). [name]: beside another such row. */
@Composable
private fun OfflineRow(show: Item, season: Item?, name: String, onOpen: () -> Unit) {
    val ctx = LocalContext.current
    val off = rememberOffline()
    val scope = LocalContextScope.current
    val rules by off.store.shows.collectAsState()
    val all by off.store.saved.collectAsState()
    val online by off.online.collectAsState()
    val rule = remember(rules) { off.show(show.id) }
    if (!online && rule == null) return
    val on = rule?.on == true && rule.season == season?.id
    val next = remember(rule, all, off.keepCount) { rule?.takeIf { on }?.let { k -> Row(show, k, all.filter { it.item.showId == show.id && off.mine(it.scope) }, off.count(k)) } }
    SheetRow(Lu.Phone, name, onOpen, detail = when {
        next?.next == null -> stringResource(R.string.m_keep_switch, off.keepCount)
        next.next.isEmpty() -> stringResource(R.string.m_keep_none_left)
        else -> stringResource(R.string.m_keep_state, next.ready, next.next.size)
    }, end = {
        Toggle(on, Modifier.semantics { contentDescription = name }) {
            scope.launch { if (!off.keep(show, if (on) 0 else Kept.BY_SETTING, season?.id)) Toast.makeText(ctx, R.string.m_dl_no_file, Toast.LENGTH_LONG).show() }
        }
    })
}

/**
 * A show's downloads: offline mode (the next episodes of the show or of one season always on the phone), the season on
 * its page ([season]), all of it, and off the phone. [only]: opened for that season, so offline mode begins with it.
 */
@Composable
fun KeepSheet(show: Item, season: Item? = null, only: Boolean = false, onDismiss: () -> Unit) {
    val app = LocalContextApp()
    val ctx = LocalContext.current
    val off = rememberOffline()
    val scope = LocalContextScope.current // the sheet closes, and the request goes on
    val rules by off.store.shows.collectAsState()
    val all by off.store.saved.collectAsState()
    val online by off.online.collectAsState()
    val rule = remember(rules) { off.show(show.id) }
    val here = remember(all) { all.filter { it.item.showId == show.id && off.mine(it.scope) } }
    // What was chosen here, at once; the rule follows
    var chosen by remember { mutableStateOf<Boolean?>(null) }
    val on = chosen ?: (rule?.on == true)
    var number by remember { mutableIntStateOf(rule?.keep?.takeIf { it != 0 } ?: Kept.BY_SETTING) }
    var among by remember { mutableStateOf(if (rule?.on == true) rule.season else season?.id?.takeIf { only }) }
    var remove by remember { mutableStateOf(false) }
    val eps by load(show.id) { app.requireServer().episodes(show.id) }
    val children by load("seasons " + show.id) { app.requireServer().children(show.id) }
    val free by produceState(Long.MAX_VALUE) { value = withContext(Dispatchers.IO) { off.store.freeBytes() - Fetcher.RESERVE } }
    val setting = off.keepCount
    val n = if (number == Kept.BY_SETTING) setting else number

    fun say(ok: Boolean) { if (!ok) Toast.makeText(ctx, R.string.m_dl_no_file, Toast.LENGTH_LONG).show() }
    fun apply(turnOn: Boolean = on) {
        chosen = turnOn
        val (count, part) = (if (turnOn) number else 0) to among
        scope.launch { val ok = off.keep(show, count, part); if (!ok) chosen = null; say(ok) }
    }
    if (remove) { RemoveSheet(show.title, onDismiss) { off.removeShow(show.id) }; return }
    val list = eps?.getOrNull().orEmpty()
    val seasons = children?.getOrNull() ?: rule?.seasons.orEmpty()
    fun size(some: List<Item>) = some.sumOf { it.version?.sizeBytes ?: 0 }
    @Composable fun whole(name: String, some: List<Item>) {
        val more = some.filter { e -> here.none { it.id == e.id } }
        val fits = size(more) <= free
        val detail = if (more.isEmpty()) stringResource(if (some.all { e -> here.any { it.id == e.id && it.done } }) R.string.m_dl_here else R.string.m_dl_wait)
            else listOfNotNull(episodesText(more.size), if (!fits) stringResource(R.string.m_dl_halt_space) else size(more).takeIf { it > 0 }?.let { stringResource(R.string.m_keep_size, iso(sizeText(it))) }).joinToString(" · ")
        SheetRow(if (more.isEmpty()) Lu.CheckCircle else Lu.Download, name, {
            if (more.isNotEmpty() && fits) { scope.launch { say(off.addAll(show, some)) }; onDismiss() }
        }, detail = detail)
    }
    Sheet(onDismiss) {
        SheetTitle(show.title.ifEmpty { rule?.show?.title.orEmpty() }, content = true)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            if (online || rule != null) SheetRow(Lu.Phone, stringResource(R.string.m_keep), { apply(!on) }, end = { Toggle(on) }, detail = listOfNotNull(stringResource(R.string.m_keep_switch, n),
                size(window(seasons.firstOrNull { it.id == among }?.let { ofSeason(list, it) } ?: list, n)).takeIf { it > 0 }?.let { stringResource(R.string.m_keep_size, iso(sizeText(it))) }).joinToString(" · "))
            if (on) {
                if (seasons.size > 1) LazyRow(Modifier.padding(vertical = 6.dp), rememberLazyListState(seasons.indexOfFirst { it.id == among }.coerceAtLeast(0)),
                    contentPadding = PaddingValues(horizontal = 22.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Pill(stringResource(R.string.m_keep_whole), { among = null; apply() }, selected = among == null) }
                    items(seasons, key = { it.id }) { s -> Pill(seasonName(s), { among = s.id; apply() }, selected = among == s.id, content = true) }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Txt(stringResource(R.string.m_keep_count), 16.5f, modifier = Modifier.fillMaxWidth())
                        Txt(stringResource(if (number == Kept.BY_SETTING) R.string.m_keep_by_setting else R.string.m_keep_own), 13f, color = P.Dim, modifier = Modifier.fillMaxWidth())
                    }
                    Stepper(n, { number = if (it == setting) Kept.BY_SETTING else it }) { if (chosen != false) apply() } // it leaves with the switch, which said off
                }
                Txt(stringResource(R.string.m_keep_note), 13.5f, color = P.Dim, line = 1.5f, modifier = Modifier.padding(horizontal = 22.dp, vertical = 6.dp).fillMaxWidth())
            }
            if (online && list.isNotEmpty()) {
                SheetLine()
                val part = season?.let { ofSeason(list, it) }.orEmpty()
                if (part.isNotEmpty() && part.size < list.size) whole(seasonText(season!!), part)
                whole(stringResource(R.string.m_dl_show), list)
            }
            if (here.isNotEmpty()) { SheetLine(); SheetRow(Lu.Trash, stringResource(R.string.m_dl_remove), { remove = true }, danger = true, detail = episodesText(here.size)) }
        }
    }
}

/**
 * − n +, in this order in every language; held down it runs. [onSet] comes only when the finger has rested, or on
 * leaving: on the way down to a number and up again nothing is deleted.
 */
@Composable
fun Stepper(n: Int, onChange: (Int) -> Unit, range: IntRange = 1..30, onSet: () -> Unit) {
    val now by rememberUpdatedState(n)
    val change by rememberUpdatedState(onChange)
    val set by rememberUpdatedState(onSet)
    var touched by remember { mutableIntStateOf(0) }
    LaunchedEffect(touched) { if (touched > 0) { delay(900); touched = 0; set() } }
    DisposableEffect(Unit) { onDispose { if (touched > 0) set() } }
    fun step(by: Int) { val to = now + by; if (to in range) { change(to); touched++ } }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepBtn(Lu.Minus, stringResource(R.string.m_keep_fewer), n > range.first) { step(-1) }
            Txt("$n", 22f, 700, line = 1.1f, align = TextAlign.Center, modifier = Modifier.width(48.dp))
            StepBtn(Lu.Plus, stringResource(R.string.m_keep_more), n < range.last) { step(1) }
        }
    }
}

@Composable
private fun StepBtn(icon: ImageVector, desc: String, can: Boolean, onStep: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val held by touch.collectIsPressedAsState()
    val step by rememberUpdatedState(onStep)
    var ran by remember { mutableStateOf(false) }
    LaunchedEffect(held) { if (held) { ran = false; delay(450); ran = true; while (true) { step(); delay(110) } } }
    Box(Modifier.size(42.dp).clip(CircleShape).background(P.Hi).clickable(touch, LocalIndication.current, role = Role.Button) { if (!ran) step() }, contentAlignment = Alignment.Center) {
        Ico(icon, 20.dp, if (can) P.Text else P.Faint, desc = desc)
    }
}

/** The word for one is not the word for many. */
@Composable
private fun episodesText(n: Int) = if (n == 1) stringResource(R.string.m_one_episode) else stringResource(R.string.episodes_count, n)

@Composable
private fun seasonName(s: Item) = s.index?.takeIf { it > 0 }?.let { stringResource(R.string.season_n, it) } ?: s.title

@Composable
private fun keepName(s: Item) = s.index?.takeIf { it > 0 }?.let { stringResource(R.string.m_keep_season, it) } ?: "${stringResource(R.string.m_keep)} · ${iso(s.title)}"

@Composable
private fun seasonText(s: Item) = s.index?.takeIf { it > 0 }?.let { stringResource(R.string.m_dl_season, it) } ?: "${stringResource(R.string.m_dl_get)} · ${iso(s.title)}"

/** A title's download button: downloads it, or shows how far it got and opens what can be done with it ([onHere]). */
@Composable
fun HereButton(m: Item, here: Here, onHere: () -> Unit, size: Dp = 40.dp) {
    val ctx = LocalContext.current
    val off = rememberOffline()
    val scope = LocalContextScope.current
    val desc = hereText(here) ?: stringResource(R.string.m_dl_get)
    if (here !is Here.Coming) { IconBtn(hereIcon(here), desc, { if (here == Here.No) download(ctx, scope, off, m) else onHere() }, size = size, iconSize = 20.dp,
        tint = when (here) { Here.No -> P.Dim; Here.Failed -> P.Bad; else -> P.Accent }); return }
    val (back, front) = P.Faint to P.Accent
    Box(Modifier.size(size).tap(CircleShape, onClick = onHere).semantics { contentDescription = desc }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(20.dp)) {
            val w = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round)
            drawArc(back, 0f, 360f, false, style = w); drawArc(front, -90f, 360f * here.part.coerceAtLeast(0.03f), false, style = w)
        }
    }
}

@Composable
private fun RemoveSheet(title: String, onDismiss: () -> Unit, onGo: () -> Unit) =
    ConfirmSheet(title, stringResource(R.string.m_dl_remove_note), stringResource(R.string.menu_delete), onDismiss, onGo)

/**
 * What can be done with a title's copy on this phone, as rows of its sheet. A choice closes it ([onDone]), or opens one of its own ([onKeep]: of
 * the show, or of the season given; [onRemove]). [season]: the one on the show's page.
 */
@Composable
fun PhoneRows(m: Item, season: Item? = null, onKeep: (Item?) -> Unit, onRemove: () -> Unit, onDone: () -> Unit) {
    val off = rememberOffline()
    val ctx = LocalContext.current
    val scope = LocalContextScope.current
    val online by off.online.collectAsState()
    if (m.type == ItemType.Show) {
        OfflineRow(m, null, stringResource(if (season != null) R.string.m_keep_show else R.string.m_keep)) { onKeep(null) }
        if (season != null) OfflineRow(m, season, keepName(season)) { onKeep(season) }
        if (online) SheetRow(Lu.Download, stringResource(R.string.m_dl_get), { onKeep(null) })
        return
    }
    if (m.type == ItemType.Season) {
        val app = LocalContextApp()
        if (m.parentId == null) return
        OfflineRow(showOf(m), m, keepName(m)) { onKeep(m) }
        if (online) SheetRow(Lu.Download, seasonText(m), {
            onDone()
            scope.launch {
                val ok = runCatching { off.addAll(showOf(m), app.requireServer().children(m.id)) }.getOrDefault(false)
                if (!ok) Toast.makeText(ctx, R.string.m_dl_no_file, Toast.LENGTH_LONG).show()
            }
        })
        return
    }
    if (m.type != ItemType.Movie && m.type != ItemType.Episode) return
    val here = hereOf(m.id)
    if (m.type == ItemType.Episode && m.showId != null) OfflineRow(showOf(m), null, stringResource(R.string.m_keep_show)) { onKeep(null) }
    if (here == Here.No) { if (online) SheetRow(Lu.Download, stringResource(R.string.m_dl_get), { download(ctx, scope, off, m); onDone() }); return }
    if (here == Here.Failed) SheetRow(Lu.Refresh, stringResource(R.string.retry), { off.retry(m.id); onDone() }, detail = hereText(here))
    // One that a show's rule brought would only come back: the rule is changed instead
    if (off.saved(m.id)?.byHand == false && off.show(m.showId)?.on == true) return
    SheetRow(Lu.Trash, stringResource(R.string.m_dl_remove), onRemove, detail = if (here == Here.Failed) null else hereText(here))
}

/** The [PhoneRows] of [m], and the sheets they open, on their own: for the download button of a title's page. */
@Composable
fun HereSheet(m: Item, onDismiss: () -> Unit) {
    val nav = LocalNav.current
    var next by remember { mutableStateOf<String?>(null) }
    when (next) {
        "keep" -> KeepOf(m, null, onDismiss)
        "remove" -> { val off = rememberOffline(); RemoveSheet(m.title, onDismiss) { off.remove(m.id) } }
        else -> Sheet(onDismiss) {
            SheetTitle(m.title, content = true)
            PhoneRows(m, onKeep = { next = "keep" }, onRemove = { next = "remove" }, onDone = onDismiss)
            SheetRow(Lu.Download, stringResource(R.string.m_dl_go), { onDismiss(); nav.toDownloads() })
        }
    }
}

/** [KeepSheet] from the menu of a show, a season or an episode. */
@Composable
fun KeepOf(m: Item, season: Item?, onDismiss: () -> Unit) = KeepSheet(showOf(m), season, only = season != null, onDismiss = onDismiss)

/** The show of a season or an episode, as far as it knows it. */
private fun showOf(m: Item) = if (m.type == ItemType.Show) m else if (m.type == ItemType.Season) Item(m.parentId.orEmpty(), ItemType.Show, m.parentTitle.orEmpty()) else Item(m.showId.orEmpty(), ItemType.Show, m.showTitle.orEmpty(), thumb = m.showThumb, art = m.showArt)
