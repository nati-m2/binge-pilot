package app.bingepilot.player

import android.content.Context
import android.util.TypedValue
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.core.view.children
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.SubtitleView

/**
 * Where the engine puts the picture and the subtitles, which it sizes for a TV across the room. Here the subtitles are
 * sized for a screen in the hand, whatever height the picture has at the moment, and the picture can fill the screen.
 */
@OptIn(UnstableApi::class)
class VideoHost(ctx: Context, private val subScale: () -> Int) : FrameLayout(ctx) {
    var fill = false
        set(v) { if (field != v) { field = v; fit() } }

    // Posted: the engine sets its own size right after it adds its views, and a size can't change during a layout
    override fun onViewAdded(child: View?) { super.onViewAdded(child); post { fit() } }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); post { fit() } }

    private fun fit() = children.forEach { v ->
        when (v) {
            is AspectRatioFrameLayout -> v.resizeMode = if (fill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            is SubtitleView -> v.setFixedTextSize(TypedValue.COMPLEX_UNIT_DIP, textSize(height / resources.displayMetrics.density) * subScale() / 80f)
        }
    }

    companion object {
        /** Medium text for a picture [h] dp high: 23dp on a phone's full screen, 17dp above the controls, less in a small window. */
        fun textSize(h: Float) = if (h < 180) h * 0.085f else 10f + h * 0.0316f
    }
}
