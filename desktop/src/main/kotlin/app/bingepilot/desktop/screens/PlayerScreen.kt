package app.bingepilot.desktop.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberDialogState
import app.bingepilot.core.ItemType
import app.bingepilot.desktop.BpTheme
import app.bingepilot.desktop.Container
import app.bingepilot.desktop.Pal
import app.bingepilot.desktop.formatTime
import app.bingepilot.desktop.player.Btn
import app.bingepilot.desktop.player.Focus
import app.bingepilot.desktop.player.Panel
import app.bingepilot.desktop.player.PlayerState
import coil3.compose.AsyncImage
import com.sun.jna.Native
import java.awt.Canvas
import java.awt.Cursor
import java.awt.Point
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.image.BufferedImage
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * mpv draws into a native canvas, so hardware decoding and HDR stay untouched. Compose can't draw over a
 * native window: the controls live in a transparent window of their own, kept exactly over the video.
 */
@Composable
fun PlayerScreen(app: Container, window: ComposeWindow, p: PlayerState) {
    SwingPanel(background = Color.Black, modifier = Modifier.fillMaxSize(), factory = { VideoCanvas(p::attach) })
    val dialog = rememberDialogState(position = WindowPosition(0.dp, 0.dp))
    DisposableEffect(window) {
        fun follow() {
            val pane = window.contentPane
            if (!pane.isShowing) return
            val at = pane.locationOnScreen
            dialog.position = WindowPosition(at.x.dp, at.y.dp)
            dialog.size = DpSize(pane.width.dp, pane.height.dp)
        }
        val l = object : ComponentAdapter() {
            override fun componentMoved(e: ComponentEvent) = follow()
            override fun componentResized(e: ComponentEvent) = follow()
        }
        window.addComponentListener(l); window.contentPane.addComponentListener(l)
        follow()
        onDispose { window.removeComponentListener(l); window.contentPane.removeComponentListener(l) }
    }
    DialogWindow(onCloseRequest = { p.leave() }, state = dialog, title = "Binge Pilot", undecorated = true,
        transparent = true, resizable = false, onPreviewKeyEvent = p::onKey) {
        BpTheme { Controls(app, p) } // a window of its own: it takes the direction from Windows again
    }
}

private class VideoCanvas(private val ready: (Long) -> Unit) : Canvas() {
    init { background = java.awt.Color.BLACK; isFocusable = false }
    override fun addNotify() {
        super.addNotify()
        javax.swing.SwingUtilities.invokeLater { if (isDisplayable) ready(Native.getComponentID(this)) }
    }
    override fun paint(g: java.awt.Graphics) {} // mpv owns every pixel
}

private val NoCursor = PointerIcon(java.awt.Toolkit.getDefaultToolkit()
    .createCustomCursor(BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB), Point(0, 0), "none"))
private val Arrow = PointerIcon(Cursor(Cursor.DEFAULT_CURSOR))

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
private fun Controls(app: Container, p: PlayerState) {
    // Nearly clear, not clear: Windows sends clicks on fully transparent pixels to the window below
    Box(Modifier.fillMaxSize().background(Color(0x02000000))
        .pointerHoverIcon(if (p.overlay) Arrow else NoCursor)
        .onPointerEvent(PointerEventType.Move) { if (p.panel == null) p.showOverlay() }
        .onPointerEvent(PointerEventType.Scroll) { e ->
            if (p.panel == null) p.changeVolume(if (e.changes.first().scrollDelta.y < 0) 5 else -5)
        }
        .combinedClickable(remember { MutableInteractionSource() }, null,
            onDoubleClick = { p.press(Btn.Full) }, onClick = p::clickVideo)) {
        if (p.overlay && p.error == null) Osd(app, p)
        if (p.buffering && p.error == null) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Pal.Accent)
        if (p.error == null) Skip(p)
        p.toast?.let {
            Text(it, Modifier.align(Alignment.TopCenter).padding(top = 40.dp).background(Color(0xCC111318), RoundedCornerShape(8.dp))
                .padding(horizontal = 20.dp, vertical = 10.dp), color = Pal.Text, fontSize = 18.sp)
        }
        p.panel?.let { TrackPanel(p, it, Modifier.align(Alignment.CenterEnd)) }
        p.error?.let {
            Column(Modifier.fillMaxSize().background(Pal.Bg), Arrangement.Center, Alignment.CenterHorizontally) {
                Text("Can't play this", color = Pal.Text, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Text(it, color = Pal.Dim, fontSize = 18.sp)
                Spacer(Modifier.height(24.dp))
                ActionButton("Back", { p.leave() })
            }
        }
    }
}

/** Skip button; the countdown fills it from the left. */
@Composable
private fun BoxScope.Skip(p: PlayerState) {
    val b = p.skip ?: return
    val on = p.focus == Focus.Skip
    Box(Modifier.align(Alignment.BottomEnd).padding(end = 56.dp, bottom = if (p.overlay) 230.dp else 72.dp)
        .clip(RoundedCornerShape(8.dp)).background(if (on) Pal.Accent else Pal.Surface).clickable { p.pressSkip() }) {
        b.left?.let {
            Box(Modifier.matchParentSize()) { Box(Modifier.fillMaxHeight().fillMaxWidth(1f - it).background(Color(0x33000000))) }
        }
        Text(p.skipLabel(b) + if (b.left != null) "  ${b.secs}" else "", Modifier.padding(horizontal = 24.dp, vertical = 14.dp),
            color = if (on) Pal.OnAccent else Pal.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun BoxScope.Osd(app: Container, p: PlayerState) {
    val m = p.item ?: return
    val at = p.scrubMs ?: p.timeMs
    val dur = p.durationMs
    Column(Modifier.align(Alignment.TopStart).fillMaxWidth()
        .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent))).padding(56.dp, 32.dp, 56.dp, 48.dp)) {
        Text(m.showTitle ?: m.title, color = Pal.Text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        if (m.type == ItemType.Episode) Text("S${m.parentIndex ?: 0} · E${m.index ?: 0}  ${m.title}", color = Pal.Dim, fontSize = 20.sp)
    }
    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000)))).padding(56.dp, 40.dp, 56.dp, 28.dp)) {
        if (p.focus == Focus.Chapters) Chapters(app, p)
        val h = if (p.focus == Focus.Seek) 10.dp else 6.dp
        Box(Modifier.fillMaxWidth().height(28.dp).pointerInput(dur) {
            detectTapGestures { if (dur > 0) p.seekTo((dur * (it.x / size.width)).toLong()) }
        }, contentAlignment = Alignment.CenterStart) {
            Box(Modifier.fillMaxWidth().height(h).background(Color(0x55FFFFFF), CircleShape))
            Box(Modifier.fillMaxWidth(if (dur > 0) (at.toFloat() / dur).coerceIn(0f, 1f) else 0f).height(h).background(Pal.Accent, CircleShape))
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text(formatTime(at), color = Pal.Text, fontSize = 18.sp)
            val ends = LocalTime.now().plusSeconds((dur - at).coerceAtLeast(0) / 1000).format(DateTimeFormatter.ofPattern("HH:mm"))
            Text("${formatTime(dur)}  ·  ends $ends", color = Pal.Dim, fontSize = 18.sp)
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally)) {
            p.buttons.forEach { b ->
                val sel = p.focus == Focus.Button(b)
                val icon = when (b) {
                    Btn.Audio -> Icons.Filled.Audiotrack
                    Btn.Prev -> Icons.Filled.SkipPrevious
                    Btn.Play -> if (p.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow
                    Btn.Next -> Icons.Filled.SkipNext
                    Btn.Full -> Icons.Filled.Fullscreen
                    Btn.Subs -> Icons.Filled.Subtitles
                }
                Box(Modifier.size(56.dp).clip(CircleShape).background(if (sel) Pal.Accent else Color.Transparent).clickable { p.press(b) },
                    contentAlignment = Alignment.Center) {
                    Icon(icon, b.name, Modifier.size(32.dp), tint = if (sel) Pal.OnAccent else Pal.Text)
                }
            }
        }
    }
}

@Composable
private fun Chapters(app: Container, p: PlayerState) {
    val list = rememberLazyListState((p.chapterSel - 2).coerceAtLeast(0))
    LaunchedEffect(p.chapterSel) { list.animateScrollToItem((p.chapterSel - 2).coerceAtLeast(0)) }
    LazyRow(Modifier.padding(bottom = 12.dp), state = list, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        itemsIndexed(p.item?.chapters.orEmpty()) { i, c ->
            val on = i == p.chapterSel
            Column(Modifier.width(200.dp).clickable { p.seekTo(c.startMs) }) {
                Box(Modifier.size(200.dp, 112.dp).clip(RoundedCornerShape(8.dp)).background(Pal.Surface)
                    .border(3.dp, if (on) Pal.Accent else Color.Transparent, RoundedCornerShape(8.dp))) {
                    app.server?.imageUrl(c.thumb, 400, 224)?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                }
                Text(c.title ?: "Chapter ${c.index}", color = if (on) Pal.Accent else Pal.Text, fontSize = 15.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                Text(formatTime(c.startMs), color = Pal.Dim, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun TrackPanel(p: PlayerState, panel: Panel, modifier: Modifier) {
    val list = rememberLazyListState()
    LaunchedEffect(p.panelIndex) { list.animateScrollToItem((p.panelIndex - 4).coerceAtLeast(0)) }
    Column(modifier.width(460.dp).fillMaxHeight().background(Color(0xF2111318)).padding(28.dp)) {
        Text(if (panel == Panel.Audio) "Audio" else "Subtitles", color = Pal.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(p.panelItems) { i, line ->
                val on = i == p.panelIndex
                Text((if (line.selected) "✓  " else "     ") + line.label, Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .background(if (on) Pal.Accent else Color.Transparent).clickable { p.clickPanel(i) }.padding(14.dp, 12.dp),
                    color = if (on) Pal.OnAccent else Pal.Text, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
