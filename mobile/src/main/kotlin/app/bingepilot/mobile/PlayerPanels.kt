package app.bingepilot.mobile

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.bingepilot.R
import app.bingepilot.player.ChapterMark
import app.bingepilot.player.PanelItem
import app.bingepilot.player.PlaybackEngine
import app.bingepilot.player.PlayerController
import app.bingepilot.ui.Ic
import app.bingepilot.ui.ServerImage
import app.bingepilot.ui.formatDuration

private val PADDING = 20.dp

/** Beside the picture of a phone on its side. */
@Composable
fun SidePanel(player: PlayerController, win: PlayerWindow, panel: String, modifier: Modifier) {
    val off = remember { Animatable(1f) }
    LaunchedEffect(Unit) { off.animateTo(0f, tween(200)) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column(modifier.fillMaxHeight().graphicsLayer { translationX = size.width * off.value * if (rtl) -1 else 1 }
        .background(P.Panel, RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp)).clip(RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp)).touchAnywhere {}) {
        PanelBody(player, panel, close = false, win)
    }
}

/** Under the picture of a phone held upright, which goes on in view. */
@Composable
fun BoxScope.UprightPanel(player: PlayerController, panel: String) {
    val off = remember { Animatable(1f) }
    LaunchedEffect(Unit) { off.animateTo(0f, tween(220)) }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - off.value }.background(Color(0xA8050608)).touchAnywhere { player.closePanel() })
    // The subtitles' list needs the room; a few choices take what they need
    val tall = panel == "subsearch" || panel == "episodes" || panel == "chapters"
    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().then(if (tall) Modifier.fillMaxHeight() else Modifier).graphicsLayer { translationY = size.height * off.value }
        .background(P.Panel, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)).clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)).touchAnywhere {}) {
        PanelBody(player, panel, close = true)
        if (panel == "subsearch") {
            Box(Modifier.fillMaxWidth().height(1.dp).background(P.Line))
            SubDelay(player, Modifier.padding(start = PADDING, end = PADDING, top = 12.dp, bottom = 12.dp))
        }
        Spacer(Modifier.height(bottomBar() + if (tall) 0.dp else 12.dp))
    }
}

@Composable
private fun ColumnScope.PanelBody(player: PlayerController, panel: String, close: Boolean, win: PlayerWindow? = null) {
    val ui = player.ui
    val title = stringResource(when (panel) {
        "subsearch" -> R.string.subtitles; "subdelay" -> R.string.sub_delay; "audio" -> R.string.audio; "episodes" -> R.string.episodes
        "chapters" -> R.string.chapters; "sleep" -> R.string.sleep_timer; else -> R.string.player_options
    })
    Row(Modifier.fillMaxWidth().padding(start = PADDING, end = if (close) 10.dp else PADDING, top = if (close) 10.dp else 16.dp).height(if (close) 44.dp else 28.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(title, 20f, 700, lines = 1, line = 1.2f, modifier = Modifier.weight(1f))
        if (panel == "subsearch") SubsSwitch(player)
        if (close) IconBtn(Lu.X, stringResource(R.string.close), { player.closePanel() }, Modifier.padding(start = 6.dp), tint = P.Dim)
    }
    when (panel) {
        "subsearch" -> Subtitles(player)
        "subdelay" -> SubDelay(player, Modifier.padding(PADDING))
        "episodes" -> {
            val eps = ui.panelItems.value.filterIsInstance<PanelItem.Episode>()
            val at = rememberLazyListState((eps.indexOfFirst { it.current } - 1).coerceAtLeast(0))
            Txt(ui.panelTitle.value, 13.5f, color = P.Dim, lines = 1, content = true, modifier = Modifier.padding(start = PADDING, end = PADDING, top = 2.dp, bottom = 8.dp).fillMaxWidth())
            LazyColumn(Modifier.weight(1f), at, contentPadding = PaddingValues(bottom = 16.dp)) {
                items(eps.size) { i -> val e = eps[i]
                    val go = { if (!e.current) { ui.panel.value = null; player.switchTo(e.m, e.m.resumeMs ?: 0) } }
                    EpisodeRow(e.m, e.current, go, go, null)
                }
            }
        }
        "chapters" -> {
            val all = ui.chapters.value
            val now = remember { all.indexOfLast { it.startMs <= ui.timeMs.value } }
            LazyColumn(Modifier.weight(1f).padding(top = 10.dp), rememberLazyListState((now - 1).coerceAtLeast(0)), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(all.size) { ChapterRow(player, all[it]) }
            }
        }
        "sleep" -> Rows {
            listOf(0, 15, 30, 60, 90, PlayerController.SLEEP_END).forEach { m ->
                item { SheetRow(null, when (m) { 0 -> stringResource(R.string.off); PlayerController.SLEEP_END -> stringResource(R.string.sleep_end_item); else -> stringResource(R.string.minutes_n, m) },
                    { player.setSleep(m); player.closePanel() }, on = player.sleepMinutes == m) }
            }
        }
        else -> {
            // One list, as the TV's window has it: the audio tracks are its first part
            val items = ui.panelItems.value
            val second = items.withIndex().filter { it.value is PanelItem.Header }.getOrNull(1)?.index ?: items.size
            val delay = stringResource(R.string.sub_delay) // has its place in the subtitles
            val shown = if (panel == "audio") items.subList(0, second).filterIsInstance<PanelItem.Choice>() else items.drop(second).filterNot { it is PanelItem.Choice && it.label == delay }
            Rows {
                shown.forEach { item { OptionRow(it) } }
                // What a pinch does, for those who don't know it
                if (win != null && panel == "options") item { SheetRow(null, stringResource(R.string.m_fill), { win.fill = !win.fill; player.closePanel() },
                    detail = stringResource(if (win.fill) R.string.on else R.string.off)) }
            }
        }
    }
}

@Composable
private fun ColumnScope.Rows(content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) =
    LazyColumn(Modifier.weight(1f, fill = false), contentPadding = PaddingValues(top = 8.dp, bottom = 10.dp), content = content)

@Composable
private fun OptionRow(it: PanelItem) = when (it) {
    is PanelItem.Header -> Txt(it.text, 13f, 600, P.Accent, modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 2.dp).fillMaxWidth())
    is PanelItem.Note -> Txt(it.text, 13f, color = P.Dim, modifier = Modifier.padding(horizontal = 22.dp, vertical = 4.dp).fillMaxWidth())
    is PanelItem.Choice -> SheetRow(null, it.label, it.run, on = it.selected, detail = it.detail, content = true)
    else -> {}
}

@Composable
fun ChapterRow(player: PlayerController, c: ChapterMark) {
    val now = player.ui.timeMs.value.let { it >= c.startMs && it < c.endMs }
    Row(Modifier.fillMaxWidth().background(if (now) P.Accent.copy(alpha = 0.10f) else Color.Transparent).tap { player.seekTo(c.startMs) }.padding(horizontal = 16.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        ServerImage(c.thumb, 336, 189, Modifier.size(112.dp, 63.dp).clip(RoundedCornerShape(9.dp)))
        Column(Modifier.weight(1f)) {
            Txt(c.title, 15.5f, 600, lines = 2, content = true, modifier = Modifier.fillMaxWidth())
            Txt(formatDuration(c.startMs), 13f, color = if (now) P.Accent else P.Dim, modifier = Modifier.padding(top = 2.dp).fillMaxWidth())
        }
    }
}

// ---- Subtitles ----

/** Off, or back to the one that was on. */
@Composable
private fun SubsSwitch(player: PlayerController) {
    val ui = player.ui
    val id = ui.subId.value
    var last by remember { mutableIntStateOf(id) }
    if (id != PlaybackEngine.NONE) last = id
    val name = stringResource(R.string.subtitles)
    Toggle(id != PlaybackEngine.NONE, Modifier.semantics { contentDescription = name }) {
        if (id != PlaybackEngine.NONE) player.subWin.selectSub(PlaybackEngine.NONE)
        else {
            val back = ui.subTracks.value.let { all -> all.firstOrNull { it.first == last } ?: all.firstOrNull() }
            // None to go back to: SubPilot's button finds one
            if (back != null) player.subWin.selectSub(back.first)
            else ui.panelItems.value.firstOrNull { it is PanelItem.Choice && it.card }?.let { (it as PanelItem.Choice).run() }
        }
        player.subWin.refreshSubPanel()
    }
}

@Composable
private fun ColumnScope.Subtitles(player: PlayerController) {
    val win = player.subWin
    val items = player.ui.panelItems.value // drawn again on each change of page too
    val pages = win.subPages()
    val names = LocalConfiguration.current.locales[0]
    if (pages.size > 1) {
        val many = pages.size > 4
        Row(Modifier.padding(start = PADDING, end = PADDING, top = 14.dp).fillMaxWidth().background(P.Hi, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp))
            .then(if (many) Modifier.horizontalScroll(rememberScrollState()) else Modifier).padding(3.dp)) {
            pages.forEach { p ->
                val on = p == win.subLang
                Box((if (many) Modifier.widthIn(min = 84.dp) else Modifier.weight(1f)).height(34.dp).background(if (on) P.Text else Color.Transparent, RoundedCornerShape(10.dp))
                    .tap(RoundedCornerShape(10.dp), role = Role.Tab) { if (!on) { win.pickBaseFor = null; win.openSubSearch(p) } }.padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                    Txt(if (p == win.PILOT) "SubPilot" else java.util.Locale.forLanguageTag(p).getDisplayLanguage(names).ifBlank { p }, 14.5f, 600,
                        if (on) P.Bg else Color(0xFFCDD1D7), lines = 1, align = TextAlign.Center)
                }
            }
        }
    }
    val at = rememberLazyListState()
    LaunchedEffect(win.subLang) { at.scrollToItem(0) }
    LazyColumn(Modifier.weight(1f), at, contentPadding = PaddingValues(start = PADDING, end = PADDING, top = 12.dp, bottom = 14.dp)) {
        // "Off" is the switch on top
        itemsIndexed(items.filterNot { it is PanelItem.Choice && it.action }) { i, it ->
            when (it) {
                is PanelItem.Header -> Txt(it.text, 12.5f, color = P.Dim, modifier = Modifier.padding(top = if (i == 0) 0.dp else 12.dp, bottom = 4.dp).fillMaxWidth())
                is PanelItem.Note -> Txt(it.text, 12.5f, color = P.Dim, modifier = Modifier.padding(vertical = 6.dp).fillMaxWidth())
                is PanelItem.Choice -> if (it.card) PilotCard(it) else SubRow(it)
                else -> {}
            }
        }
    }
}

/** What is on screen, or what SubPilot is doing or can do, and its one button. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PilotCard(c: PanelItem.Choice) {
    val tint = when (c.tone) { 1 -> P.Warn; 2 -> P.Bad; else -> P.Accent }
    Column(Modifier.fillMaxWidth().background(tint.copy(alpha = 0.10f), RoundedCornerShape(14.dp)).padding(horizontal = 13.dp, vertical = 11.dp)) {
        c.head?.let { Txt(it, 12.5f, 600, tint, modifier = Modifier.padding(bottom = 2.dp).fillMaxWidth()) }
        Txt(c.label, 15.5f, 600, lines = 3, content = true, modifier = Modifier.fillMaxWidth())
        c.detail?.let { Txt(it, 13f, color = P.Dim, modifier = Modifier.padding(top = 3.dp).fillMaxWidth()) }
        val facts = c.facts.mapNotNull { f -> f.text()?.let { f to it } }
        if (facts.isNotEmpty()) FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            facts.forEach { (f, t) -> FactChip(f, t) }
        }
        c.button?.let { b ->
            Box(Modifier.padding(top = 11.dp).fillMaxWidth().height(40.dp).background(tint, RoundedCornerShape(12.dp)).tap(RoundedCornerShape(12.dp), onClick = c.run), contentAlignment = Alignment.Center) {
                Txt(b, 14.5f, 700, if (c.tone == 0) P.OnAccent else P.Bg, lines = 1)
            }
        }
    }
}

@Composable
private fun FactChip(f: PanelItem.Fact, text: String) {
    val (back, ink) = when (f.look) {
        PanelItem.Look.Good, PanelItem.Look.Working -> P.Accent.copy(alpha = 0.16f) to P.Soft
        PanelItem.Look.Warn -> P.Warn.copy(alpha = 0.16f) to P.Warn
        PanelItem.Look.Off -> Color(0x14FFFFFF) to P.Dim
        PanelItem.Look.Plain -> Color(0x14FFFFFF) to P.Text
    }
    Row(Modifier.height(28.dp).background(back, RoundedCornerShape(14.dp)).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Ico(when (f.icon) { Ic.Download -> Lu.Download; Ic.Clock -> Lu.Clock; Ic.Translate -> Lu.Languages; Ic.Film -> Lu.Film; Ic.Server -> Lu.Server; else -> f.icon }, 15.dp, ink)
        Txt(text, 12.5f, 500, ink, lines = 1)
    }
}

/** A file: SubPilot's list numbers them in its order, the others say where they come from. */
@Composable
private fun SubRow(c: PanelItem.Choice) {
    val number = c.tag?.toIntOrNull()
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).tap(RoundedCornerShape(10.dp), onClick = c.run).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val ink = if (c.selected) P.OnAccent else P.Dim
        Box(Modifier.size(24.dp).background(if (c.selected) P.Accent else P.Hi, CircleShape), contentAlignment = Alignment.Center) {
            when {
                number != null -> Txt("$number", 13f, 700, ink)
                c.selected -> Ico(Lu.CheckBold, 14.dp, ink)
                else -> Ico(if (c.tag == "↓") Lu.Download else Lu.Captions, 14.dp, ink)
            }
        }
        Column(Modifier.weight(1f)) {
            Txt(c.label, 14.5f, 500, lines = 2, content = true, line = 1.3f, modifier = Modifier.fillMaxWidth())
            val more = listOfNotNull(c.tag.takeIf { number == null && it != "↓" }, c.detail?.takeIf { it.isNotEmpty() }).joinToString(" · ")
            if (more.isNotEmpty()) Txt(more, 12.5f, color = if (c.selected) P.Soft else if (c.dim) P.Bad else P.Dim, lines = 2, modifier = Modifier.fillMaxWidth())
        }
        val alt = c.altRun
        if (alt != null) Box(Modifier.height(34.dp).background(P.Hi, RoundedCornerShape(10.dp)).tap(RoundedCornerShape(10.dp), onClick = alt).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            Txt(c.alt.orEmpty(), 13f, 600, P.Accent, lines = 1)
        }
    }
}

/** Earlier or later by a tenth of a second, more while held. */
@Composable
fun SubDelay(player: PlayerController, modifier: Modifier) = Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    val ms = player.ui.subTotalMs()
    Txt(stringResource(R.string.sub_delay), 14f, color = P.Dim, lines = 1, modifier = Modifier.weight(1f, fill = false))
    if (ms != 0L) Txt(stringResource(R.string.sub_delay_reset), 14f, 500, P.Accent, lines = 1, modifier = Modifier.padding(start = 6.dp).tap(RoundedCornerShape(8.dp)) {
        (player.delayItems().firstOrNull { it is PanelItem.Choice } as? PanelItem.Choice)?.run?.invoke()
        player.subWin.refreshSubPanel()
    }.padding(horizontal = 8.dp, vertical = 6.dp))
    Spacer(Modifier.weight(1f))
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Step(Lu.Minus, stringResource(R.string.m_earlier)) { player.subDelay(-100) }
            Txt(stringResource(R.string.m_seconds, "\u2066" + "%.1f".format(java.util.Locale.US, ms / 1000f).let { if (ms > 0) "+$it" else it } + "\u2069"), 16f, 700, lines = 1, content = true, align = TextAlign.Center,
                modifier = Modifier.widthIn(min = 64.dp))
            Step(Lu.Plus, stringResource(R.string.m_later)) { player.subDelay(100) }
        }
    }
}

@Composable
private fun Step(icon: ImageVector, name: String, onStep: () -> Unit) {
    val step by rememberUpdatedState(onStep)
    Box(Modifier.size(38.dp).background(P.Hi, CircleShape).held { step() }.semantics { contentDescription = name }, contentAlignment = Alignment.Center) { Ico(icon, 18.dp) }
}
