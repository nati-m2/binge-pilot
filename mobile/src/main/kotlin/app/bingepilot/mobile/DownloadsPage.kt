package app.bingepilot.mobile

import android.content.Context
import android.os.Build
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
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

/** Once, with the first download: without it they still come down, but nothing says so outside the app. */
private fun askNotify(ctx: Context, off: Offline) {
    if (Build.VERSION.SDK_INT < 33 || off.memo.notifyAsked) return
    off.memo.notifyAsked = true
    ctx.activity()?.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 0)
}

fun download(ctx: Context, scope: CoroutineScope, off: Offline, m: Item) {
    askNotify(ctx, off)
    scope.launch { if (!off.add(m)) Toast.makeText(ctx, R.string.m_dl_no_file, Toast.LENGTH_LONG).show() }
}

/** A show here: its rule, if it has one, and its episodes. */
private class Row(val show: Item, val rule: Kept?, val eps: List<Saved>, count: Int) {
    /** The next ones to watch by the rule, those watched here without the server left out. */
    val next = rule?.takeIf { it.on }?.let { k -> val mine = eps.associate { it.id to it.item }; window(k.order.map { mine[it.id] ?: it }, count) }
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
            }
        }
        if (left.isEmpty()) Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Spinner(size = 20.dp) }
        else IconBtn(if (paused) Lu.Play else Lu.Pause, stringResource(if (paused) R.string.m_dl_resume else R.string.m_dl_halt_paused), { paused = !paused; off.paused = paused }, back = P.Hi, iconSize = 18.dp)
    }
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

/**
 * A show's downloads: offline mode (its next episodes always on the phone), the season on its page ([season]), all of
 * it, and off the phone.
 */
@Composable
fun KeepSheet(show: Item, season: Item? = null, onDismiss: () -> Unit) {
    val app = LocalContextApp()
    val ctx = LocalContext.current
    val off = rememberOffline()
    val scope = LocalContextScope.current // the sheet closes, and the request goes on
    val rules by off.store.shows.collectAsState()
    val all by off.store.saved.collectAsState()
    val online by off.online.collectAsState()
    val rule = remember(rules) { off.show(show.id) }
    val here = remember(all) { all.filter { it.item.showId == show.id && off.mine(it.scope) } }
    var on by remember { mutableStateOf(rule?.on == true) }
    var number by remember { mutableIntStateOf(rule?.keep?.takeIf { it != 0 } ?: Kept.BY_SETTING) }
    var sheet by remember { mutableStateOf<String?>(null) }
    val eps by load(show.id) { app.requireServer().episodes(show.id) }
    val free by produceState(Long.MAX_VALUE) { value = withContext(Dispatchers.IO) { off.store.freeBytes() - Fetcher.RESERVE } }
    val setting = off.keepCount
    val n = if (number == Kept.BY_SETTING) setting else number

    fun say(ok: Boolean) { if (!ok) Toast.makeText(ctx, R.string.m_dl_no_file, Toast.LENGTH_LONG).show() }
    fun choose(turnOn: Boolean, count: Int) {
        on = turnOn; number = count
        if (turnOn) askNotify(ctx, off)
        scope.launch { val ok = off.keep(show, if (turnOn) count else 0); if (!ok) on = false; say(ok) }
    }
    if (sheet == "remove") { RemoveSheet(show.title, onDismiss) { off.removeShow(show.id) }; return }
    if (sheet == "number") {
        NumberSheet(stringResource(R.string.m_keep_count), number, { sheet = null }, stringResource(R.string.m_keep_by_setting, setting)) { choose(true, it) }
        return
    }
    val list = eps?.getOrNull().orEmpty()
    /** What of [some] is still to come: how many episodes and how much room, null when it is all here or on its way. */
    @Composable fun left(some: List<Item>): String? {
        val new = some.filter { e -> here.none { it.id == e.id } }.ifEmpty { return null }
        val size = new.sumOf { it.version?.sizeBytes ?: 0 }
        return listOfNotNull(episodesText(new.size), when { size == 0L -> null; size > free -> stringResource(R.string.m_dl_halt_space); else -> stringResource(R.string.m_keep_size, iso(sizeText(size))) }).joinToString(" · ")
    }
    fun fits(some: List<Item>) = some.filter { e -> here.none { it.id == e.id } }.sumOf { it.version?.sizeBytes ?: 0 } <= free
    @Composable fun whole(name: String, some: List<Item>) {
        val more = left(some)
        SheetRow(if (more == null) Lu.CheckCircle else Lu.Download, name, {
            if (more != null && fits(some)) { askNotify(ctx, off); scope.launch { say(off.addAll(show, some)) }; onDismiss() }
        }, detail = more ?: stringResource(if (some.all { e -> here.any { it.id == e.id && it.done } }) R.string.m_dl_here else R.string.m_dl_wait))
    }
    Sheet(onDismiss) {
        SheetTitle(show.title, content = true)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            if (online || rule != null) SheetRow(Lu.Phone, stringResource(R.string.m_keep), { choose(!on, number) }, detail = listOfNotNull(stringResource(R.string.m_keep_switch, n),
                window(list, n).sumOf { it.version?.sizeBytes ?: 0 }.takeIf { it > 0 }?.let { stringResource(R.string.m_keep_size, iso(sizeText(it))) }).joinToString(" · "), end = { Toggle(on) })
            if (on) {
                SheetRow(Lu.Sliders, stringResource(R.string.m_keep_count), { sheet = "number" }, detail = if (number == Kept.BY_SETTING) stringResource(R.string.m_keep_by_setting, setting) else "$number", end = { Ico(Lu.Next, 18.dp, P.Dim) })
                Txt(stringResource(R.string.m_keep_note), 13.5f, color = P.Dim, line = 1.5f, modifier = Modifier.padding(horizontal = 22.dp, vertical = 6.dp).fillMaxWidth())
            }
            if (online && list.isNotEmpty()) {
                SheetLine()
                val part = season?.let { s -> list.filter { it.parentId == s.id }.ifEmpty { list.filter { it.parentIndex != null && it.parentIndex == s.index } } }.orEmpty()
                if (part.isNotEmpty() && part.size < list.size) whole(seasonText(season!!), part)
                whole(stringResource(R.string.m_dl_show), list)
            }
            if (here.isNotEmpty()) { SheetLine(); SheetRow(Lu.Trash, stringResource(R.string.m_dl_remove), { sheet = "remove" }, danger = true, detail = episodesText(here.size)) }
        }
    }
}

/** How many episodes offline mode keeps: a number, or [setting], which says "as in Settings". A choice closes the sheet. */
@Composable
fun NumberSheet(title: String, selected: Int, onDismiss: () -> Unit, setting: String? = null, onPick: (Int) -> Unit) = Sheet(onDismiss) {
    fun pick(n: Int) { onPick(n); onDismiss() }
    SheetTitle(title)
    if (setting != null) SheetRow(null, setting, { pick(Kept.BY_SETTING) }, on = selected == Kept.BY_SETTING)
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        KEEP_COUNTS.chunked(5).forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                line.forEach { n ->
                    val on = n == selected
                    Box(Modifier.weight(1f).height(52.dp).background(if (on) P.Accent else P.Hi, RoundedCornerShape(14.dp)).tap(RoundedCornerShape(14.dp)) { pick(n) }
                        .semantics { this.selected = on }, contentAlignment = Alignment.Center) { Txt("$n", 17f, 600, if (on) P.OnAccent else P.Text) }
                }
            }
        }
    }
}
private val KEEP_COUNTS = (1..10) + listOf(12, 15, 20, 25, 30)

/** The word for one is not the word for many. */
@Composable
private fun episodesText(n: Int) = if (n == 1) stringResource(R.string.m_one_episode) else stringResource(R.string.episodes_count, n)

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

/** What can be done with a title's copy on this phone, as rows of its sheet. A choice closes it ([onDone]), or opens one of its own ([onKeep], [onRemove]). */
@Composable
fun PhoneRows(m: Item, onKeep: () -> Unit, onRemove: () -> Unit, onDone: () -> Unit) {
    val off = rememberOffline()
    val ctx = LocalContext.current
    val scope = LocalContextScope.current
    val online by off.online.collectAsState()
    if (m.type == ItemType.Show) { if (online || off.show(m.id) != null) SheetRow(Lu.Download, stringResource(R.string.m_dl_get), onKeep); return }
    if (m.type == ItemType.Season) {
        val app = LocalContextApp()
        if (online && m.parentId != null) SheetRow(Lu.Download, seasonText(m), {
            askNotify(ctx, off); onDone()
            scope.launch {
                val ok = runCatching { off.addAll(Item(m.parentId!!, ItemType.Show, m.parentTitle.orEmpty()), app.requireServer().children(m.id)) }.getOrDefault(false)
                if (!ok) Toast.makeText(ctx, R.string.m_dl_no_file, Toast.LENGTH_LONG).show()
            }
        })
        return
    }
    if (m.type != ItemType.Movie && m.type != ItemType.Episode) return
    val here = hereOf(m.id)
    if (here == Here.No) { if (online) SheetRow(Lu.Download, stringResource(R.string.m_dl_get), { download(ctx, scope, off, m); onDone() }); return }
    if (here == Here.Failed) SheetRow(Lu.Refresh, stringResource(R.string.retry), { off.retry(m.id); onDone() }, detail = hereText(here))
    // One that a show's rule brought would only come back: the rule is changed instead
    if (off.saved(m.id)?.byHand == false && off.show(m.showId)?.on == true) SheetRow(Lu.Phone, stringResource(R.string.m_keep), onKeep, detail = hereText(here))
    else SheetRow(Lu.Trash, stringResource(R.string.m_dl_remove), onRemove, detail = if (here == Here.Failed) null else hereText(here))
}

/** The [PhoneRows] of [m], and the sheets they open, on their own: for the download button of a title's page. */
@Composable
fun HereSheet(m: Item, onDismiss: () -> Unit) {
    val nav = LocalNav.current
    var next by remember { mutableStateOf<String?>(null) }
    when (next) {
        "keep" -> KeepSheet(showOf(m), onDismiss = onDismiss)
        "remove" -> { val off = rememberOffline(); RemoveSheet(m.title, onDismiss) { off.remove(m.id) } }
        else -> Sheet(onDismiss) {
            SheetTitle(m.title, content = true)
            PhoneRows(m, { next = "keep" }, { next = "remove" }, onDismiss)
            SheetRow(Lu.Download, stringResource(R.string.m_dl_go), { onDismiss(); nav.toDownloads() })
        }
    }
}

/** The show of an episode, as far as the episode knows it. */
fun showOf(m: Item) = if (m.type == ItemType.Show) m else Item(m.showId.orEmpty(), ItemType.Show, m.showTitle.orEmpty(), thumb = m.showThumb, art = m.showArt)
