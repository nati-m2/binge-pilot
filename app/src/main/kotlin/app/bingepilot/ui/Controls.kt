package app.bingepilot.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.*
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/** Line icons from the mockups (24x24 viewBox); no icon library needed. */
object Ic {
    private fun build(name: String, fill: Boolean, stroke: Float, vararg paths: String) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            paths.forEach {
                addPath(addPathNodes(it),
                    fill = if (fill) SolidColor(Color.White) else null,
                    stroke = if (fill) null else SolidColor(Color.White),
                    strokeLineWidth = stroke, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
            }
        }.build()

    private fun circle(cx: Float, cy: Float, r: Float) =
        "M${cx - r} ${cy}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0"

    val Home = build("home", false, 2f, "M3 10.5 12 3l9 7.5V20a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z")
    val Search = build("search", false, 2f, circle(11f, 11f, 7f), "m20 20-3.5-3.5")
    val Info = build("info", false, 2f, circle(12f, 12f, 9f), "M12 11v6M12 7.5h.01")
    val Play = build("play", true, 0f, "M7 4.5v15l12-7.5z")
    val Pause = build("pause", true, 0f, "M6 4.5h4v15H6zM14 4.5h4v15h-4z")
    val Stop = build("stop", true, 0f, "M7 5h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z")
    val Prev = build("prev", true, 0f, "M6 5h2.5v14H6zM19 5v14L9 12z")
    val Next = build("next", true, 0f, "M15.5 5H18v14h-2.5zM5 5v14l10-7z")
    val Tracks = build("tracks", false, 2f, "M6 4v16M12 4v16M18 4v16", "M3.5 9h5M9.5 15h5M15.5 8h5")
    val More = build("more", true, 0f, circle(5f, 12f, 2f), circle(12f, 12f, 2f), circle(19f, 12f, 2f))
    val List = build("list", false, 2f, "M9 6h11M9 12h11M9 18h11M4 6h.01M4 12h.01M4 18h.01")
    /** Chapters: a list with a marker on each line. */
    val Chapters = build("chapters", false, 2f, "M10 6h10M10 12h10M10 18h10", "M4 4.5v3l2.5-1.5zM4 10.5v3l2.5-1.5zM4 16.5v3l2.5-1.5z")
    val Subtitles = build("subtitles", false, 2f, "M4 5h16a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H9l-4 3.5V17H4a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1z", "M7 10h10M7 13h6")
    val Lock = build("lock", false, 2f, "M6 11h12a1 1 0 0 1 1 1v8a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1v-8a1 1 0 0 1 1-1z", "M8 11V7a4 4 0 0 1 8 0v4")
    val Check = build("check", false, 3f, "m5 12 5 5 9-10")
    /** SubPilot: a spark. */
    val Pilot = build("pilot", false, 2f, "M12 3v4M12 17v4M3 12h4M17 12h4", "m6.5 6.5 2.2 2.2M15.3 15.3l2.2 2.2M6.5 17.5l2.2-2.2M15.3 8.7l2.2-2.2")
    val Off = build("off", false, 2f, circle(12f, 12f, 8.5f), "m6 6 12 12")
    val Translate = build("translate", false, 2f, "M3 5h9M7.5 3v2M5 5c.5 3.5 3 6.5 6 8M10 5c-.5 3.5-3 6.5-6 8", "m12.5 21 4-9 4 9M14 18h5")
    val Download = build("download", false, 2f, "M12 3.5v11", "m7.5 10.5 4.5 4.5 4.5-4.5", "M4 16v3a1.5 1.5 0 0 0 1.5 1.5h13A1.5 1.5 0 0 0 20 19v-3")
    val Clock = build("clock", false, 2f, circle(12f, 12f, 9f), "M12 7v5l3.5 2")
    val Swap = build("swap", false, 2f, "M5 8h13l-3-3M19 16H6l3 3")
    val Bookmark = build("bookmark", false, 2f, "M6 3.5h12v17l-6-4.2-6 4.2z")
    val BookmarkOn = build("bookmark_on", true, 0f, "M6 3.5h12v17l-6-4.2-6 4.2z")
    val Down = build("down", false, 2.5f, "m6 9 6 6 6-6")
    val Up = build("up", false, 2.5f, "m6 15 6-6 6 6")
    /** Drag handle: two columns of dots. */
    val Grip = build("grip", false, 3.2f, "M9 6h.01M15 6h.01M9 12h.01M15 12h.01M9 18h.01M15 18h.01")
    // Lucide-style outlines (ISC) for the header and library tiles
    val Settings = build("settings", false, 2f,
        "M12.22 2h-.44a2 2 0 0 0-2 2v.18a2 2 0 0 1-1 1.73l-.43.25a2 2 0 0 1-2 0l-.15-.08a2 2 0 0 0-2.73.73l-.22.38a2 2 0 0 0 .73 2.73l.15.1a2 2 0 0 1 1 1.72v.51a2 2 0 0 1-1 1.74l-.15.09a2 2 0 0 0-.73 2.73l.22.38a2 2 0 0 0 2.73.73l.15-.08a2 2 0 0 1 2 0l.43.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h.44a2 2 0 0 0 2-2v-.18a2 2 0 0 1 1-1.73l.43-.25a2 2 0 0 1 2 0l.15.08a2 2 0 0 0 2.73-.73l.22-.39a2 2 0 0 0-.73-2.73l-.15-.08a2 2 0 0 1-1-1.74v-.5a2 2 0 0 1 1-1.74l.15-.09a2 2 0 0 0 .73-2.73l-.22-.38a2 2 0 0 0-2.73-.73l-.15.08a2 2 0 0 1-2 0l-.43-.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2z",
        circle(12f, 12f, 3f))
    val Server = build("server", false, 2f,
        "M4 3h16a2 2 0 0 1 2 2v4a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z",
        "M4 13h16a2 2 0 0 1 2 2v4a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2v-4a2 2 0 0 1 2-2z", "M6 7h.01M6 17h.01")
    val Film = build("film", false, 2f,
        "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z",
        "M7 3v18M17 3v18M3 7.5h4M3 12h18M3 16.5h4M17 7.5h4M17 16.5h4")
    val Tv = build("tv", false, 2f,
        "M4 7h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2z", "m17 2-5 5-5-5")
    val Monitor = build("monitor", false, 2f,
        "M4 3h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z", "M8 21h8M12 17v4")
}

/** Round icon button; [primary] is the big orange play button. */
@Composable
fun RoundButton(
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    primary: Boolean = false,
    active: Boolean = false,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.size(size),
        shape = ClickableSurfaceDefaults.shape(CircleShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (primary) Pal.Accent else if (active) Pal.Text else Color(0x1AFFFFFF),
            focusedContainerColor = if (primary) Pal.Accent else Pal.Text,
            contentColor = if (primary || active) Pal.Bg else Pal.Text,
            focusedContentColor = Pal.Bg,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.1f),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(size * 0.44f))
        }
    }
}

/** Bare icon (no circle) that turns accent on focus, as on PM4K's detail pages. */
@Composable
fun IconAction(icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 22.dp) {
    Surface(
        onClick = onClick,
        modifier = modifier.size(size + 18.dp),
        shape = ClickableSurfaceDefaults.shape(CircleShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent, focusedContainerColor = Color.Transparent,
            contentColor = Pal.Text, focusedContentColor = Pal.Accent),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.2f),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(size)) }
    }
}

/** Small white disc icon for the page corner (home). */
@Composable
fun CornerIcon(icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        modifier = modifier.size(26.dp),
        shape = ClickableSurfaceDefaults.shape(CircleShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Pal.Text, focusedContainerColor = Pal.Accent,
            contentColor = Pal.Bg, focusedContentColor = Pal.Bg),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(15.dp)) }
    }
}

/** Accent separator line between the header and the rows. */
@Composable
fun AccentRule(modifier: Modifier = Modifier) =
    Box(modifier.fillMaxWidth().height(2.dp).background(Pal.Accent))

/** The section rule as a watched meter: the accent part is the share watched (season or show). */
@Composable
fun WatchedRule(watched: Float, modifier: Modifier = Modifier) =
    Box(modifier.fillMaxWidth().height(2.dp).background(Pal.Accent.copy(alpha = 0.22f))) {
        Box(Modifier.fillMaxWidth(watched.coerceIn(0f, 1f)).fillMaxHeight().background(Pal.Accent))
    }

/** Uppercase row title ("SHOW • SEASON 2", "CAST"). */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) =
    Text(text.uppercase(), style = ContentText.merge(androidx.compose.ui.text.TextStyle(fontSize = 13.sp,
        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, color = Color(0xFFE3E7EE), letterSpacing = 0.3.sp)),
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier.padding(start = 6.dp, bottom = 2.dp))

/** Simple text dialog (item info). */
@Composable
fun LinesDialog(title: String, lines: kotlin.collections.List<String>, onDismiss: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        val first = remember { androidx.compose.ui.focus.FocusRequester() }
        androidx.compose.foundation.lazy.LazyColumn(Modifier.width(560.dp).heightIn(max = 460.dp)
            .background(Pal.Surface, RoundedCornerShape(10.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            item { Text(title, style = Type.H2.merge(ContentText)) }
            items(lines.size) { Text(lines[it], style = Type.Body.copy(fontSize = 13.sp, lineHeight = 19.sp)) }
            item { Spacer(Modifier.height(8.dp)); PillButton(androidx.compose.ui.res.stringResource(app.bingepilot.R.string.done), onDismiss, Modifier.focusRequester(first)) }
        }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    }
}

/** Pill with a value and a down arrow ("Sort: Title ⌄"). */
@Composable
fun DropPill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(26.dp),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(13.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color(0x1AFFFFFF), focusedContainerColor = Pal.Accent,
            contentColor = Pal.Text, focusedContentColor = Pal.Bg,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f),
    ) {
        Row(Modifier.fillMaxHeight().padding(horizontal = 11.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(text, style = Type.Meta.copy(color = Color.Unspecified), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Ic.Down, null, Modifier.size(8.dp))
        }
    }
}

/** Wall clock that refreshes itself. */
@Composable
fun Clock(modifier: Modifier = Modifier) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(10_000); now = System.currentTimeMillis() } }
    Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(now)),
        style = Type.H2.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, fontSize = Type.Body.fontSize * 0.9f), modifier = modifier)
}

/** Corner check for watched items (mockup: top corner, dark tab). */
@Composable
fun WatchedCorner(modifier: Modifier = Modifier, size: Dp = 26.dp) {
    Box(modifier.size(size).background(Color(0xD90B0E14), RoundedCornerShape(bottomStart = 6.dp)),
        contentAlignment = Alignment.Center) {
        Icon(Ic.Check, null, Modifier.size(size / 2), tint = Pal.Text)
    }
}

/** Single-choice list in a dialog, for sort/filter/track pickers. */
@Composable
fun <T> ChoiceDialog(title: String, options: kotlin.collections.List<Pair<T, String>>, selected: T?, onPick: (T) -> Unit, onDismiss: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        val first = remember { androidx.compose.ui.focus.FocusRequester() }
        androidx.compose.foundation.lazy.LazyColumn(
            Modifier.width(360.dp).heightIn(max = 460.dp).background(Pal.Surface, RoundedCornerShape(10.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item { Text(title, style = Type.H2, modifier = Modifier.padding(bottom = 8.dp)) }
            items(options.size) { i ->
                val (value, label) = options[i]
                val isSel = value == selected
                Surface(
                    onClick = { onPick(value); onDismiss() },
                    modifier = Modifier.fillMaxWidth().then(
                        if (isSel || (selected == null && i == 0)) Modifier.focusRequester(first) else Modifier),
                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(6.dp)),
                    colors = ClickableSurfaceDefaults.colors(
                        containerColor = Color.Transparent, focusedContainerColor = Pal.Accent,
                        contentColor = Pal.Text, focusedContentColor = Pal.Bg,
                    ),
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
                ) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, style = ContentText.merge(Type.Body.copy(color = Color.Unspecified)), modifier = Modifier.weight(1f))
                        if (isSel) Icon(Ic.Check, null, Modifier.size(14.dp))
                    }
                }
            }
        }
        LaunchedEffect(Unit) { delay(50); runCatching { first.requestFocus() } }
    }
}

