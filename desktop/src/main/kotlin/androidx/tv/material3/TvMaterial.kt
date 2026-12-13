package androidx.tv.material3

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyRepeat
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex

/*
 * The part of Compose for TV the screens use, for the desktop: Google's library is Android only. Same names, the
 * same look on focus, and the mouse on top (a click, right click for the long press, a light frame under the pointer).
 */

val LocalContentColor = compositionLocalOf { Color.White }
val LocalTextStyle = compositionLocalOf { TextStyle(fontSize = 16.sp) }

class ColorScheme(val primary: Color, val onSurface: Color)

fun darkColorScheme(primary: Color, background: Color, surface: Color, onSurface: Color, onBackground: Color, error: Color) =
    ColorScheme(primary, onSurface)

@Composable
fun MaterialTheme(colorScheme: ColorScheme, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalContentColor provides colorScheme.onSurface, content = content)

@Composable
fun Text(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified, style: TextStyle = LocalTextStyle.current,
         textAlign: TextAlign? = null, softWrap: Boolean = true, maxLines: Int = Int.MAX_VALUE, overflow: TextOverflow = TextOverflow.Clip) {
    val c = color.takeOrElse { style.color.takeOrElse { LocalContentColor.current } }
    BasicText(text, modifier, style.merge(TextStyle(color = c, textAlign = textAlign ?: style.textAlign)), softWrap = softWrap, maxLines = maxLines, overflow = overflow)
}

@Composable
fun Icon(icon: ImageVector, contentDescription: String?, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) =
    Image(icon, contentDescription, modifier.defaultMinSize(1.dp, 1.dp), colorFilter = ColorFilter.tint(tint))

class Border(val border: BorderStroke, @Suppress("UNUSED_PARAMETER") inset: Dp = 0.dp, val shape: Shape? = null) {
    companion object { val None: Border? = null }
}

class ClickableSurfaceShape(val shape: Shape)
class ClickableSurfaceColors(val container: Color, val content: Color, val focusedContainer: Color, val focusedContent: Color)
class ClickableSurfaceScale(val focused: Float)
class ClickableSurfaceBorder(val idle: Border?, val focused: Border?)
object ClickableSurfaceGlow

object ClickableSurfaceDefaults {
    fun shape(shape: Shape) = ClickableSurfaceShape(shape)
    fun colors(containerColor: Color = Color(0xFF262A32), contentColor: Color = Color.Unspecified,
               focusedContainerColor: Color = Color(0xFFEDEDED), focusedContentColor: Color = contentColor) =
        ClickableSurfaceColors(containerColor, contentColor, focusedContainerColor, focusedContentColor)
    fun scale(focusedScale: Float = 1.1f) = ClickableSurfaceScale(focusedScale)
    fun border(border: Border? = null, focusedBorder: Border? = border) = ClickableSurfaceBorder(border, focusedBorder)
    fun glow() = ClickableSurfaceGlow
}

private val Hover = BorderStroke(1.5.dp, Color(0x66FFFFFF))

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Surface(
    onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null,
    shape: ClickableSurfaceShape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
    colors: ClickableSurfaceColors = ClickableSurfaceDefaults.colors(),
    scale: ClickableSurfaceScale = ClickableSurfaceDefaults.scale(),
    border: ClickableSurfaceBorder = ClickableSurfaceDefaults.border(),
    @Suppress("UNUSED_PARAMETER") glow: ClickableSurfaceGlow = ClickableSurfaceGlow,
    content: @Composable BoxScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val hovered by source.collectIsHoveredAsState()
    val click by rememberUpdatedState(onClick)
    val long by rememberUpdatedState(onLongClick)
    val me = remember { FocusRequester() }
    // OK acts when it is let go; held, it is the long press
    var down by remember { mutableStateOf(false) }
    val grown by animateFloatAsState(if (focused) scale.focused else 1f, tween(200), label = "scale")
    val front by animateFloatAsState(if (focused) 0.5f else 0f, label = "front")
    val ink = (if (focused) colors.focusedContent else colors.content).takeOrElse { LocalContentColor.current }
    val frame = (if (focused) border.focused else border.idle)?.let { it.border to (it.shape ?: shape.shape) }
        ?: if (hovered && !focused) Hover to shape.shape else null
    CompositionLocalProvider(LocalContentColor provides ink) {
        Box(modifier.zIndex(front)
            .onKeyEvent { e ->
                val ok = e.key == Key.Enter || e.key == Key.NumPadEnter || e.key == Key.DirectionCenter
                when {
                    e.type == KeyEventType.KeyDown && e.key == Key.M && long != null -> { long?.invoke(); true }
                    !ok -> false
                    e.type == KeyEventType.KeyUp -> { if (down) { down = false; click() }; true }
                    KeyRepeat.count == 0 -> { down = true; true }
                    down && long != null && KeyRepeat.count >= 4 -> { down = false; long?.invoke(); true }
                    else -> true
                }
            }
            .onPointerEvent(PointerEventType.Press) { e -> if (e.buttons.isSecondaryPressed) long?.let { runCatching { me.requestFocus() }; it() } }
            .pointerInput(onLongClick != null) { detectTapGestures(
                // With nothing to do on a long press, a slow click is still a click
                onLongPress = if (onLongClick == null) null else { _ -> runCatching { me.requestFocus() }; long?.invoke() }) {
                runCatching { me.requestFocus() }; click()
            } }
            .semantics(mergeDescendants = true) { role = Role.Button; onClick { click(); true } }
            .hoverable(source).focusRequester(me).focusable(interactionSource = source)
            .scale(grown)
            .then(if (frame != null) Modifier.border(frame.first, frame.second) else Modifier)
            .background(if (focused) colors.focusedContainer else colors.container, shape.shape)
            .clip(shape.shape),
            propagateMinConstraints = true) { Box(content = content) }
    }
}
