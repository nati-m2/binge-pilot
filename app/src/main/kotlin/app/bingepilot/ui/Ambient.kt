package app.bingepilot.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/** A way-in screen: the page color with [AmbientLight] behind [content]. */
@Composable
fun AmbientPage(content: @Composable BoxScope.() -> Unit) =
    Box(Modifier.fillMaxSize().background(Pal.Bg)) {
        AmbientLight(Modifier.matchParentSize())
        content()
    }

/** Two soft lights drifting slowly behind the way-in screens: the accent and a cool blue. */
@Composable
fun AmbientLight(modifier: Modifier = Modifier) {
    val t by rememberInfiniteTransition(label = "ambient")
        .animateFloat(0f, (2 * Math.PI).toFloat(), infiniteRepeatable(tween(22_000, easing = LinearEasing)), label = "t")
    val accent = Pal.Accent
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val a = Offset(w * (0.30f + 0.10f * kotlin.math.cos(t)), h * (0.35f + 0.12f * kotlin.math.sin(t * 2)))
        val b = Offset(w * (0.72f + 0.10f * kotlin.math.sin(t)), h * (0.68f + 0.10f * kotlin.math.cos(t)))
        drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.13f), Color.Transparent), a, w * 0.42f), w * 0.42f, a)
        drawCircle(Brush.radialGradient(listOf(Color(0xFF3D5AFE).copy(alpha = 0.10f), Color.Transparent), b, w * 0.40f), w * 0.40f, b)
    }
}
