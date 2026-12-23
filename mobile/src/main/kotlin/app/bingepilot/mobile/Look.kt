package app.bingepilot.mobile

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bingepilot.R
import app.bingepilot.ui.Accents
import app.bingepilot.ui.ServerImage

/** The phone's colors: the TV's palette, plus the tones its cards and sheets need. */
object P {
    val Bg = Color(0xFF0F1115)
    val Surface = Color(0xFF1A1D23)
    val Hi = Color(0xFF262A32)
    val Text = Color(0xFFEDEDED)
    /** Running text and the line under a title. */
    val Body = Color(0xFFD5D8DD)
    val Dim = Color(0xFF9AA0A8)
    val Faint = Color(0xFF4A505B)
    val Accent get() = Accents.current.base
    val OnAccent get() = Accents.current.onAccent.let { if (it == Color.Black) Color(0xFF04110F) else it }
    /** Small text in the accent, on a tint of it. */
    val Soft get() = if (Accents.current == Accents.Teal) Color(0xFF7FE3D9) else lerp(Accent, Color.White, 0.45f)
    val Danger = Color(0xFFE5484D)
    val Bad = Color(0xFFF0888B)
    val Warn = Color(0xFFFFC83D)
    val Line = Color(0x14FFFFFF)
    /** The player's panels. */
    val Panel = Color(0xFF15181E)
    val Sheet = Color(0xFF1B1F27)
}

@OptIn(ExperimentalTextApi::class)
val Heebo = FontFamily(listOf(400, 500, 600, 700, 800).map {
    Font(R.font.heebo, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
})

/** Heebo has no Cyrillic or Arabic, and its stand-in would come in one weight: in those the phone's own font. */
@Composable @ReadOnlyComposable
private fun ownFont() = LocalConfiguration.current.locales[0].language.let { it == "ru" || it == "ar" }

@Composable @ReadOnlyComposable
fun type(size: Float, weight: Int = 400, color: Color = P.Text, line: Float = 1.35f) = TextStyle(
    fontFamily = if (ownFont()) FontFamily.Default else Heebo, fontSize = size.sp, fontWeight = FontWeight(weight), color = color, lineHeight = (size * line).sp,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))

/**
 * A text box as high as its lines, as designed: Compose keeps the font's full height around the first and last line,
 * which for Heebo (1.47 em) is more than most line heights here.
 */
@Composable @ReadOnlyComposable
fun Modifier.tight(size: Float, line: Float): Modifier = tight(size, line, if (ownFont()) ROBOTO else HEEBO)
private fun Modifier.tight(size: Float, line: Float, full: Float) = if (line >= full) this else layout { m, c ->
    val cut = ((full - line) / 2 * size).sp.roundToPx()
    val p = m.measure(c.copy(maxHeight = if (c.hasBoundedHeight) c.maxHeight + 2 * cut else c.maxHeight, minHeight = 0))
    layout(p.width, (p.height - 2 * cut).coerceAtLeast(c.minHeight)) { p.place(0, -cut) }
}
private const val HEEBO = 1.469f
private const val ROBOTO = 1.172f

/** Lined up with the interface's side in every language. [content]: a title or name, which sets its own direction. */
@Composable
fun Txt(text: String, size: Float = 15f, weight: Int = 400, color: Color = P.Text, modifier: Modifier = Modifier,
        lines: Int = Int.MAX_VALUE, line: Float = 1.35f, align: TextAlign? = null, content: Boolean = false, ltr: Boolean = false) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    BasicText(text, modifier.tight(size, line), maxLines = lines, overflow = TextOverflow.Ellipsis, style = type(size, weight, color, line).copy(
        textAlign = align ?: if (rtl) TextAlign.Right else TextAlign.Left,
        textDirection = if (ltr) TextDirection.Ltr else if (content) TextDirection.Content else TextDirection.Unspecified))
}

@Composable
fun Ico(icon: ImageVector, size: Dp = 22.dp, tint: Color = P.Text, modifier: Modifier = Modifier, desc: String? = null) =
    Image(rememberVectorPainter(icon), desc, modifier.size(size), colorFilter = ColorFilter.tint(tint))

/** Status bar and navigation bar heights. Fixed in the picture tests. */
val LocalBars = staticCompositionLocalOf<Pair<Dp, Dp>?> { null }
@Composable fun topBar(): Dp = LocalBars.current?.first ?: WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
@Composable fun bottomBar(): Dp = LocalBars.current?.second ?: WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

@Composable
fun PhoneTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(primary = P.Accent, onPrimary = P.OnAccent, background = P.Bg, surface = P.Surface,
        onSurface = P.Text, onBackground = P.Text, error = P.Danger)) {
        CompositionLocalProvider(LocalIndication provides ripple(color = Color.White), content = content)
    }
}

/** Something to press: a ripple inside [shape]; [onLong] with a small buzz. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tap(shape: Shape = RectangleShape, onLong: (() -> Unit)? = null, role: Role = Role.Button, enabled: Boolean = true, onClick: () -> Unit) =
    clip(shape).composed {
        combinedClickable(remember { MutableInteractionSource() }, LocalIndication.current, enabled = enabled, role = role,
            onLongClick = onLong, onClick = onClick)
    }

/** Round icon button, 44dp to the finger; [glass]: on a picture. */
@Composable
fun IconBtn(icon: ImageVector, desc: String, onClick: () -> Unit, modifier: Modifier = Modifier, glass: Boolean = false, size: Dp = 44.dp,
            tint: Color = P.Text, back: Color = if (glass) Color(0x990F1115) else Color.Transparent, iconSize: Dp = size / 2) =
    Box(modifier.size(size).background(back, CircleShape).tap(CircleShape, onClick = onClick), contentAlignment = Alignment.Center) {
        Ico(icon, iconSize, tint, desc = desc)
    }

@Composable
fun Pill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false, icon: ImageVector? = null,
         arrow: Boolean = false, content: Boolean = false, danger: Boolean = false, onLong: (() -> Unit)? = null) =
    Row(modifier.height(36.dp).background(if (selected) P.Text else P.Hi, RoundedCornerShape(18.dp)).tap(RoundedCornerShape(18.dp), onLong, onClick = onClick)
        .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (icon != null) Ico(icon, 16.dp, if (selected) P.Bg else P.Dim)
        Txt(text, 14f, if (selected) 700 else 500, if (selected) P.Bg else if (danger) P.Bad else P.Text, lines = 1, content = content,
            // A weight only beside an arrow: in a sideways list it would leave the text no room at all
            modifier = if (arrow) Modifier.weight(1f, fill = false) else Modifier)
        if (arrow) Ico(Lu.Down, 16.dp, P.Dim)
    }

/** The page's main action, 52dp high. */
@Composable
fun MainBtn(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, second: Boolean = false,
            size: Float = 17f, enabled: Boolean = true, danger: Boolean = false) {
    val back = if (danger) P.Danger else if (second) P.Hi else P.Accent
    val ink = if (danger) Color.White else if (second) P.Text else P.OnAccent
    Row(modifier.height(52.dp).graphicsLayer { alpha = if (enabled) 1f else 0.5f }.background(back, RoundedCornerShape(14.dp))
        .tap(RoundedCornerShape(14.dp), enabled = enabled, onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
        if (icon != null) Ico(icon, (size + 1).dp, ink)
        Txt(text, size, if (second && size < 17f) 600 else 700, ink, lines = 1, modifier = Modifier.weight(1f, fill = false))
    }
}

/** The bar with the page's main action, always under the thumb; the page fades out behind it. */
@Composable
fun BoxScope.Dock(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
        .background(Brush.verticalGradient(0f to Color.Transparent, 0.26f to P.Bg, 1f to P.Bg))
        .padding(start = 16.dp, end = 16.dp, top = 34.dp, bottom = 8.dp + bottomBar().coerceAtLeast(12.dp)),
        horizontalArrangement = Arrangement.spacedBy(10.dp), content = content)

/** Room the [Dock] takes at the end of a scrolling page. */
@Composable fun dockSpace() = 100.dp + bottomBar()

@Composable
fun Head(text: String, modifier: Modifier = Modifier, content: Boolean = false) = Txt(text, 18f, 700, modifier = modifier, lines = 1, line = 1.1f, content = content)

/** A row's title, with "All" at the end when there is more. */
@Composable
fun RowHead(text: String, modifier: Modifier = Modifier, onAll: (() -> Unit)? = null) =
    Row(modifier.fillMaxWidth().padding(horizontal = 16.dp).height(28.dp), verticalAlignment = Alignment.CenterVertically) {
        Head(text, Modifier.weight(1f))
        if (onAll != null) Txt(stringResource(R.string.filter_all), 14f, 500, P.Accent,
            modifier = Modifier.tap(RoundedCornerShape(8.dp), onClick = onAll).padding(horizontal = 6.dp, vertical = 4.dp))
    }

/** How much was watched, along the bottom of a picture. */
@Composable
fun BoxScope.Watched(p: Float?, h: Dp = 4.dp) {
    if (p != null) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(h).background(Color(0x99000000))) {
        Box(Modifier.fillMaxWidth(p).fillMaxHeight().background(P.Accent))
    }
}

/** Watched: a check in the accent. */
@Composable
fun BoxScope.Seen() = Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(20.dp).background(P.Accent, CircleShape), contentAlignment = Alignment.Center) {
    Ico(Lu.CheckBold, 13.dp, P.OnAccent)
}

/** Soft light from a picture behind the top of a page. */
@Composable
fun Glow(path: String?, height: Dp, alpha: Float) {
    if (path == null) return
    Box(Modifier.fillMaxWidth().height(height).clipToBounds()) {
        ServerImage(path, 320, 180, Modifier.fillMaxSize().graphicsLayer { scaleX = 1.2f; scaleY = 1.2f; this.alpha = alpha }.blur(38.dp), blur = 18)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to P.Bg.copy(alpha = 0.25f), 0.92f to P.Bg, 1f to P.Bg)))
    }
}

/** The size of a picture to ask the server for, in its pixels (big screens: capped). */
@Composable
fun screenPx(w: Dp): Int = (w.value * androidx.compose.ui.platform.LocalDensity.current.density).toInt().coerceIn(120, 1440)

@Composable fun screenWidth(): Dp = LocalConfiguration.current.screenWidthDp.dp

/** On or off, as in the mockups: the accent when on. */
@Composable
fun Toggle(on: Boolean, modifier: Modifier = Modifier, onChange: (() -> Unit)? = null) {
    val x by androidx.compose.animation.core.animateDpAsState(if (on) 0.dp else 20.dp, label = "toggle")
    Box(modifier.size(48.dp, 28.dp).background(if (on) P.Accent else P.Faint, RoundedCornerShape(14.dp))
        .then(if (onChange != null) Modifier.tap(RoundedCornerShape(14.dp), role = Role.Switch, onClick = onChange) else Modifier).padding(3.dp)) {
        Box(Modifier.align(Alignment.CenterEnd).offset(x = -x).size(22.dp).background(Color.White, CircleShape))
    }
}

/** A sheet from the bottom, its handle on top. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp), containerColor = P.Sheet, contentColor = P.Text,
        scrimColor = Color(0xA8050608), dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 14.dp).size(38.dp, 4.dp).background(P.Faint, RoundedCornerShape(2.dp)))
        }, contentWindowInsets = { WindowInsets(0) }) {
        CompositionLocalProvider(LocalIndication provides ripple(color = Color.White)) { content() }
        Spacer(Modifier.height(10.dp + bottomBar()))
    }

@Composable
fun SheetRow(icon: ImageVector?, text: String, onClick: () -> Unit, modifier: Modifier = Modifier, danger: Boolean = false, on: Boolean = false,
             detail: String? = null, content: Boolean = false, end: @Composable (() -> Unit)? = null) =
    Row(modifier.fillMaxWidth().tap(onClick = onClick).heightIn(min = 54.dp).padding(horizontal = 22.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        if (icon != null) Ico(icon, 22.dp, if (danger) P.Danger else if (on) P.Accent else P.Dim)
        Column(Modifier.weight(1f)) {
            Txt(text, 16.5f, if (on) 600 else 400, if (danger) P.Danger else P.Text, lines = 2, content = content)
            if (detail != null) Txt(detail, 13f, color = P.Dim, lines = 2)
        }
        if (end != null) end() else if (on) Ico(Lu.Check, 20.dp, P.Accent)
    }

@Composable fun SheetLine() = Box(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(1.dp).background(P.Line))
@Composable fun SheetTitle(text: String, content: Boolean = false) = Head(text, Modifier.padding(start = 22.dp, end = 22.dp, bottom = 10.dp).fillMaxWidth(), content)

/** One of a list: the chosen one marked; a choice closes the sheet. */
@Composable
fun <T> PickSheet(title: String, options: List<Pair<T, String>>, selected: T?, onDismiss: () -> Unit, note: String? = null, onPick: (T) -> Unit) = Sheet(onDismiss) {
    SheetTitle(title)
    if (note != null) Txt(note, 13.5f, color = P.Dim, modifier = Modifier.padding(start = 22.dp, end = 22.dp, bottom = 8.dp))
    androidx.compose.foundation.lazy.LazyColumn(Modifier.weight(1f, fill = false)) {
        items(options.size) { i -> val (v, t) = options[i]
            SheetRow(null, t, { onPick(v); onDismiss() }, on = v == selected, content = true) }
    }
}

/** For what goes on after its sheet or page has closed (a mark, a removal). The shell gives its own. */
val LocalContextScope = staticCompositionLocalOf<kotlinx.coroutines.CoroutineScope> { error("No scope") }

/** A title or name inside an interface text: its own direction, apart from what is around it. */
fun iso(s: String) = "\u2068$s\u2069"
