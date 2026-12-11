package app.bingepilot.ui

import androidx.compose.foundation.lazy.LazyListState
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

/** Round robin in a row of cards: past the last card to the first, and back (Settings › Round robin). */
class RowWrap internal constructor(private val state: LazyListState, private val scope: CoroutineScope) {
    var count = 0
    internal var focused = -1
    internal val first = FocusRequester()
    internal val last = FocusRequester()

    internal fun jump(toLast: Boolean) {
        scope.launch {
            state.scrollToItem(if (toLast) count - 1 else 0)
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
    return onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown || w.count < 2 || !app.prefs.wrapRows) return@onPreviewKeyEvent false
        val fwd = when (e.key) { Key.DirectionRight -> !rtl; Key.DirectionLeft -> rtl; else -> return@onPreviewKeyEvent false }
        when {
            fwd && w.focused == w.count - 1 -> { w.jump(toLast = false); true }
            !fwd && w.focused == 0 -> { w.jump(toLast = true); true }
            else -> false
        }
    }
}

/** On each card (its index in the row). */
fun Modifier.wrapItem(w: RowWrap, i: Int): Modifier = onFocusChanged { if (it.hasFocus) w.focused = i }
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
