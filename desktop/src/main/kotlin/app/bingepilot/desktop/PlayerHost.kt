package app.bingepilot.desktop

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyRepeat
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindow
import app.bingepilot.desktop.player.VideoSurface
import app.bingepilot.player.PlayerActivity
import app.bingepilot.player.PlayerMouse
import java.awt.Cursor
import java.awt.Dialog
import java.awt.Point
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import javax.swing.WindowConstants
import android.view.KeyEvent as RemoteKey

/** The window its video is drawn in. */
val PlayerActivity.surface: VideoSurface get() = owned.filterIsInstance<VideoSurface>().first()

/**
 * The TV's player over mpv. mpv draws into a native canvas, so hardware decoding and HDR stay untouched. Compose
 * can't draw over a native window: the controls live in a transparent window of their own, kept exactly over the video.
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun PlayerHost(main: ComposeWindow, p: PlayerActivity, fullscreen: Boolean, toggleFullscreen: () -> Unit) {
    SwingPanel(background = Color.Black, modifier = Modifier.fillMaxSize(), factory = { p.surface.canvas })
    // Not modal (DialogWindow's own is): the main window can still be moved, minimized and closed while playing
    val dialog = remember {
        ComposeDialog(main, Dialog.ModalityType.MODELESS).apply {
            title = "Binge Pilot"; isUndecorated = true; isTransparent = true; isResizable = false
            defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
            addWindowListener(object : WindowAdapter() { override fun windowClosing(e: WindowEvent) = p.userLeaves() })
        }
    }
    DisposableEffect(main) {
        fun follow() {
            val pane = main.contentPane
            if (!pane.isShowing) return
            val at = pane.locationOnScreen
            dialog.setBounds(at.x, at.y, pane.width, pane.height)
        }
        val l = object : ComponentAdapter() {
            override fun componentMoved(e: ComponentEvent) = follow()
            override fun componentResized(e: ComponentEvent) = follow()
        }
        main.addComponentListener(l); main.contentPane.addComponentListener(l)
        follow()
        onDispose { main.removeComponentListener(l); main.contentPane.removeComponentListener(l) }
    }
    DisposableEffect(p) { PlayerMouse.player = p; onDispose { PlayerMouse.player = null } }
    DialogWindow(onPreviewKeyEvent = { playerKey(p, it, toggleFullscreen) }, create = { dialog }, dispose = { it.dispose() }) {
        TvFrame(p) {
            val ui = p.ui
            // Nearly clear, not clear: Windows sends clicks on fully transparent pixels to the window below
            Box(Modifier.fillMaxSize().background(Color(0x02000000))
                .pointerHoverIcon(if (ui.overlay.value || ui.panel.value != null) Arrow else NoCursor)
                .onPointerEvent(PointerEventType.Move) { if (ui.panel.value == null) p.player.showOverlay(keepFocus = ui.overlay.value) }
                .onPointerEvent(PointerEventType.Scroll) { e -> if (ui.panel.value == null) volume(p, if (e.changes.first().scrollDelta.y < 0) 5 else -5) }
                .focusProperties { canFocus = false }
                .combinedClickable(remember { MutableInteractionSource() }, null, onDoubleClick = toggleFullscreen, onClick = PlayerMouse::clickVideo)) {
                p.content?.invoke()
                if (ui.overlay.value && ui.panel.value == null)
                    FullscreenButton(fullscreen, toggleFullscreen, Modifier.align(AbsoluteAlignment.TopRight).padding(top = 16.dp, end = 6.dp))
            }
        }
    }
}

private val NoCursor = PointerIcon(java.awt.Toolkit.getDefaultToolkit()
    .createCustomCursor(BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB), Point(0, 0), "none"))
private val Arrow = PointerIcon(Cursor(Cursor.DEFAULT_CURSOR))

private fun volume(p: PlayerActivity, d: Int) = p.ui.toast("${p.surface.changeVolume(d)}%", 1200)

/** The keyboard's keys as the remote's. */
private fun remoteKey(e: KeyEvent): Int? = when (e.key) {
    Key.DirectionLeft -> if (e.isShiftPressed) RemoteKey.KEYCODE_MEDIA_REWIND else RemoteKey.KEYCODE_DPAD_LEFT
    Key.DirectionRight -> if (e.isShiftPressed) RemoteKey.KEYCODE_MEDIA_FAST_FORWARD else RemoteKey.KEYCODE_DPAD_RIGHT
    Key.DirectionUp -> RemoteKey.KEYCODE_DPAD_UP
    Key.DirectionDown -> RemoteKey.KEYCODE_DPAD_DOWN
    Key.Enter, Key.NumPadEnter -> RemoteKey.KEYCODE_ENTER
    Key.Escape, Key.Backspace -> RemoteKey.KEYCODE_BACK
    Key.Spacebar, Key.MediaPlayPause -> RemoteKey.KEYCODE_MEDIA_PLAY_PAUSE
    Key.N, Key.MediaNext -> RemoteKey.KEYCODE_MEDIA_NEXT
    Key.P, Key.MediaPrevious -> RemoteKey.KEYCODE_MEDIA_PREVIOUS
    Key.I, Key.M, Key.Menu -> RemoteKey.KEYCODE_MENU
    else -> null
}

fun playerKey(p: PlayerActivity, e: KeyEvent, toggleFullscreen: () -> Unit): Boolean {
    KeyRepeat.see(e)
    val down = e.type == KeyEventType.KeyDown
    if (!down && e.type != KeyEventType.KeyUp) return false
    when (e.key) {
        Key.F, Key.F11 -> { if (down && KeyRepeat.count == 0) toggleFullscreen(); return true }
        Key.Plus, Key.Equals, Key.NumPadAdd -> { if (down) volume(p, 5); return true }
        Key.Minus, Key.NumPadSubtract -> { if (down) volume(p, -5); return true }
    }
    val code = remoteKey(e) ?: return false
    return p.dispatchKeyEvent(RemoteKey(if (down) RemoteKey.ACTION_DOWN else RemoteKey.ACTION_UP, code, if (down) KeyRepeat.count else 0))
}
