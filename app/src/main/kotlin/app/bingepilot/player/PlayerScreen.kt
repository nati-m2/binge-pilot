package app.bingepilot.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.ui.*
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/** Control-row buttons, left to right. */
enum class Btn { Tracks, Prev, Play, Stop, Next, Episodes, Subs }

/** One chapter on the strip above the seek bar. */
data class ChapterMark(val startMs: Long, val endMs: Long, val title: String, val thumb: String?)

/** What the remote currently points at while the controls are up. */
sealed interface Focus {
    data object Seek : Focus
    data object Skip : Focus
    /** The chapter strip above the bar: ←/→ highlight, OK jumps. */
    data object Chapters : Focus
    data class Button(val btn: Btn) : Focus
}

/** Side-panel rows; only Choice, Delay and Episode take the highlight. */
sealed interface PanelItem {
    data class Header(val text: String) : PanelItem
    data class Note(val text: String) : PanelItem
    /**
     * In the subtitles window: [action] an app action (compact, [icon]); [card] SubPilot's card on top (what is on
     * screen or will be, [head] its state in small, [facts], [button], [tone] 1 = yellow); otherwise a file, [tag] its source.
     */
    class Choice(val label: String, val selected: Boolean, val detail: String? = null, val dim: Boolean = false,
                 val icon: androidx.compose.ui.graphics.vector.ImageVector? = null, val action: Boolean = false,
                 val tag: String? = null, val card: Boolean = false, val head: String? = null,
                 val facts: List<Fact> = emptyList(), val button: String? = null, val tone: Int = 0,
                 val alt: String? = null, val altRun: (() -> Unit)? = null,
                 val run: () -> Unit) : PanelItem
    /** One thing about the subtitle on SubPilot's card; [text] is read as it is drawn, so it follows the work. */
    class Fact(val icon: androidx.compose.ui.graphics.vector.ImageVector, val look: Look = Look.Plain, val text: () -> String?)
    enum class Look { Plain, Good, Warn, Off, Working }
    /** A value changed with left/right. */
    class Stepper(val text: String, val step: (Int) -> Unit) : PanelItem
    data class Delay(val ms: Long) : PanelItem
    data class Episode(val m: Item, val current: Boolean) : PanelItem
}

private val Big = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Pal.Text)
private val Dim = Color(0xFFC9CFDB)

/**
 * Draws only; PlayerActivity owns every key and the selection, so focus
 * can never get lost behind the video surface.
 */
@Composable
fun PlayerScreen(video: android.view.View, ui: PlayerUi) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { video }, modifier = Modifier.fillMaxSize())

        // Loading / seeking; a short delay keeps quick seeks from flashing it
        if (ui.buffering.value && !ui.error.value) {
            var show by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { delay(300); show = true }
            if (show) Spinner(Modifier.align(Alignment.Center))
        }

        if (ui.error.value) {
            Text(stringResource(R.string.player_error), style = Type.H2, modifier = Modifier.align(Alignment.Center))
        }

        // The subtitles menu opens over the controls; other panels hide them
        AnimatedVisibility(ui.overlay.value && ui.panel.value == null, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize()) { Overlay(ui) }
        }

        // Skip intro / next episode: shown even with the controls hidden (OK presses it)
        ui.skip.value?.let { label ->
            val focused = ui.overlay.value && ui.focus.value == Focus.Skip
            val idleHint = !ui.overlay.value
            val fg = if (focused || idleHint) Pal.Bg else Pal.Text
            val left = ui.skipLeft.value
            Row(Modifier.align(Alignment.BottomEnd)
                    .padding(end = 40.dp, bottom = if (ui.overlay.value) 128.dp else 44.dp)
                    .scale(if (focused) 1.08f else 1f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(if (focused) Pal.Text else if (idleHint) Pal.Accent else Color(0x33FFFFFF))
                    .padding(start = 20.dp, end = if (left != null) 12.dp else 20.dp, top = 9.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (left != null) stringResource(R.string.skipping_in) else stringResource(label),
                    style = Big.copy(color = fg))
                if (left != null) {
                    // Ring that empties as the auto skip comes closer; ticks are smoothed
                    val sweep by animateFloatAsState(360f * left, tween(300, easing = LinearEasing), label = "countdown")
                    Box(contentAlignment = Alignment.Center) {
                        Canvas(Modifier.size(24.dp)) {
                            drawArc(fg.copy(alpha = 0.25f), 0f, 360f, false, style = Stroke(2.5.dp.toPx()))
                            drawArc(fg, -90f, -sweep, false, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
                        }
                        Text(ui.skipSecs.value.toString(), style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, color = fg))
                    }
                }
            }
        }

        val panel = ui.panel.value
        AnimatedVisibility(panel != null && panel !in SUB_PANELS, modifier = Modifier.align(Alignment.CenterEnd),
            enter = slideInHorizontally { it } + fadeIn(), exit = slideOutHorizontally { it } + fadeOut()) {
            SidePanel(ui)
        }
        when (panel) {
            "subsearch" -> SubSearchDialog(ui, Modifier.align(Alignment.Center))
            "subdelay" -> DelayBar(ui, Modifier.align(Alignment.TopCenter))
        }
        // Sync: a small ring in the top-left corner fills with the percentage, turns green and goes.
        // Never words; the delay bar shows the status itself.
        AnimatedVisibility(ui.syncProgress.value != null && panel != "subdelay",
            modifier = Modifier.align(androidx.compose.ui.AbsoluteAlignment.TopLeft).padding(start = 40.dp, top = 56.dp),
            enter = fadeIn(tween(250)) + scaleIn(tween(350), initialScale = 0.6f),
            exit = fadeOut(tween(450)) + scaleOut(tween(450), targetScale = 0.7f)) {
            SyncRing(ui)
        }

        // Short notice for track changes
        val osd = ui.osd.value
        val seq = ui.osdSeqState.value
        LaunchedEffect(seq) { if (seq > 0) { delay(ui.osdMs); ui.osd.value = null } }
        if (osd != null) Text(osd, style = Type.Body,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 64.dp)
                .clip(RoundedCornerShape(8.dp)).background(Color(0xCC000000)).padding(horizontal = 18.dp, vertical = 10.dp))

        ui.stats.value?.let { lines ->
            Column(Modifier.align(Alignment.TopStart).padding(top = 64.dp, start = 40.dp).clip(RoundedCornerShape(8.dp))
                .background(Color(0xCC000000)).padding(16.dp)) {
                lines.forEach { Text(it, style = Type.Small.copy(color = Pal.Text)) }
            }
        }
    }
}

@Composable
private fun BoxScope.Overlay(ui: PlayerUi) {
    val shown = ui.scrubMs.value ?: ui.timeMs.value
    val dur = ui.durationMs.value
    val focus = ui.focus.value.let { if (it == Focus.Skip && ui.skip.value == null) Focus.Seek else it }

    // Top: title and clock
    Box(Modifier.fillMaxWidth().height(100.dp).background(Brush.verticalGradient(listOf(Color(0xD9000000), Color.Transparent))))
    Row(Modifier.fillMaxWidth().padding(start = 40.dp, end = 40.dp, top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(ui.title.value, style = Big.copy(textDirection = TextDirection.Content), maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(16.dp))
        Clock()
    }

    // Bottom: seek bar and controls, always left-to-right
    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(170.dp)
        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000)))))
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 40.dp, end = 40.dp, bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Chapter strip: only once Up from the bar moves onto it; on the bar itself just the one seek preview
            val chaps = ui.chapters.value
            AnimatedVisibility(chaps.isNotEmpty() && dur > 0 && ui.scrubMs.value == null && focus == Focus.Chapters,
                enter = fadeIn(tween(200)) + androidx.compose.animation.expandVertically(tween(200), expandFrom = Alignment.Bottom),
                exit = fadeOut(tween(150)) + androidx.compose.animation.shrinkVertically(tween(150), shrinkTowards = Alignment.Bottom)) {
                ChapterStrip(chaps, ui.timeMs.value, if (focus == Focus.Chapters) ui.chapterSel.value else null)
            }
            SeekBar(shown, dur, focus == Focus.Seek, ui.scrubMs.value != null, ui.preview.value, ui.chapterMarks.value)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(formatDuration(shown), style = Big, modifier = Modifier.width(180.dp))
                Spacer(Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    ui.buttons.value.forEach { b ->
                        val f = focus == Focus.Button(b)
                        when (b) {
                            Btn.Tracks -> CtlButton(Ic.Tracks, f)
                            Btn.Prev -> CtlButton(Ic.Prev, f)
                            Btn.Play -> CtlButton(if (ui.playing.value) Ic.Pause else Ic.Play, f, size = 44.dp, primary = true)
                            Btn.Stop -> CtlButton(Ic.Stop, f)
                            Btn.Next -> CtlButton(Ic.Next, f)
                            Btn.Episodes -> CtlButton(Ic.List, f)
                            Btn.Subs -> CtlButton(Ic.Subtitles, f)
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Column(Modifier.width(180.dp), horizontalAlignment = Alignment.End) {
                    Text("-" + formatDuration((dur - shown).coerceAtLeast(0)), style = Big)
                    val end = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(System.currentTimeMillis() + (dur - shown)))
                    Text(stringResource(R.string.player_ends_at, end), style = TextStyle(fontSize = 11.sp, color = Dim))
                }
            }
        }
    }
}

/**
 * Chapters as a row of small pictures (all of them fit when they can, else the row slides). [sel]: the
 * highlighted one while the row has focus: it grows and rises over its neighbours, with its name above.
 */
@Composable
private fun ChapterStrip(chaps: List<ChapterMark>, now: Long, sel: Int?) {
    val cur = chaps.indexOfLast { it.startMs <= now + 500 }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val full = maxWidth
        val gap = 6.dp
        val n = chaps.size
        val w = ((full - gap * (n - 1)) / n).coerceIn(72.dp, 150.dp)
        val h = w * 9f / 16f
        val total = w * n + gap * (n - 1)
        val focusIdx = sel ?: cur.coerceAtLeast(0)
        val target = (w * focusIdx + gap * focusIdx + w / 2 - full / 2).coerceIn(0.dp, (total - full).coerceAtLeast(0.dp))
        val scroll by androidx.compose.animation.core.animateDpAsState(target, tween(220), label = "chapScroll")
        val bigW = 250.dp
        // Clip only the sides: the grown picture may rise above the row
        val sides = androidx.compose.foundation.shape.GenericShape { size, _ ->
            addRect(androidx.compose.ui.geometry.Rect(0f, -size.height * 20, size.width, size.height * 2))
        }
        Box(Modifier.fillMaxWidth().height(h).clip(sides)) {
            chaps.forEachIndexed { i, c ->
                val x = (w + gap) * i - scroll
                if (x < -w * 3 || x > full + w * 2) return@forEachIndexed
                val on = i == sel
                val big by animateFloatAsState(if (on) (bigW / w).coerceAtMost(3.5f) else 1f, tween(200), label = "chapScale")
                // Grow from the bottom, leaning inwards at the screen edges so it stays on screen
                val ox = ((x + w / 2) / full).coerceIn(0f, 1f)
                Box(Modifier.offset(x = x).size(w, h).zIndex(if (on) 2f else 0f)
                    .graphicsLayer { scaleX = big; scaleY = big; transformOrigin = TransformOrigin(ox, 1f) }
                    .clip(RoundedCornerShape(4.dp))
                    .then(when {
                        on -> Modifier.border(1.5.dp / big, Pal.Text, RoundedCornerShape(4.dp))
                        i == cur -> Modifier.border(2.dp, Pal.Accent, RoundedCornerShape(4.dp))
                        else -> Modifier
                    })) {
                    if (c.thumb != null) ServerImage(c.thumb, 320, 180, Modifier.fillMaxSize())
                    else Box(Modifier.fillMaxSize().background(Pal.SurfaceHi), contentAlignment = Alignment.Center) {
                        Text("${i + 1}", style = TextStyle(fontSize = 12.sp, color = Dim))
                    }
                    if (sel != null && !on) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
                }
            }
        }
        // Name and start of the highlighted chapter, above the grown picture
        if (sel != null) chaps.getOrNull(sel)?.let { c ->
            val x = (w + gap) * sel - scroll
            val ox = ((x + w / 2) / full).coerceIn(0f, 1f)
            val s = (bigW / w).coerceAtMost(3.5f)
            val left = x + w * ox - w * s * ox
            val labelW = 260.dp
            val lx = (left + w * s / 2 - labelW / 2).coerceIn(0.dp, full - labelW)
            Column(Modifier.offset(x = lx, y = -(h * s - h) - 52.dp).width(labelW).zIndex(3f),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(c.title, style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Pal.Text, shadow = BarShadow,
                    textDirection = TextDirection.Content), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(formatDuration(c.startMs), style = TextStyle(fontSize = 11.sp, color = Dim, shadow = BarShadow))
            }
        }
    }
}

// Bubble spans about 18..38dp above the bar's bottom edge
private val BUBBLE_TOP = 38.dp
private val PREVIEW_GAP = 4.dp

/** Seek bar; while scrubbing a time bubble follows the knob. */
@Composable
private fun SeekBar(time: Long, dur: Long, focused: Boolean, scrubbing: Boolean, preview: ImageBitmap?, chapters: List<Long>) {
    val p = if (dur > 0) (time.toFloat() / dur).coerceIn(0f, 1f) else 0f
    val h by animateFloatAsState(if (focused) 6f else 4f, label = "bar")
    BoxWithConstraints(Modifier.fillMaxWidth().height(if (scrubbing) 40.dp else 18.dp), contentAlignment = Alignment.BottomStart) {
        Box(Modifier.padding(bottom = (9 - h / 2).dp).fillMaxWidth().height(h.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x38FFFFFF))) {
            Box(Modifier.fillMaxWidth(p).fillMaxHeight().background(Pal.Accent))
        }
        // Chapter starts: thin dark cuts across the bar
        if (dur > 0) chapters.forEach { c ->
            Box(Modifier.padding(bottom = (9 - h / 2).dp).offset(x = maxWidth * (c.toFloat() / dur).coerceIn(0f, 1f) - 1.dp)
                .width(2.dp).height(h.dp).background(Color(0xB3000000)))
        }
        val knob = if (focused) 18.dp else 12.dp
        Box(Modifier.padding(bottom = 9.dp - knob / 2).offset(x = maxWidth * p - knob / 2).size(knob).clip(CircleShape).background(Color.White)
            .then(if (focused) Modifier.border(3.dp, Pal.Accent.copy(alpha = 0.7f), CircleShape) else Modifier))
        if (scrubbing && preview != null) {
            // Frame at the scrub point, sitting right on top of the time bubble (box is bottom-aligned)
            val w = 160.dp; val h = 90.dp
            Image(preview, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.offset(x = (maxWidth * p - w / 2).coerceIn(0.dp, maxWidth - w), y = -(PREVIEW_GAP + BUBBLE_TOP))
                    // The bar box is only 40dp tall: measure unbounded and grow upward from its bottom
                    .wrapContentSize(Alignment.BottomStart, unbounded = true)
                    .size(w, h).clip(RoundedCornerShape(3.dp)).border(1.5.dp, Pal.Text, RoundedCornerShape(3.dp)))
        }
        if (scrubbing) {
            val bubbleW = 64.dp
            Text(formatDuration(time), style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Pal.Bg),
                modifier = Modifier.offset(x = (maxWidth * p - bubbleW / 2).coerceIn(0.dp, maxWidth - bubbleW), y = (-18).dp)
                    .width(bubbleW).clip(RoundedCornerShape(5.dp)).background(Pal.Text).padding(vertical = 2.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

/** Turning arc, drawn here because tv-material has no progress indicator. */
@Composable
private fun Spinner(modifier: Modifier = Modifier) {
    val turn by rememberInfiniteTransition(label = "spin").animateFloat(0f, 360f,
        infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "turn")
    Canvas(modifier.size(40.dp)) {
        drawArc(Color(0x40FFFFFF), 0f, 360f, false, style = Stroke(4.dp.toPx()))
        drawArc(Pal.Accent, turn, 100f, false, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
    }
}

/** Round control; focus = white disc with dark icon. Primary is only larger. */
@Composable
private fun CtlButton(icon: ImageVector, focused: Boolean, size: Dp = 34.dp, primary: Boolean = false) {
    val s by animateFloatAsState(if (focused) 1.15f else 1f, label = "btn")
    val bg = if (focused) Pal.Text else Color(0x1FFFFFFF)
    val ink = if (focused) Pal.Bg else Pal.Text
    Box(Modifier.size(size).scale(s).clip(CircleShape).background(bg),
        contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size * 0.45f), tint = ink)
    }
}

private val SyncGreen = Color(0xFF3DDC84)
private val SyncRed = Color(0xFFFF2A2A)
/** Machine translation: violet while it works and when done, so it never reads as a human subtitle
 *  (and never like the accent while working, whichever accent is chosen). */
private val SyncViolet = Color(0xFFB388FF)
/** Done but unchecked against the film. */
private val SyncYellow = Color(0xFFFFC83D)
private val FailRed = Color(0xFFFF8A80)

/** Progress ring: the arc follows the stages, a faint comet circles while it works; full -> green tick. */
@Composable
private fun SyncRing(ui: PlayerUi) {
    // Keep the last values while it fades out
    var last by remember { mutableStateOf(0f) }
    ui.syncProgress.value?.let { last = it }
    val failed = ui.syncFailed.value && ui.syncDone.value
    val shown by animateFloatAsState(last, tween(700), label = "syncArc")
    val complete = ui.syncDone.value && !failed && shown > 0.995f
    val tint by androidx.compose.animation.animateColorAsState(when { failed -> SyncRed; ui.syncWarn.value && ui.syncDone.value -> SyncYellow; ui.syncMt.value -> SyncViolet; complete -> SyncGreen; else -> Pal.Accent },
        tween(350), label = "syncTint")
    val pop by animateFloatAsState(if (complete || failed) 1f else 0f, tween(420), label = "syncPop")
    val spin by rememberInfiniteTransition(label = "syncSpin")
        .animateFloat(0f, 360f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "syncAngle")
    val working = !ui.syncDone.value
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(46.dp).scale(1f + 0.14f * kotlin.math.sin(Math.PI * pop).toFloat())
            .clip(CircleShape).background(Color.Black.copy(alpha = 0.5f)), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().padding(5.dp)) {
                val st = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                drawArc(Color.White.copy(alpha = 0.14f), 0f, 360f, false, style = st)
                if (working) drawArc(Brush.sweepGradient(listOf(Color.Transparent, tint.copy(alpha = 0.45f))),
                    spin, 70f, false, style = st)
                drawArc(tint, -90f, 360f * shown, false, style = st)
            }
            when {
                failed -> Text("!", style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = tint))
                // Unchecked translation: a yellow tick, not "!"
                complete || (ui.syncWarn.value && ui.syncDone.value) -> Text("✓", style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = tint))
                else -> Text("${(shown * 100).toInt()}%", style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    color = Pal.Text, textDirection = TextDirection.Ltr))
            }
        }
        // No words next to the ring, a failure neither: only its color; why is on SubPilot's card
    }
}

private val SUB_PANELS = setOf("subsearch", "subdelay")
private val PanelBg = Color(0xF20C0F16)

/** Online subtitle results in a centered dialog; the language is in the title (‹ › change it). */
@Composable
private fun SubSearchDialog(ui: PlayerUi, modifier: Modifier, arrows: Boolean = true) {
    val items = ui.panelItems.value
    val sel = ui.panelIndex.value
    val onAlt = ui.panelAlt.value
    val list = rememberLazyListState()
    LaunchedEffect(sel) { if (sel > 2) list.animateScrollToItem(sel - 2) else list.animateScrollToItem(0) }
    Column(modifier.width(700.dp).heightIn(max = 440.dp).clip(RoundedCornerShape(10.dp)).background(PanelBg)
        .padding(vertical = 18.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            if (arrows) Text("‹", style = TextStyle(fontSize = 20.sp, color = Dim))
            Text(ui.panelTitle.value.uppercase(), style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Pal.Text),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f))
            if (arrows) Text("›", style = TextStyle(fontSize = 20.sp, color = Dim))
        }
        Spacer(Modifier.height(12.dp))
        LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(items) { i, it ->
                when (it) {
                    is PanelItem.Note -> Text(it.text, style = TextStyle(fontSize = 13.sp, color = Dim),
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp))
                    is PanelItem.Choice -> {
                        // [alt]: a second button on the row (→ reaches it); the row is not lit then
                        val f = i == sel && !(onAlt && it.alt != null)
                        val ink = if (f) Pal.Bg else Pal.Text
                        if (it.card) PilotCard(it, f)
                        else if (it.action) {
                            // App actions: one row of buttons, drawn at the first; the line under it tells about
                            // the focused one (else the first: SubPilot's state)
                            if (items.getOrNull(i - 1).let { p -> p is PanelItem.Choice && p.action }) return@itemsIndexed
                            val chips = items.drop(i).takeWhile { c -> c is PanelItem.Choice && c.action }.map { c -> c as PanelItem.Choice }
                            val about = chips.getOrNull(sel - i) ?: chips.first()
                            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    chips.forEachIndexed { k, c ->
                                        val cf = i + k == sel
                                        Row(Modifier.clip(RoundedCornerShape(50)).background(if (cf) Pal.Accent else Color(0x1AFFFFFF))
                                            .padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                            c.icon?.let { ic -> Icon(ic, null, Modifier.size(17.dp), tint = if (cf) Pal.Bg else Pal.Accent) }
                                            Text(c.label, style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (cf) Pal.Bg else Pal.Text),
                                                modifier = Modifier.padding(start = 8.dp), maxLines = 1)
                                            if (c.selected) Icon(Ic.Check, null, Modifier.padding(start = 6.dp).size(14.dp), tint = if (cf) Pal.Bg else Pal.Accent)
                                        }
                                    }
                                }
                                about.detail?.let { d -> Text(d, style = TextStyle(fontSize = 13.sp, color = Pal.Accent, textDirection = TextDirection.Content),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp)) }
                                Spacer(Modifier.padding(top = 10.dp).fillMaxWidth().height(1.dp).background(Color(0x22FFFFFF)))
                            }
                        } else {
                            // A file: its name first; where it comes from as a small tag
                            Row(Modifier.fillMaxWidth().background(if (f) Pal.Accent else Color.Transparent)
                                .graphicsLayer { alpha = if (it.dim && !f) 0.4f else 1f }
                                .padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    // Release names are Latin file names: always left to right
                                    Text(it.label, style = TextStyle(fontSize = 14.sp, color = ink, textDirection = TextDirection.Content),
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                        it.tag?.let { t ->
                                            Text(t, style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, color = if (f) Pal.Bg else Pal.Text),
                                                modifier = Modifier.border(1.dp, if (f) Pal.Bg else Dim, androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
                                                    .padding(horizontal = 6.dp, vertical = 1.dp))
                                        }
                                        it.detail?.let { d -> Text(d, style = TextStyle(fontSize = 12.sp, color = if (f) Pal.Bg else Dim),
                                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp)) }
                                    }
                                }
                                // The subtitle on screen
                                if (it.selected) Icon(Ic.Check, null, Modifier.padding(start = 12.dp).size(18.dp), tint = if (f) Pal.Bg else Pal.Accent)
                                it.alt?.let { a ->
                                    val af = i == sel && onAlt
                                    Text(a, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (af) Pal.Bg else if (f) Pal.Bg else Pal.Accent),
                                        maxLines = 1, modifier = Modifier.padding(start = 12.dp).clip(RoundedCornerShape(8.dp))
                                            .background(if (af) Pal.Accent else Color.Transparent)
                                            .border(1.5.dp, if (f) Pal.Bg else Pal.Accent, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 6.dp))
                                }
                            }
                        }
                    }
                    is PanelItem.Header -> Text(it.text, style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Dim),
                        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 2.dp))
                    else -> {}
                }
            }
        }
    }
}

/** SubPilot's card: what is on screen, or what a run will do and from which file, and its one button. */
@Composable
private fun PilotCard(c: PanelItem.Choice, focused: Boolean) {
    val tint = when (c.tone) { 1 -> SyncYellow; 2 -> FailRed; else -> Pal.Accent }
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp).clip(shape).background(tint.copy(alpha = 0.12f))
        .border(if (focused) 2.dp else 1.dp, tint.copy(alpha = if (focused) 1f else 0.45f), shape)
        .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            c.head?.let { h -> Row(Modifier.padding(bottom = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Ic.Subtitles, null, tint = tint, modifier = Modifier.size(14.dp))
                Text(h, style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = tint), modifier = Modifier.padding(start = 6.dp))
            } }
            // A release name is Latin, left to right inside; it stays at the card's start
            Text(c.label, style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Pal.Text), maxLines = 2, overflow = TextOverflow.Ellipsis)
            c.detail?.let { d -> Text(d, style = TextStyle(fontSize = 13.sp, color = Dim), modifier = Modifier.padding(top = 4.dp)) }
            if (c.facts.isNotEmpty()) FlowRow(Modifier.padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) { c.facts.forEach { FactPill(it) } }
        }
        c.button?.let { b ->
            Text(b, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = if (focused) Pal.Bg else tint),
                modifier = Modifier.padding(start = 12.dp).clip(RoundedCornerShape(8.dp)).background(if (focused) tint else Color.Transparent)
                    .border(1.5.dp, tint, RoundedCornerShape(8.dp)).padding(horizontal = 14.dp, vertical = 8.dp))
        }
    }
}

/** One fact: its icon in the color of how it stands, and a few words. */
@Composable
private fun FactPill(f: PanelItem.Fact) {
    val text = f.text() ?: return
    val ink = when (f.look) {
        PanelItem.Look.Good, PanelItem.Look.Working -> Pal.Accent
        PanelItem.Look.Warn -> SyncYellow
        PanelItem.Look.Off -> Dim.copy(alpha = 0.6f)
        PanelItem.Look.Plain -> Pal.Text
    }
    Row(Modifier.clip(RoundedCornerShape(50)).background(if (f.look == PanelItem.Look.Working) Pal.Accent.copy(alpha = 0.18f) else Color(0x1AFFFFFF))
        .padding(start = 8.dp, end = 10.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(f.icon, null, tint = ink, modifier = Modifier.size(14.dp))
        Text(text, style = TextStyle(fontSize = 12.sp, color = when (f.look) { PanelItem.Look.Off, PanelItem.Look.Warn -> ink; else -> Pal.Text }),
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 5.dp))
    }
}

/** Subtitle delay at the top of the screen; the video stays in view and keeps playing. */
@Composable
private fun DelayBar(ui: PlayerUi, modifier: Modifier) {
    val ms = ui.subTotalMs() // live: auto sync's section changes as the episode plays
    // No panel behind it: the picture stays visible; text carries a shadow instead
    Column(modifier.fillMaxWidth(0.6f).padding(top = 28.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(ui.panelTitle.value, style = TextStyle(shadow = BarShadow, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Pal.Text), modifier = Modifier.weight(1f))
            Text("%+.3fs".format(ms / 1000f), style = TextStyle(shadow = BarShadow, fontSize = 17.sp, fontWeight = FontWeight.Medium, color = Pal.Text,
                textDirection = TextDirection.Ltr))
        }
        Spacer(Modifier.height(10.dp))
        // Always left to right: earlier on the left, later on the right (like the seek bar)
        CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("‹", style = TextStyle(shadow = BarShadow, fontSize = 22.sp, color = Pal.Accent))
                BoxWithConstraints(Modifier.weight(1f).height(16.dp).clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.35f)).border(2.dp, Pal.Text.copy(alpha = 0.85f), RoundedCornerShape(8.dp)), contentAlignment = Alignment.CenterStart) {
                    val r = kotlin.math.sqrt(kotlin.math.abs(ms).coerceAtMost(DELAY_RANGE_MS).toFloat() / DELAY_RANGE_MS)
                    val frac = 0.5f + 0.5f * r * kotlin.math.sign(ms.toFloat())
                    Box(Modifier.align(Alignment.Center).width(2.dp).height(10.dp).background(Dim.copy(alpha = 0.5f)))
                    Box(Modifier.offset(x = (maxWidth - 16.dp) * frac).size(16.dp).clip(CircleShape).background(Pal.Accent))
                }
                Text("›", style = TextStyle(shadow = BarShadow, fontSize = 22.sp, color = Pal.Accent))
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Reset: the second row, reached with ↓
            val reset = ui.panelItems.value.getOrNull(1) as? PanelItem.Choice
            if (reset != null) {
                val f = ui.panelIndex.value == 1
                Text(reset.label, style = TextStyle(shadow = BarShadow, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = if (f) Pal.Bg else Pal.Text),
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(if (f) Pal.Accent else Pal.Text.copy(alpha = 0.12f))
                        .padding(horizontal = 16.dp, vertical = 8.dp))
                Spacer(Modifier.width(16.dp))
            }
            Text(ui.syncStatus.value ?: stringResource(R.string.sub_delay_hint),
                style = TextStyle(shadow = BarShadow, fontSize = 12.sp, color = if (ui.syncStatus.value != null) Pal.Text else Dim))
        }
    }
}

private val BarShadow = androidx.compose.ui.graphics.Shadow(Color.Black, blurRadius = 8f)

/** The bar spans ±3 min (the limit), on a square-root scale: 0.1s still moves the knob. */
private const val DELAY_RANGE_MS = PlayerActivity.MAX_SUB_DELAY_MS

@Composable
private fun SidePanel(ui: PlayerUi) {
    val items = ui.panelItems.value
    val sel = ui.panelIndex.value
    val list = rememberLazyListState()
    // Keep the highlight a few rows from the edges
    LaunchedEffect(sel, items.size) {
        val visible = list.layoutInfo.visibleItemsInfo
        if (visible.isEmpty() || sel <= visible.first().index + 1 || sel >= visible.last().index - 1)
            list.animateScrollToItem((sel - 3).coerceAtLeast(0))
    }
    Column(Modifier.fillMaxHeight().width(320.dp).background(Color(0xF20C0F16)).padding(top = 28.dp, bottom = 20.dp)) {
        Text(ui.panelTitle.value, style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Pal.Text),
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
        Spacer(Modifier.height(10.dp))
        LazyColumn(state = list, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            itemsIndexed(items) { i, it -> PanelRow(it, i == sel) }
        }
    }
}

@Composable
private fun PanelRow(item: PanelItem, focused: Boolean) {
    val rowBg = if (focused) Pal.Accent else Color.Transparent
    val ink = if (focused) Pal.Bg else Pal.Text
    when (item) {
        is PanelItem.Header -> Text(item.text, style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, color = Color(0xFF9AA3B5)),
            modifier = Modifier.padding(start = 10.dp, top = 12.dp, bottom = 2.dp))
        is PanelItem.Note -> Text(item.text, style = TextStyle(fontSize = 10.5.sp, color = Color(0xFF8D95A8)),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
        is PanelItem.Choice -> Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(
            if (focused) Pal.Accent else if (item.selected) Color(0x14FFFFFF) else Color.Transparent)
            .padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(item.label, style = TextStyle(fontSize = 13.sp, color = ink, textDirection = TextDirection.Content),
                    maxLines = if (item.detail != null) 2 else 1, overflow = TextOverflow.Ellipsis)
                item.detail?.let { Text(it, style = TextStyle(fontSize = 10.5.sp, color = if (focused) Pal.Bg else Dim)) }
            }
            if (item.selected) Icon(Ic.Check, null, Modifier.size(14.dp), tint = if (focused) Pal.Bg else Pal.Accent)
        }
        is PanelItem.Delay -> Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(if (focused) Pal.Accent else Color(0x14FFFFFF))
            .padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("‹", style = TextStyle(fontSize = 16.sp, color = ink))
            Text("%+.2fs".format(item.ms / 1000f), style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ink),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f))
            Text("›", style = TextStyle(fontSize = 16.sp, color = ink))
        }
        is PanelItem.Stepper -> Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(if (focused) Pal.Accent else Color(0x14FFFFFF))
            .padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("‹", style = TextStyle(fontSize = 16.sp, color = ink))
            Text(item.text, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ink),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f))
            Text("›", style = TextStyle(fontSize = 16.sp, color = ink))
        }
        is PanelItem.Episode -> Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(rowBg).padding(6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.width(80.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(4.dp))) {
                ServerImage(item.m.thumb, 160, 90, Modifier.fillMaxSize())
                if (item.m.isWatched) WatchedCorner(Modifier.align(Alignment.TopEnd), size = 16.dp)
                item.m.progress?.let { ProgressLine(it, Modifier.align(Alignment.BottomCenter)) }
            }
            Column(Modifier.weight(1f)) {
                Text("${item.m.index ?: 0}. ${item.m.title}", style = TextStyle(fontSize = 12.5.sp, color = ink,
                    fontWeight = if (item.current) FontWeight.Bold else FontWeight.Normal, textDirection = TextDirection.Content),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (item.current) Text(stringResource(R.string.now_playing), style = TextStyle(fontSize = 10.5.sp,
                    color = if (focused) Pal.Bg else Pal.Accent))
                else item.m.durationMs?.let { Text(stringResource(R.string.minutes, (it / 60000).toInt()),
                    style = TextStyle(fontSize = 10.5.sp, color = if (focused) Pal.Bg else Dim)) }
            }
        }
    }
}
