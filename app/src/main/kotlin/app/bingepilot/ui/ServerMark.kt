package app.bingepilot.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope

/** Plate behind each server's mark. */
fun serverPlate(kind: String) = if (kind == "jellyfin") Color(0xFF101418) else Color(0xFF282A2D)

/**
 * A server type's mark on its round plate, filling this square area: Plex's chevron, Jellyfin's triangle.
 * Drawn, not the vendors' artwork. [plate] is the plate's radius as a share of half the width.
 */
fun DrawScope.drawServerMark(kind: String, plate: Float = 1f) {
    val w = size.minDimension
    drawCircle(serverPlate(kind), w / 2 * plate)
    fun p(vararg xy: Float) = Path().apply {
        moveTo(xy[0] * w, xy[1] * w)
        for (i in 2 until xy.size step 2) lineTo(xy[i] * w, xy[i + 1] * w)
        close()
    }
    if (kind == "jellyfin") {
        val brush = Brush.linearGradient(listOf(Color(0xFFAA5CC3), Color(0xFF00A4DC)),
            start = Offset(w * 0.3f, w * 0.25f), end = Offset(w * 0.7f, w * 0.75f))
        drawPath(p(0.5f, 0.24f, 0.76f, 0.70f, 0.24f, 0.70f), brush)
        drawPath(p(0.5f, 0.43f, 0.61f, 0.62f, 0.39f, 0.62f), serverPlate(kind))
    } else {
        drawPath(p(0.36f, 0.27f, 0.52f, 0.27f, 0.70f, 0.5f, 0.52f, 0.73f, 0.36f, 0.73f, 0.54f, 0.5f), Color(0xFFE5A00D))
    }
}
