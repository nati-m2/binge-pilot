package app.bingepilot.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import app.bingepilot.LocalContextApp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Round robin in a row of cards (Settings › Round robin). The end stays an end: the first press past the
 * last card only nudges the row; a second press (still on that card) scrolls back to the first card in sight,
 * and the same backwards.
 */
class RowWrap internal constructor(private val state: LazyListState, private val scope: CoroutineScope) {
    var count = 0
    internal var focused = -1
    internal val first = FocusRequester()
    internal val last = FocusRequester()
    internal val nudge = Animatable(0f)
    /** Set by the first press at an end; any focus change clears it. */
    internal var armed = false

    /** At an end: nudge first, jump on the next press. */
    internal fun atEnd(toLast: Boolean, push: Float) {
        if (armed) { armed = false; jump(toLast) } else { armed = true; bump(push) }
    }

    private fun bump(push: Float) {
        scope.launch {
            nudge.animateTo(push, tween(90))
            nudge.animateTo(0f, spring(dampingRatio = 0.4f, stiffness = 600f))
        }
    }

    private fun jump(toLast: Boolean) {
        scope.launch {
            // Scrolled in sight, so the way back to the start shows
            state.animateScrollToItem(if (toLast) count - 1 else 0)
            // The card is composed after the scroll's layout
            withFrameNanos { }; withFrameNanos { }
            runCatching { (if (toLast) last else first).requestFocus() }
        }
    }
}

@Composable
fun rememberRowWrap(state: LazyListState, count: Int): RowWrap {
    val scope = rememberCoroutineScope()
    return remember(state) { RowWrap(state, scope) }.also { it.count = count }
}

/** On the LazyRow. */
@Composable
fun Modifier.rowWrap(w: RowWrap): Modifier {
    val app = LocalContextApp()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val push = with(androidx.compose.ui.platform.LocalDensity.current) { 18.dp.toPx() }
    return graphicsLayer { translationX = w.nudge.value }.onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown || w.count < 2 || !app.prefs.wrapRows) return@onPreviewKeyEvent false
        val fwd = when (e.key) { Key.DirectionRight -> !rtl; Key.DirectionLeft -> rtl; else -> return@onPreviewKeyEvent false }
        when {
            // The nudge goes the way the key points
            fwd && w.focused == w.count - 1 -> { w.atEnd(toLast = false, if (e.key == Key.DirectionRight) push else -push); true }
            !fwd && w.focused == 0 -> { w.atEnd(toLast = true, if (e.key == Key.DirectionRight) push else -push); true }
            else -> false
        }
    }
}

/** On each card (its index in the row). */
fun Modifier.wrapItem(w: RowWrap, i: Int): Modifier = onFocusChanged { if (it.hasFocus) w.focused = i; w.armed = false }
    .then(if (i == 0) Modifier.focusRequester(w.first) else Modifier)
    .then(if (i == w.count - 1) Modifier.focusRequester(w.last) else Modifier)

/** Widens a row past its column by [x] on each side, so a focused card's frame (scaled, with a border) isn't
 *  cut at the row's ends; give the row [x] more content padding so the cards stay where they were. */
fun Modifier.bleed(x: Dp): Modifier = layout { m, c ->
    val e = x.roundToPx()
    val max = if (c.hasBoundedWidth) c.maxWidth + 2 * e else c.maxWidth
    val p = m.measure(c.copy(minWidth = (c.minWidth + 2 * e).coerceAtMost(max), maxWidth = max))
    layout((p.width - 2 * e).coerceAtLeast(0), p.height) { p.place(-e, 0) }
}

/** Scrolls a row so the focused card keeps [margin] from the row's edges: its frame (scaled, with a border)
 *  is never cut at the screen side, and the card lines up with the row's padding. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun CardRowSpace(margin: Dp, content: @Composable () -> Unit) {
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { margin.toPx() }
    val spec = remember(px) {
        object : androidx.compose.foundation.gestures.BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                val lead = offset - px
                val trail = offset + size + px - containerSize
                return when {
                    lead < 0f -> lead
                    trail > 0f -> trail.coerceAtMost(lead)
                    else -> 0f
                }
            }
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides spec, content = content)
}
