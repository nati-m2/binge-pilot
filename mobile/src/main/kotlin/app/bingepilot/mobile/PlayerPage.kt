package app.bingepilot.mobile

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.player.PlaybackEngine
import app.bingepilot.player.PlayerController
import app.bingepilot.player.SyncRing
import app.bingepilot.ui.LocalServer
import app.bingepilot.ui.Spinner
import app.bingepilot.ui.formatDuration
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/** What the player's screen asks of its window. */
interface PlayerWindow {
    /** The whole screen for the picture, whichever way the phone is held. */
    val full: Boolean
    /** Shown as a small window over other apps: only the picture. */
    val small: Boolean
    /** Can go on as a small window. */
    val canShrink: Boolean
    /** Touch is off, and the screen doesn't turn. */
    var locked: Boolean
    /** The picture fills the screen, its edges cut. */
    var fill: Boolean
    /** 0..1 */
    var brightness: Float
    var volume: Float
    fun turn(on: Boolean)
    fun shrink()
    fun retry()
}

private val Ink = Color(0xFF0F1115)
private val Light = Color(0xFFEDEDED)
private val Soft = Color(0xFFCDD1D7)
private val PlateColor = Color(0x8C0F1115)

/**
 * The player. Upright: the picture on top, and under it the controls and what comes next. On its side: the picture,
 * with the controls over it; a panel opens beside it. [video] is one view all along, so turning never interrupts it.
 */
@Composable
fun PlayerPage(video: android.view.View, player: PlayerController, win: PlayerWindow) {
    val ui = player.ui
    val panel = ui.panel.value
    val top = topBar()
    val touch = rememberTouch(player, win)
    BoxWithConstraints(Modifier.fillMaxSize().background(if (win.small) Color.Black else P.Bg)) {
        val w = maxWidth; val h = maxHeight
        val wide = win.full || w > h
        val panelW = (w / 2).coerceAtMost(400.dp)
        val beside = wide && panel != null && !win.small
        val upright = !wide && !win.small
        val videoH = (w * 9f / 16f).coerceAtMost(h * 0.45f)
        // Drawn for a large phone; on a smaller one the controls shrink with it, so they cover no more of the picture
        val k = (h / 412.dp).coerceIn(0.8f, 1f) * 0.92f
        SideEffect { player.subLiftBy = if (wide) (104.dp * k / h - 0.08f).coerceIn(0f, 0.3f) else 0f }
        if (upright) {
            Glow(player.item?.takeIf { it.id == ui.currentKey.value }?.wide(), top + videoH + 288.dp, 0.35f)
            Box(Modifier.fillMaxWidth().height(top + videoH).background(Color.Black))
        } else Box(Modifier.fillMaxSize().background(Color.Black))
        AndroidView({ video }, when {
            // As high as the film itself: the subtitles stay on it
            beside -> Modifier.align(Alignment.CenterStart).width(w - panelW).height(((w - panelW) / player.item.shape()).coerceAtMost(h))
            upright -> Modifier.padding(top = top).fillMaxWidth().height(videoH)
            else -> Modifier.fillMaxSize()
        })
        if (win.small) return@BoxWithConstraints
        val side = maxOf(28.dp, cutout() + 6.dp)
        if (upright) {
            Box(Modifier.padding(top = top).fillMaxWidth().height(videoH)) { UprightPicture(player, win, touch) }
            Box(Modifier.padding(top = top + videoH).fillMaxSize()) {
                UnderPicture(player, Modifier.fillMaxSize())
                if (panel != null) UprightPanel(player, panel)
            }
        } else if (beside) {
            Box(Modifier.align(Alignment.CenterStart).width(w - panelW).fillMaxHeight()) {
                Notices(player, wide = true, side = 26.dp)
                Failed(player, win)
                IconBtn(Lu.X, stringResource(R.string.close), { player.closePanel() }, Modifier.padding(start = side - 10.dp, top = 14.dp), glass = true)
                if (panel == "subsearch") SubDelay(player, Modifier.align(Alignment.BottomCenter).padding(start = side, end = 36.dp, bottom = 28.dp))
            }
            SidePanel(player, win, panel!!, Modifier.align(Alignment.CenterEnd).width(panelW))
        } else Wide(player, win, touch, k, w, h, side)
    }
}

private fun Item?.shape(): Float {
    val v = this?.version; val w = v?.width ?: 0; val h = v?.height ?: 0
    return if (w > 0 && h > 0) (w.toFloat() / h).coerceIn(1.33f, 2.4f) else 16f / 9f
}

/** The camera's side of a phone lying down. */
@Composable
private fun cutout(): Dp {
    val p = WindowInsets.displayCutout.asPaddingValues()
    return maxOf(p.calculateLeftPadding(LayoutDirection.Ltr), p.calculateRightPadding(LayoutDirection.Ltr))
}

// ---- On its side ----

@Composable
private fun BoxScope.Wide(player: PlayerController, win: PlayerWindow, touch: Touch, k: Float, w: Dp, h: Dp, side: Dp) {
    val ui = player.ui
    val scrubbing = ui.scrubMs.value != null
    val memo = rememberMemo()
    var hints by remember { mutableStateOf(!memo.gesturesSeen) }
    if (win.locked) { Locked(win); Notices(player, wide = true, side = side); Failed(player, win); return }

    Box(Modifier.fillMaxSize().touch(touch, true))
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density * k, d.fontScale)) { Controls(player, win, w / k, h / k, side / k) }
    Notices(player, wide = true, side = side)
    // The controls are away then, and the way back with them
    if (ui.error.value) IconBtn(Lu.Back, stringResource(R.string.back), { player.leave() }, Modifier.align(Alignment.TopStart).padding(start = side - 10.dp, top = 14.dp), glass = true)
    Failed(player, win)
    TouchEcho(touch)
    if (hints && ui.playing.value) Hints { hints = false; memo.gesturesSeen = true }
}

/** Over the picture, in a density of their own: all of them together a little smaller or larger. */
@Composable
private fun BoxScope.Controls(player: PlayerController, win: PlayerWindow, w: Dp, h: Dp, side: Dp) {
    val ui = player.ui
    val scrubbing = ui.scrubMs.value != null
    val shown by animateFloatAsState(if ((ui.overlay.value || scrubbing) && !ui.error.value) 1f else 0f, tween(180), label = "controls")
    if (shown > 0.01f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = shown }) {
        val rest by animateFloatAsState(if (scrubbing) 0f else 1f, tween(160), label = "rest")
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = rest }.background(Brush.verticalGradient(
            0f to Color(0xAD000000), 0.28f to Color(0x1F000000), 0.74f to Color(0x2E000000), 1f to Color(0xD1000000))))
        if (rest < 1f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - rest }.background(Brush.verticalGradient(
            0f to Color(0x73000000), 0.5f to Color(0x73000000), 1f to Color(0xDB000000))))
        if (rest > 0.01f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = rest }) {
            WideTop(player, win, side)
            Row(Modifier.align(Alignment.Center).offset(y = (-6).dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Absolute.spacedBy(if (w > 700.dp) 52.dp else 32.dp)) { Buttons(player, ends = ui.isEpisode.value, endSize = 52.dp) }
            Times(player, Modifier.align(Alignment.BottomCenter).padding(start = side, end = side, bottom = 77.dp), Light, 14f)
            WideBottom(player, win, Modifier.align(Alignment.BottomCenter).padding(start = side, end = side, bottom = 8.dp), w)
        }
        val y by animateFloatAsState(if (scrubbing) 99f else 65f, tween(160), label = "bar")
        Timeline(player, Modifier.align(Alignment.BottomCenter).padding(horizontal = side).offset(y = (20f - y).dp))
        if (scrubbing) {
            Ends(ui.timeMs.value, ui.durationMs.value, Modifier.align(Alignment.BottomCenter).padding(start = side, end = side, bottom = 58.dp))
            ScrubPreview(player, Modifier.fillMaxWidth().padding(horizontal = 16.dp), (h * 0.41f).coerceAtMost(169.dp), side - 16.dp, (h * 0.126f))
        }
    }
    SkipPill(player, Modifier.align(Alignment.BottomEnd).padding(end = side, bottom = if (ui.overlay.value) 116.dp else 36.dp))
}

@Composable
private fun BoxScope.WideTop(player: PlayerController, win: PlayerWindow, side: Dp) {
    val m = player.item
    Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(start = side, end = side, top = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        IconBtn(Lu.Back, stringResource(R.string.back), { player.leave() }, Modifier.offset(x = (-15).dp), size = 52.dp, iconSize = 22.dp)
        Column(Modifier.weight(1f).offset(x = (-12).dp)) {
            Txt(m?.let { if (it.type == ItemType.Episode) it.showTitle ?: it.title else it.title }.orEmpty(), 18f, 700, lines = 1, content = true, modifier = Modifier.fillMaxWidth())
            if (m?.type == ItemType.Episode) Txt("${episodeText(m)} · ${iso(m.title)}", 13f, color = Soft, lines = 1, modifier = Modifier.fillMaxWidth())
        }
        IconBtn(Lu.Unlock, stringResource(R.string.m_lock), { win.locked = true; player.hideOverlay() }, Modifier.offset(x = 15.dp), size = 52.dp, iconSize = 21.dp)
        IconBtn(Lu.Sliders, stringResource(R.string.player_options), { player.openPanel("options") }, Modifier.offset(x = 15.dp), size = 52.dp, iconSize = 21.dp)
    }
}

@Composable
private fun WideBottom(player: PlayerController, win: PlayerWindow, modifier: Modifier, w: Dp) {
    val ui = player.ui
    Row(modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        val words = w > 600.dp
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(if (words) 14.dp else 6.dp)) {
            Labelled(Lu.Captions, stringResource(R.string.subtitles), subsNow(player), words, Modifier.offset(x = (-8).dp)) { player.openSubs() }
            Labelled(Lu.Audio, stringResource(R.string.audio), null, words, Modifier.offset(x = (-8).dp)) { player.openPanel("audio") }
            if (ui.isEpisode.value) Labelled(Lu.Library, stringResource(R.string.episodes), null, words, Modifier.offset(x = (-8).dp)) { player.openPanel("episodes") }
            else if (ui.chapters.value.isNotEmpty()) Labelled(Lu.Images, stringResource(R.string.chapters), null, words, Modifier.offset(x = (-8).dp)) { ui.panel.value = "chapters" }
            Labelled(Lu.Timer, stringResource(R.string.sleep_timer), sleepNow(player), words, Modifier.offset(x = (-8).dp)) { ui.panel.value = "sleep" }
        }
        val left = (ui.durationMs.value - ui.timeMs.value).coerceAtLeast(0)
        if (w > 760.dp && left > 0) Txt(stringResource(R.string.player_ends_at, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(System.currentTimeMillis() + left))),
            13.5f, color = P.Dim, lines = 1, modifier = Modifier.padding(horizontal = 14.dp))
        IconBtn(Lu.Aspect, stringResource(R.string.m_fill), { win.fill = !win.fill }, Modifier.offset(x = 14.dp).semantics { selected = win.fill }, size = 48.dp, iconSize = 22.dp,
            tint = if (win.fill) P.Accent else P.Text)
        IconBtn(if (win.full) Lu.Minimize else Lu.Maximize, stringResource(R.string.m_upright), { win.turn(false) }, Modifier.offset(x = 14.dp), size = 48.dp, iconSize = 20.dp)
    }
}

/** The subtitles' language, or null when there are none. */
@Composable
private fun subsNow(player: PlayerController): String? {
    val ui = player.ui
    val id = ui.subId.value
    if (id == PlaybackEngine.NONE) return null
    return ui.subTracks.value.firstOrNull { it.first == id }?.second?.substringBefore(" (")?.substringBefore(" · ")?.takeIf { it.length <= 14 }
}

@Composable
private fun sleepNow(player: PlayerController): String? = when (val m = player.sleepMinutes) {
    0 -> null
    PlayerController.SLEEP_END -> stringResource(R.string.on)
    else -> stringResource(R.string.minutes_n, m)
}

@Composable
private fun Labelled(icon: ImageVector, text: String, state: String?, words: Boolean, modifier: Modifier, onClick: () -> Unit) =
    Row(modifier.height(48.dp).tap(RoundedCornerShape(12.dp), onClick = onClick).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Ico(icon, 21.dp, desc = text)
        if (words) Txt(text, 14.5f, 500, lines = 1)
        if (words && state != null) Txt(state, 13f, 500, P.Accent, lines = 1)
    }

// ---- The parts both have ----

/** Back 10 seconds, play, ahead 10 seconds; at the [ends] the previous and next episode. Left to right in every language. */
@Composable
private fun RowScope.Buttons(player: PlayerController, ends: Boolean, endSize: Dp) {
    val ui = player.ui
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        if (ends) IconBtn(Lu.SkipBack, stringResource(R.string.m_previous), { player.previous() }, size = endSize, iconSize = 25.dp)
        Jump(player, -10)
        val playing = ui.playing.value
        Box(Modifier.size(70.dp).background(Light, CircleShape).tap(CircleShape) { player.togglePause() }, contentAlignment = Alignment.Center) {
            if (waiting(player)) Turning(Ink) else Ico(if (playing) Lu.Pause else Lu.Play, 31.dp, Ink, desc = stringResource(if (playing) R.string.m_pause else R.string.play))
        }
        Jump(player, 10)
        if (ends) IconBtn(Lu.SkipForward, stringResource(R.string.next_episode), { player.next() }, Modifier.graphicsLayer { alpha = if (player.nextEp == null) 0.3f else 1f },
            size = endSize, iconSize = 25.dp)
    }
}

@Composable
private fun Jump(player: PlayerController, sec: Int) =
    Box(Modifier.size(54.dp).background(PlateColor, CircleShape).tap(CircleShape) { player.seekTo(player.ui.timeMs.value + sec * 1000L); if (player.ui.overlay.value) player.showOverlay(keepFocus = true) },
        contentAlignment = Alignment.Center) {
        Ico(if (sec < 0) Lu.Back10 else Lu.Ahead10, 33.dp, desc = stringResource(if (sec < 0) R.string.m_back_10 else R.string.m_ahead_10))
        Txt("10", 10f, 700, ltr = true, modifier = Modifier.offset(y = 1.3.dp))
    }

/** Loading or seeking for longer than a moment. */
@Composable
private fun waiting(player: PlayerController): Boolean {
    var long by remember { mutableStateOf(false) }
    val on = player.ui.buffering.value
    LaunchedEffect(on) { if (on) { delay(400); long = true } else long = false }
    return long && on
}

@Composable
private fun Turning(color: Color) {
    val turn by rememberInfiniteTransition(label = "spin").animateFloat(0f, 360f,
        infiniteRepeatable(tween(900, easing = LinearEasing)), label = "turn")
    Canvas(Modifier.size(34.dp)) { drawArc(color, turn, 270f, false, style = Stroke(3.5.dp.toPx(), cap = StrokeCap.Round)) }
}

/** Where it is and how much is left, above or under the bar. */
@Composable
private fun Times(player: PlayerController, modifier: Modifier, color: Color, size: Float) {
    val ui = player.ui
    val t = ui.scrubMs.value ?: ui.timeMs.value; val d = ui.durationMs.value
    TwoTimes(formatDuration(t), "-" + formatDuration((d - t).coerceAtLeast(0)), modifier, color, size)
}

@Composable private fun Ends(from: Long, to: Long, modifier: Modifier) = TwoTimes(formatDuration(from), formatDuration(to), modifier, Light, 14f)

@Composable
private fun TwoTimes(a: String, b: String, modifier: Modifier, color: Color, size: Float) = Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Absolute.SpaceBetween) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Txt(a, size, 600, color, ltr = true); Txt(b, size, 600, color, ltr = true)
    }
}

/** What is at the finger: the picture there, the time, how far it is from now and the chapter's name. */
@Composable
private fun ScrubPreview(player: PlayerController, modifier: Modifier, height: Dp, inset: Dp, top: Dp) {
    val ui = player.ui
    val at = ui.scrubMs.value ?: return
    val dur = ui.durationMs.value.coerceAtLeast(1)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(modifier) {
            val pw = height * 16f / 9f
            val x = (inset + (maxWidth - inset * 2) * (at.toFloat() / dur).coerceIn(0f, 1f) - pw / 2).coerceIn(0.dp, (maxWidth - pw).coerceAtLeast(0.dp))
            Column(Modifier.offset(x = x).width(pw).padding(top = top), horizontalAlignment = Alignment.CenterHorizontally) {
                val img = ui.preview.value
                Box(Modifier.size(pw, height)) {
                    if (img != null) Image(img, null, Modifier.fillMaxSize().shadow(24.dp, RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp))
                        .border(2.dp, Color(0xE6FFFFFF), RoundedCornerShape(14.dp)), contentScale = ContentScale.Crop)
                }
                ScrubTime(player, Modifier.padding(top = 12.dp))
            }
        }
    }
}

@Composable
private fun ScrubTime(player: PlayerController, modifier: Modifier = Modifier) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    val ui = player.ui
    val at = ui.scrubMs.value ?: return@Column
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.Absolute.spacedBy(6.dp)) {
        val by = at - ui.timeMs.value
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Txt(formatDuration(at), 26f, 800, line = 1f, ltr = true)
            Txt((if (by < 0) "−" else "+") + formatDuration(kotlin.math.abs(by)), 15f, 600, P.Soft, line = 1.2f, ltr = true)
        }
    }
    ui.chapters.value.lastOrNull { it.startMs <= at }?.let { Txt(it.title, 13.5f, color = Soft, lines = 1, content = true, align = TextAlign.Center, modifier = Modifier.padding(top = 6.dp)) }
}

/** Skip intro, credits or on to the next episode; a ring empties while it is about to happen by itself, and a press stops that. */
@Composable
private fun SkipPill(player: PlayerController, modifier: Modifier) {
    val ui = player.ui
    val label = ui.skip.value ?: return
    val left = ui.skipLeft.value
    Row(modifier.height(44.dp).background(Light, RoundedCornerShape(22.dp)).tap(RoundedCornerShape(22.dp)) { player.skip() }
        .padding(start = 18.dp, end = if (left != null) 10.dp else 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (left == null) Ico(Lu.SkipOutline, 18.dp, Ink)
        Txt(stringResource(if (left != null) R.string.skipping_in else label), 15f, 700, Ink, lines = 1)
        if (left != null) {
            val sweep by animateFloatAsState(360f * left, tween(300, easing = LinearEasing), label = "countdown")
            Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize().padding(1.5.dp)) {
                    val st = Stroke(3.dp.toPx(), cap = StrokeCap.Round)
                    drawArc(Ink.copy(alpha = 0.18f), 0f, 360f, false, style = st)
                    drawArc(Ink, -90f, -sweep, false, style = st)
                }
                Txt("${ui.skipSecs.value}", 12f, 700, Ink, ltr = true)
            }
        }
    }
}

/** What tells about itself: loading, an error, the subtitles' work, a short notice, the file's numbers. */
@Composable
private fun BoxScope.Notices(player: PlayerController, wide: Boolean, side: Dp) {
    val ui = player.ui
    val controls = ui.overlay.value && ui.panel.value == null && wide
    if (!controls && !ui.error.value && waiting(player)) Spinner(Modifier.align(Alignment.Center))
    if (ui.offline.value && !ui.error.value) Txt(stringResource(R.string.player_offline), 14f, 500, align = TextAlign.Center,
        modifier = Modifier.align(if (wide) Alignment.Center else Alignment.TopCenter).padding(top = if (wide) 130.dp else 12.dp, start = side + 50.dp, end = side + 50.dp)
            .background(Color(0xD90F1115), RoundedCornerShape(18.dp)).padding(horizontal = 16.dp, vertical = 9.dp))
    AnimatedVisibility(ui.syncProgress.value != null, Modifier.align(AbsoluteAlignment.TopLeft).absolutePadding(left = side, top = if (controls) 56.dp else 16.dp),
        enter = fadeIn(), exit = fadeOut()) { SyncRing(ui) }
    val seq = ui.osdSeqState.value
    LaunchedEffect(seq) { if (seq > 0) { delay(ui.osdMs); ui.osd.value = null } }
    ui.osd.value?.let { t ->
        Txt(t, 14f, 500, align = TextAlign.Center, modifier = Modifier.align(Alignment.TopCenter).padding(top = if (wide) 56.dp else 12.dp, start = side + 50.dp, end = side + 50.dp)
            .background(Color(0xD90F1115), RoundedCornerShape(18.dp)).padding(horizontal = 16.dp, vertical = 9.dp))
    }
    ui.stats.value?.let { lines ->
        Column(Modifier.align(AbsoluteAlignment.TopLeft).absolutePadding(left = if (wide) side else 0.dp, top = if (controls) 54.dp else 0.dp).background(Color(0xB3000000), RoundedCornerShape(10.dp)).padding(10.dp)) {
            lines.forEach { Txt(it, if (wide) 11f else 8.5f, color = Light, ltr = true, line = 1.4f, align = TextAlign.Left) }
        }
    }
}

/** Playback failed for good: say so, and offer another try from the same place. */
@Composable
private fun BoxScope.Failed(player: PlayerController, win: PlayerWindow) {
    if (player.ui.error.value) Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Txt(stringResource(R.string.player_error), 17f, 600, align = TextAlign.Center)
        Pill(stringResource(R.string.retry), { win.retry() }, icon = Lu.Refresh)
    }
}

/** Touch is off: one press shows the button that turns it on again. */
@Composable
private fun BoxScope.Locked(win: PlayerWindow) {
    var ask by remember { mutableIntStateOf(1) }
    LaunchedEffect(ask) { if (ask > 0) { delay(3000); ask = 0 } }
    Box(Modifier.fillMaxSize().touchAnywhere { ask++ })
    AnimatedVisibility(ask > 0, Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp), enter = fadeIn(), exit = fadeOut()) {
        Row(Modifier.height(46.dp).background(Light, RoundedCornerShape(23.dp)).tap(RoundedCornerShape(23.dp)) { win.locked = false }.padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Ico(Lu.Lock, 18.dp, Ink)
            Txt(stringResource(R.string.m_unlock), 15.5f, 700, Ink)
        }
    }
}

// ---- Upright ----

@Composable
private fun BoxScope.UprightPicture(player: PlayerController, win: PlayerWindow, touch: Touch) {
    val ui = player.ui
    Box(Modifier.fillMaxSize().touch(touch, false))
    val scrubbing = ui.scrubMs.value != null
    AnimatedVisibility(ui.overlay.value && !scrubbing, enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize()) {
            IconBtn(Lu.Down, stringResource(if (win.canShrink) R.string.m_shrink else R.string.close), { if (win.canShrink) win.shrink() else player.leave() },
                Modifier.align(Alignment.TopStart).padding(8.dp), glass = true)
            IconBtn(Lu.Maximize, stringResource(R.string.m_full), { win.turn(true) }, Modifier.align(Alignment.BottomEnd).padding(8.dp), glass = true, iconSize = 20.dp)
        }
    }
    if (scrubbing) {
        Box(Modifier.fillMaxSize().background(Color(0x99000000)))
        val img = ui.preview.value
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            if (img != null) Image(img, null, Modifier.padding(bottom = 10.dp).size(214.dp, 120.dp).clip(RoundedCornerShape(12.dp))
                .border(2.dp, Color(0xE6FFFFFF), RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
            ScrubTime(player)
        }
    }
    SkipPill(player, Modifier.align(Alignment.BottomStart).padding(8.dp))
    Notices(player, wide = false, side = 12.dp)
    Failed(player, win)
    TouchEcho(touch)
}

@Composable
private fun UnderPicture(player: PlayerController, modifier: Modifier) {
    val ui = player.ui
    val key = ui.currentKey.value
    val m = player.item?.takeIf { it.id == key || key.isEmpty() }
    BoxWithConstraints(modifier) {
        val room = maxHeight
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp)) {
                val over = m?.let { if (it.type == ItemType.Episode) "${iso(it.showTitle.orEmpty())} · ${episodeText(it)}" else it.year?.toString() }
                Txt(over.orEmpty(), 14f, color = P.Dim, lines = 1, modifier = Modifier.fillMaxWidth())
                Txt(m?.title.orEmpty(), 24f, 800, lines = 2, line = 1.2f, content = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(22.dp))
                Box(Modifier.fillMaxWidth().height(4.dp), contentAlignment = Alignment.Center) { Timeline(player, Modifier.requiredHeight(40.dp)) }
                Times(player, Modifier.padding(top = 12.dp), P.Dim, 13f)
                Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = if (ui.isEpisode.value) Arrangement.Absolute.SpaceBetween else Arrangement.Absolute.spacedBy(34.dp, Alignment.CenterHorizontally)) {
                    Buttons(player, ends = ui.isEpisode.value, endSize = 44.dp)
                }
                Row(Modifier.fillMaxWidth().padding(top = 26.dp)) {
                    Under(Lu.Captions, stringResource(R.string.subtitles)) { player.openSubs() }
                    Under(Lu.Audio, stringResource(R.string.audio)) { player.openPanel("audio") }
                    Under(Lu.Timer, sleepNow(player) ?: stringResource(R.string.sleep_timer), on = player.sleepMinutes != 0) { ui.panel.value = "sleep" }
                    Under(Lu.Sliders, stringResource(R.string.player_options)) { player.openPanel("options") }
                }
            }
            Next(player, m, room)
        }
    }
}

@Composable
private fun RowScope.Under(icon: ImageVector, text: String, on: Boolean = false, onClick: () -> Unit) =
    Column(Modifier.weight(1f).tap(RoundedCornerShape(14.dp), onClick = onClick).padding(vertical = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.height(30.dp), contentAlignment = Alignment.Center) { Ico(icon, 23.dp, if (on) P.Accent else P.Text) }
        Txt(text, 12.5f, color = if (on) P.Accent else Soft, lines = 1, align = TextAlign.Center)
    }

/** Under the controls: the season from the next episode on, or a film's chapters, or what it is about. */
@Composable
private fun Next(player: PlayerController, m: Item?, room: Dp) {
    if (m == null) return
    val ui = player.ui
    val server = LocalServer.current
    val season by produceState(emptyList<Item>(), m.parentId, m.id) {
        value = if (m.type != ItemType.Episode) emptyList() else m.parentId?.let { id -> runCatching { server?.children(id) }.getOrNull() }.orEmpty()
    }
    val chapters = ui.chapters.value
    var more by remember { mutableStateOf<Item?>(null) }
    val next = player.nextEp
    val eps = listOfNotNull(next?.let { n -> season.firstOrNull { it.id == n.id } ?: n }) + season.filter { it.id != m.id && it.id != next?.id }
    if (eps.isEmpty() && chapters.isEmpty()) {
        m.summary?.let { Txt(it, 15f, color = P.Body, line = 1.55f, content = true, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 34.dp, bottom = 24.dp + bottomBar()).fillMaxWidth()) }
        return
    }
    Column(Modifier.padding(top = 42.dp).fillMaxWidth().heightIn(min = (room - 336.dp).coerceAtLeast(0.dp))
        .background(P.Panel, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)).padding(top = 20.dp, bottom = 12.dp + bottomBar())) {
        Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Head(stringResource(if (eps.isEmpty()) R.string.chapters else R.string.episodes), Modifier.weight(1f))
            if (eps.isNotEmpty()) Txt(stringResource(R.string.season_n, m.parentIndex ?: 0), 14f, color = P.Dim)
        }
        if (eps.isEmpty()) chapters.forEach { ChapterRow(player, it) }
        else eps.forEach { e -> EpisodeRow(e, false, { player.switchTo(e, e.resumeMs ?: 0) }, { player.switchTo(e, e.resumeMs ?: 0) }, { more = e },
            label = if (e.id == next?.id) stringResource(R.string.m_up_next) else null) }
    }
    more?.let { ItemSheet(it, { more = null }) {} }
}
