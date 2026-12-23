package app.bingepilot.player

import android.view.KeyEvent
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput

/** What was clicked. The TV's player screen only draws; build.gradle.kts marks these places in it. */
sealed interface Hit {
    data object Skip : Hit
    data object Bar : Hit
    data class Button(val btn: Btn) : Hit
    data class Chapter(val index: Int) : Hit
    /** A row of the open panel. */
    data class Row(val index: Int) : Hit
    /** ‹ or ›. */
    data class Step(val d: Int) : Hit
}

/** Clicks, done through the remote's own keys: the highlight goes there, then OK. */
object PlayerMouse {
    var player: PlayerActivity? = null

    /** [x]: 0..1 from the left. */
    fun click(hit: Hit, x: Float) {
        val p = player ?: return
        val ui = p.ui
        when (hit) {
            Hit.Skip -> { if (ui.overlay.value) ui.focus.value = Focus.Skip; p.ok() }
            Hit.Bar -> {
                ui.focus.value = Focus.Seek; p.player.showOverlay(keepFocus = true)
                ui.scrubMs.value = null // a jump by the arrows still waiting would bring it back
                p.player.seekTo((ui.durationMs.value * x.toDouble()).toLong())
            }
            is Hit.Button -> { ui.focus.value = Focus.Button(hit.btn); p.ok() }
            is Hit.Chapter -> { ui.chapterSel.value = hit.index; ui.focus.value = Focus.Chapters; p.ok() }
            is Hit.Row -> when (ui.panelItems.value.getOrNull(hit.index)) {
                is PanelItem.Choice, is PanelItem.Episode -> { ui.panelIndex.value = hit.index; p.ok() }
                is PanelItem.Stepper, is PanelItem.Delay -> { ui.panelIndex.value = hit.index; p.side(if (x < 0.5f) -1 else 1) }
                else -> {}
            }
            is Hit.Step -> if (ui.panel.value == "subdelay") { ui.panelIndex.value = 0; p.side(hit.d) } else if (!p.player.subBusy) p.player.stepSubLang(hit.d)
        }
    }

    /** Anywhere else: closes the open panel, else pauses. */
    fun clickVideo() {
        val p = player ?: return
        p.press(if (p.ui.panel.value != null) KeyEvent.KEYCODE_BACK else KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
    }

    private fun PlayerActivity.ok() = press(KeyEvent.KEYCODE_ENTER)
    private fun PlayerActivity.side(d: Int) = press(if (d < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT)
    private fun PlayerActivity.press(code: Int) { dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)) }
}

fun Modifier.mouse(hit: Hit) = pointerInput(hit) { detectTapGestures { PlayerMouse.click(hit, it.x / size.width) } }

@Composable
fun MouseBox(hit: Hit, content: @Composable () -> Unit) = Box(Modifier.mouse(hit)) { content() }
