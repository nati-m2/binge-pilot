package app.bingepilot.desktop

import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyRepeat
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import app.bingepilot.app
import app.bingepilot.ui.Tick
import kotlinx.coroutines.delay

/** The last input came from the mouse. */
private var mouse = false

/** The keyboard as the TV's remote: arrows move focus (after the screen had them), Esc or Backspace goes back. */
fun Modifier.remoteKeys(back: () -> Boolean): Modifier = composed {
    val focus = LocalFocusManager.current
    val prefs = LocalContext.current.app.prefs
    // Android gives a screen that asked for nothing the focus on its first item, and again when the focused one goes
    var has by remember { mutableStateOf(false) }
    LaunchedEffect(has) { while (!has) { delay(250); if (!has) focus.moveFocus(FocusDirection.Next) } }
    onFocusChanged { has = it.hasFocus }.onPreviewKeyEvent { e ->
        KeyRepeat.see(e)
        if (e.type == KeyEventType.KeyDown) {
            mouse = false
            if (prefs.uiSounds && KeyRepeat.count == 0 && (e.key == Key.Enter || e.key == Key.NumPadEnter)) Tick.press()
        }
        false
    }.onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
        val dir = when (e.key) {
            Key.DirectionUp -> FocusDirection.Up
            Key.DirectionDown -> FocusDirection.Down
            Key.DirectionLeft -> FocusDirection.Left
            Key.DirectionRight -> FocusDirection.Right
            Key.Escape, Key.Backspace -> return@onKeyEvent KeyRepeat.count == 0 && back()
            else -> return@onKeyEvent false
        }
        focus.moveFocus(dir).also { if (it && prefs.uiSounds) Tick.move() }
    }.pointerInput(Unit) {
        awaitPointerEventScope { while (true) if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) mouse = true }
    }
}

/** Android TV keeps the focused item 30% into its list. With the mouse a list moves only when it has to. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
object TvScroll : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        if (mouse) return when {
            offset >= 0 && offset + size <= containerSize -> 0f
            offset < 0 && offset + size > containerSize -> 0f
            offset < 0 -> offset
            else -> offset + size - containerSize
        }
        val lead = containerSize * 0.3f
        return offset - if (size <= containerSize && containerSize - lead < size) containerSize - size else lead
    }
}
