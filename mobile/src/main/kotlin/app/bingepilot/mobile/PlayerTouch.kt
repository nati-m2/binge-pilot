package app.bingepilot.mobile

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.bingepilot.R
import app.bingepilot.player.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * What a finger on the picture does: one tap shows or hides the controls, a double tap at a side jumps 10 seconds (each
 * tap after it 10 more), up and down changes the brightness (left) or the volume (right), a pinch fills the screen.
 */
@Stable
class Touch(private val player: PlayerController, private val win: PlayerWindow, private val scope: CoroutineScope) {
    /** A running jump: seconds so far, negative back. */
    var jump by mutableIntStateOf(0); private set
    /** The side being dragged and its value 0..1; null: none. */
    var level by mutableStateOf<Pair<Boolean, Float>?>(null); private set
    private var side = 0
    private var at = 0L
    private var single: Job? = null
    private var clear: Job? = null
    private var gone: Job? = null

    fun tap(x: Float, now: Long) {
        val s = if (x < 0.38f) -1 else if (x > 0.62f) 1 else 0
        val again = s != 0 && s == side && now - at < DOUBLE_MS
        val more = s != 0 && jump != 0 && (jump > 0) == (s > 0)
        side = s; at = now
        single?.cancel()
        if (again || more) {
            jump += s * 10
            player.seekTo(player.ui.timeMs.value + s * 10_000L)
            clear?.cancel(); clear = scope.launch { delay(700); jump = 0 }
        } else single = scope.launch {
            if (s != 0) delay(DOUBLE_MS)
            if (player.ui.overlay.value) player.hideOverlay() else player.showOverlay(keepFocus = true)
        }
    }

    fun drag(left: Boolean, by: Float) {
        gone?.cancel()
        // Kept here between moves: the phone's own volume has few steps
        val v = ((level?.takeIf { it.first == left }?.second ?: if (left) win.brightness else win.volume) + by).coerceIn(0f, 1f)
        level = left to v
        if (left) win.brightness = v else win.volume = v
    }

    fun dragEnd() { gone?.cancel(); gone = scope.launch { delay(500); level = null } }
    fun pinch(zoom: Float) { if (zoom > 1.08f) win.fill = true else if (zoom < 0.93f) win.fill = false }

    private companion object { const val DOUBLE_MS = 280L }
}

@Composable
fun rememberTouch(player: PlayerController, win: PlayerWindow): Touch { val scope = rememberCoroutineScope(); return remember(player, win) { Touch(player, win, scope) } }

/** [all]: also the drags and the pinch, which need the whole screen. */
fun Modifier.touch(t: Touch, all: Boolean) = pointerInput(t, all) {
    val edge = 24.dp.toPx()
    awaitEachGesture {
        val down = awaitFirstDown()
        var mode = 0 // 1: a drag, 2: a pinch, 3: nothing of ours
        var zoom = 1f; var y = down.position.y; var up = 0L
        while (true) {
            val e = awaitPointerEvent()
            if (all && mode != 1 && e.changes.count { it.pressed } >= 2) { mode = 2; zoom *= e.calculateZoom(); e.changes.forEach { it.consume() } }
            val c = e.changes.firstOrNull { it.id == down.id }
            if (c != null && mode < 2) {
                val by = c.position - down.position
                if (mode == 0 && by.getDistance() > viewConfiguration.touchSlop) {
                    // Not from the very edge: that is the system's
                    mode = if (all && abs(by.y) > abs(by.x) && down.position.y in edge..size.height - edge) 1 else 3
                    y = c.position.y
                }
                if (mode == 1) { t.drag(down.position.x < size.width / 2, (y - c.position.y) / (size.height * 0.7f)); y = c.position.y; c.consume() }
            }
            if (e.changes.none { it.pressed }) { up = e.changes.first().uptimeMillis; break }
        }
        when (mode) {
            0 -> if (up - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) t.tap(down.position.x / size.width, up)
            1 -> t.dragEnd()
            2 -> t.pinch(zoom)
        }
    }
}

fun Modifier.touchAnywhere(onDown: () -> Unit) = pointerInput(Unit) { awaitEachGesture { awaitFirstDown(); onDown() } }

/** What the finger just did, where it did it. */
@Composable
fun BoxScope.TouchEcho(t: Touch) {
    val j = t.jump
    if (j != 0) Box(Modifier.align(if (j < 0) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight).fillMaxWidth(0.34f), contentAlignment = Alignment.Center) {
        JumpMark((if (j < 0) "−" else "+") + abs(j))
    }
    t.level?.let { (left, v) ->
        Box(Modifier.align(if (left) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight).padding(horizontal = 56.dp)
            .background(Color(0x990F1115), RoundedCornerShape(24.dp)).padding(horizontal = 16.dp, vertical = 16.dp)) { Level(if (left) Lu.Sun else Lu.Volume, v) }
    }
}

@Composable
private fun JumpMark(text: String) = Box(Modifier.size(104.dp).background(P.Accent.copy(alpha = 0.18f), CircleShape), contentAlignment = Alignment.Center) {
    Box(Modifier.size(72.dp).background(P.Accent.copy(alpha = 0.32f), CircleShape), contentAlignment = Alignment.Center) { Txt(text, 19f, 800, ltr = true) }
}

@Composable
private fun Level(icon: ImageVector, v: Float) = Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Ico(icon, 24.dp)
    Box(Modifier.size(6.dp, 112.dp).background(Color(0x40FFFFFF), RoundedCornerShape(3.dp)), contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(v).background(Color.White, RoundedCornerShape(3.dp)))
    }
}

/** The gestures, shown once over the first film. */
@Composable
fun Hints(onDone: () -> Unit) = Box(Modifier.fillMaxSize().background(Color(0xC708090C)).touchAnywhere(onDone)) {
    Txt(stringResource(R.string.m_gestures), 22f, 800, align = TextAlign.Center, modifier = Modifier.align(Alignment.TopCenter).padding(top = 26.dp))
    @Composable fun words(title: Int, note: Int) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Txt(stringResource(title), 16f, 700, content = true, align = TextAlign.Center)
        Txt(stringResource(note), 13f, color = Color(0xFFC4C9D0), content = true, align = TextAlign.Center)
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.align(Alignment.TopCenter).padding(start = 44.dp, end = 44.dp, top = 88.dp).fillMaxWidth()) {
            @Composable fun part(weight: Float, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.weight(weight).padding(top = if (weight < 1f) 20.dp else 0.dp), horizontalAlignment = Alignment.CenterHorizontally, content = content)
            part(1f) { Level(Lu.Sun, 0.62f); Spacer(Modifier.height(10.dp)); words(R.string.m_brightness, R.string.m_drag) }
            part(0.93f) { JumpMark("−10"); Spacer(Modifier.height(12.dp)); words(R.string.m_double_tap, R.string.m_back_10) }
            part(0.93f) {
                Box(Modifier.size(104.dp).border(2.dp, Color(0x59FFFFFF), CircleShape), contentAlignment = Alignment.Center) { Ico(Lu.MonitorPlay, 32.dp) }
                Spacer(Modifier.height(12.dp)); words(R.string.m_one_tap, R.string.m_one_tap_note)
            }
            part(0.93f) { JumpMark("+10"); Spacer(Modifier.height(12.dp)); words(R.string.m_double_tap, R.string.m_ahead_10) }
            part(1f) { Level(Lu.Volume, 0.45f); Spacer(Modifier.height(10.dp)); words(R.string.m_volume, R.string.m_drag) }
        }
    }
    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp).size(160.dp, 46.dp).background(P.Accent, RoundedCornerShape(14.dp))
        .tap(RoundedCornerShape(14.dp), onClick = onDone), contentAlignment = Alignment.Center) { Txt(stringResource(R.string.m_got_it), 16f, 700, P.OnAccent) }
}

/**
 * The bar of time, left to right in every language, with the chapters as cuts. It is 40dp high to the finger; a touch
 * takes the thumb there and the preview follows it, and playback jumps when the finger lifts.
 */
@Composable
fun Timeline(player: PlayerController, modifier: Modifier = Modifier) {
    val ui = player.ui
    val scrub = ui.scrubMs.value
    val dur = ui.durationMs.value
    val p = if (dur > 0) ((scrub ?: ui.timeMs.value).toFloat() / dur).coerceIn(0f, 1f) else 0f
    val big by animateFloatAsState(if (scrub != null) 1f else 0f, tween(160), label = "thumb")
    val marks = ui.chapterMarks.value
    val accent = P.Accent
    val name = stringResource(R.string.m_position)
    Canvas(modifier.fillMaxWidth().height(40.dp).systemGestureExclusion().semantics {
        contentDescription = name
        progressBarRangeInfo = ProgressBarRangeInfo(p, 0f..1f)
        setProgress { player.seekTo((it * dur).toLong()); true }
    }.pointerInput(player) {
        awaitEachGesture {
            val down = awaitFirstDown(); down.consume()
            if (ui.durationMs.value <= 0) return@awaitEachGesture
            fun to(x: Float) = player.dragTo(((x / size.width).coerceIn(0f, 1f) * ui.durationMs.value).toLong())
            var lifted = false
            try {
                to(down.position.x)
                while (true) {
                    val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (c.changedToUp()) { c.consume(); lifted = true; break }
                    if (c.isConsumed) break
                    c.consume(); to(c.position.x)
                }
            } finally {
                // Paused stays paused: the finger only moved the place
                if (lifted) { player.commitScrub(play = false); if (ui.overlay.value) player.showOverlay(keepFocus = true) } else player.dropScrub()
            }
        }
    }) {
        val h = (4 + 4 * big).dp.toPx(); val y = center.y
        val round = CornerRadius(h / 2)
        drawRoundRect(Color(0x47FFFFFF), Offset(0f, y - h / 2), Size(size.width, h), round)
        drawRoundRect(accent, Offset(0f, y - h / 2), Size(size.width * p, h), round)
        if (dur > 0) marks.forEach { m -> drawRect(Color(0xFF0B0C0F), Offset(size.width * m / dur, y - h / 2 - 1.dp.toPx()), Size(2.dp.toPx(), h + 2.dp.toPx())) }
        val x = size.width * p
        if (big > 0f) drawCircle(accent.copy(alpha = 0.35f * big), (12 + 8 * big).dp.toPx(), Offset(x, y))
        drawCircle(Color.White, (8 + 4 * big).dp.toPx(), Offset(x, y))
    }
}

/** Again and again while it is held, for the subtitles' delay. */
fun Modifier.held(onStep: () -> Unit) = pointerInput(Unit) {
    kotlinx.coroutines.coroutineScope {
        awaitEachGesture {
            awaitFirstDown().consume()
            val job = this@coroutineScope.launch { onStep(); delay(450); while (true) { onStep(); delay(90) } }
            try { while (awaitPointerEvent().changes.any { it.pressed }) {} } finally { job.cancel() }
        }
    }
}
