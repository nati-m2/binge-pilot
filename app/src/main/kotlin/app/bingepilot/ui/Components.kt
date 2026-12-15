package app.bingepilot.ui

import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.basicMarquee
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.tv.material3.*
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.Tag
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import coil3.compose.AsyncImage

// Sizes in px requested from the server; match the dp size at 1080p/2x density
const val POSTER_W = 300
const val POSTER_H = 450
const val THUMB_W = 400
const val THUMB_H = 225

@Composable
fun ServerImage(path: String?, w: Int, h: Int, modifier: Modifier = Modifier, blur: Int = 0) {
    val server = LocalServer.current
    val url = remember(path, w, h, blur) { server?.imageUrl(path, w, h, blur) }
    Box(modifier.background(Pal.SurfaceHi)) {
        if (url != null) AsyncImage(
            model = url, contentDescription = null,
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
    }
}

val LocalServer = staticCompositionLocalOf<app.bingepilot.core.MediaServer?> { null }

/** The personal list's own words: Watchlist strings become Favorites ones where the list is favorites (Jellyfin). */
fun listRes(server: app.bingepilot.core.MediaServer?, res: Int): Int =
    if (server?.personalList?.kind != app.bingepilot.core.ListKind.Favorites) res else when (res) {
        R.string.watchlist -> R.string.favorites
        R.string.watchlist_add -> R.string.favorites_add
        R.string.watchlist_remove -> R.string.favorites_remove
        R.string.watchlist_empty -> R.string.favorites_empty
        else -> res
    }

/** Focusable card; long press or the menu key opens the context menu. */
@Composable
fun FocusCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onMenu: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    Surface(
        onClick = onClick,
        onLongClick = onMenu,
        modifier = modifier.onPreviewKeyEvent {
            if (onMenu != null && it.type == KeyEventType.KeyUp && it.key == Key.Menu) { onMenu(); true } else false
        },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(6.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Pal.Surface, focusedContainerColor = Pal.Surface,
            contentColor = Pal.Text, focusedContentColor = Pal.Text,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f),
        border = ClickableSurfaceDefaults.border(
            focusedBorder = Border(BorderStroke(3.dp, Pal.Accent), shape = RoundedCornerShape(6.dp)),
        ),
        glow = ClickableSurfaceDefaults.glow(),
        content = content,
    )
}

@Composable
fun PosterCard(item: Item, onClick: () -> Unit, onMenu: (() -> Unit)? = null, width: Dp = 150.dp,
               subtitle: String? = cardSubtitle(item), dim: Boolean = false, focusRequester: FocusRequester? = null) {
    Column(Modifier.width(width)) {
        var focused by remember { mutableStateOf(false) }
        val m = Modifier.width(width).aspectRatio(2f / 3f).onFocusChanged { focused = it.isFocused }
        FocusCard(onClick, if (focusRequester != null) m.focusRequester(focusRequester) else m, onMenu) {
            ServerImage(item.posterPath, POSTER_W, POSTER_H, Modifier.fillMaxSize())
            // Watchlist entries the server doesn't have
            if (dim) Box(Modifier.fillMaxSize().background(Color(0x990B0E14)))
            WatchBadge(item, Modifier.align(Alignment.TopEnd))
            item.progress?.let { ProgressLine(it, Modifier.align(Alignment.BottomCenter)) }
        }
        Spacer(Modifier.height(6.dp))
        CardLabel(cardTitle(item), subtitle, focused = focused)
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun CardLabel(title: String, sub: String?, highlight: Boolean = false, focused: Boolean = false) {
    val center = androidx.compose.ui.text.style.TextAlign.Center
    // Focused: a name too long for the card scrolls instead of ending in "…"
    val m = if (focused) Modifier.fillMaxWidth().basicMarquee(iterations = Int.MAX_VALUE) else Modifier.fillMaxWidth()
    val cut = if (focused) TextOverflow.Clip else TextOverflow.Ellipsis
    Text(title, style = Type.Small.copy(fontSize = 11.5.sp, color = if (highlight) Pal.Accent else Pal.Text, textAlign = center),
        maxLines = 1, overflow = cut, modifier = m)
    sub?.let { Text(it, style = Type.Small.copy(fontSize = 10.5.sp, color = if (highlight) Pal.Accent else Color(0xFFC9CFDB), textAlign = center),
        maxLines = 1, overflow = cut, modifier = m) }
}

@Composable
fun ThumbCard(item: Item, onClick: () -> Unit, onMenu: (() -> Unit)? = null, width: Dp = 240.dp, focusRequester: FocusRequester? = null) {
    Column(Modifier.width(width)) {
        var focused by remember { mutableStateOf(false) }
        val m = Modifier.width(width).aspectRatio(16f / 9f).onFocusChanged { focused = it.isFocused }
        FocusCard(onClick, if (focusRequester != null) m.focusRequester(focusRequester) else m, onMenu) {
            ServerImage(item.thumb ?: item.art, THUMB_W, THUMB_H, Modifier.fillMaxSize())
            WatchBadge(item, Modifier.align(Alignment.TopEnd))
            item.progress?.let { ProgressLine(it, Modifier.align(Alignment.BottomCenter)) }
        }
        Spacer(Modifier.height(6.dp))
        CardLabel(cardTitle(item), cardSubtitle(item), focused = focused)
    }
}

fun cardTitle(m: Item) = if (m.type == ItemType.Episode) m.showTitle ?: m.title else m.title

fun cardSubtitle(m: Item): String? = when (m.type) {
    ItemType.Episode -> "S${m.parentIndex ?: 0} • E${m.index ?: 0} · ${m.title}"
    ItemType.Season -> null
    else -> m.year?.toString()
}

/** Dark corner tab: unwatched count for shows/seasons, a check once watched. */
@Composable
fun WatchBadge(item: Item, modifier: Modifier = Modifier) {
    val unwatched = item.unwatchedLeaves
    when {
        (item.type == ItemType.Show || item.type == ItemType.Season) && unwatched != null && unwatched > 0 ->
            Box(modifier.heightIn(min = 20.dp).widthIn(min = 20.dp)
                .background(Color(0xD90B0E14), RoundedCornerShape(bottomStart = 5.dp)).padding(horizontal = 5.dp),
                contentAlignment = Alignment.Center) {
                Text("$unwatched", style = Type.Small.copy(color = Pal.Text, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold))
            }
        item.isWatched -> WatchedCorner(modifier, size = 20.dp)
    }
}

@Composable
fun ProgressLine(p: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(4.dp).background(Color(0x99000000))) {
        Box(Modifier.fillMaxWidth(p).fillMaxHeight().background(Pal.Accent))
    }
}

@Composable
fun PillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, danger: Boolean = false) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(24.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Pal.SurfaceHi,
            focusedContainerColor = if (danger) Pal.Danger else Pal.Accent,
            contentColor = if (danger) Pal.Danger else Pal.Text,
            focusedContentColor = Pal.OnAccent,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f),
    ) {
        Text(text, Modifier.padding(horizontal = 22.dp, vertical = 10.dp), style = Type.Body.copy(color = Color.Unspecified))
    }
}

@Composable
fun Centered(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally, content = content)

@Composable
fun LoadingView() = Centered { Spinner() }

/** Accent arc that turns; drawn, so no progress-indicator dependency. */
@Composable
fun Spinner(modifier: Modifier = Modifier, size: Dp = 40.dp) {
    val turn = androidx.compose.animation.core.rememberInfiniteTransition(label = "spin")
    val angle by turn.animateFloat(0f, 360f,
        androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(900, easing = androidx.compose.animation.core.LinearEasing)),
        label = "angle")
    val accent = Pal.Accent
    androidx.compose.foundation.Canvas(modifier.size(size)) {
        val w = 4.dp.toPx()
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        val inset = w / 2
        val box = androidx.compose.ui.geometry.Size(this.size.width - w, this.size.height - w)
        val tl = androidx.compose.ui.geometry.Offset(inset, inset)
        drawArc(Color(0x26FFFFFF), 0f, 360f, false, tl, box, style = stroke)
        drawArc(accent, angle, 100f, false, tl, box, style = stroke)
    }
}

@Composable
fun ErrorView(e: Throwable, onRetry: () -> Unit) = Centered {
    Text(stringResource(R.string.error_generic, e.message ?: e.javaClass.simpleName), style = Type.Body)
    Spacer(Modifier.height(16.dp))
    // Often the only button: focused, or the remote can't reach it. It replaces the screen's content, whose
    // focused item is gone: clear first, or the button takes focus without drawing as focused (as in AppNav)
    val retry = remember { androidx.compose.ui.focus.FocusRequester() }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    PillButton(stringResource(R.string.retry), onRetry, Modifier.focusRequester(retry))
    LaunchedEffect(e) { focus.clearFocus(force = true); kotlinx.coroutines.delay(80); runCatching { retry.requestFocus() } }
}

/**
 * Loads once per key/reload; null until the first result. A refresh that fails keeps
 * the data already shown, and a cancelled load (key changed, screen left) is never an error.
 */
@Composable
fun <T> load(vararg keys: Any?, block: suspend () -> T): State<Result<T>?> =
    produceState<Result<T>?>(null, *keys) {
        val r = try {
            Result.success(block())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
        if (r.isSuccess || value?.isSuccess != true) value = r
    }

/**
 * For the last row of a scrolling page: on focus, scroll to the very end so the row's
 * labels show. Runs after the focus bring-into-view, which would otherwise cancel it.
 */
fun Modifier.revealEndOnFocus(state: androidx.compose.foundation.ScrollState, scope: kotlinx.coroutines.CoroutineScope) =
    onFocusChanged {
        if (it.hasFocus) scope.launch { kotlinx.coroutines.delay(80); state.animateScrollTo(state.maxValue) }
    }

/** Bumps every time the screen comes back (e.g. returning from the player). */
@Composable
fun resumeTick(): Int {
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    return tick
}

fun formatDuration(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** Cast with photos; focusable so the row can be reached and scrolled with the remote. */
/** "More like this": posters of similar library titles; hidden when there are none. */
@Composable
fun SimilarRow(items: List<Item>, modifier: Modifier = Modifier) {
    if (items.isEmpty()) return
    val nav = LocalNav.current
    Column(modifier) {
        SectionHeader(stringResource(R.string.similar))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)) {
            items(items, key = { it.id }) { m -> PosterCard(m, { app.bingepilot.ui.screens.openItem(nav, m) }, width = 120.dp) }
        }
    }
}

@Composable
fun CastRow(roles: List<Tag>, modifier: Modifier = Modifier, title: String? = null) {
    if (roles.isEmpty()) return
    val nav = LocalNav.current
    Column(modifier) {
        SectionHeader(title ?: stringResource(R.string.cast))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(18.dp),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)) {
            items(roles.take(20), key = { it.name + it.role }) { r ->
                Column(Modifier.width(120.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Surface(
                        onClick = { r.id?.let { nav.push(Screen.Person(it, r.name, r.thumb)) } },
                        modifier = Modifier.size(104.dp),
                        shape = ClickableSurfaceDefaults.shape(CircleShape),
                        colors = ClickableSurfaceDefaults.colors(containerColor = Pal.SurfaceHi, focusedContainerColor = Pal.SurfaceHi),
                        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(3.dp, Pal.Accent), shape = CircleShape)),
                        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
                    ) {
                        // 208px = 104dp at 2x
                        if (r.thumb != null) ServerImage(r.thumb, 208, 208, Modifier.fillMaxSize())
                        else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(r.name.take(1), style = Type.H2.copy(color = Pal.TextDim))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(r.name, style = Type.Small.copy(color = Pal.Text), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    r.role?.let { Text(it, style = Type.Small, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
}
