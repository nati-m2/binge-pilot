package android.widget

import android.app.Activity
import android.content.Context
import android.view.View
import app.bingepilot.desktop.player.VideoSurface

/** The player's video host: here a native window mpv draws into. */
class FrameLayout(ctx: Context) : View() {
    internal val surface = VideoSurface(ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)).also { (ctx as? Activity)?.owned?.add(it) }
}
