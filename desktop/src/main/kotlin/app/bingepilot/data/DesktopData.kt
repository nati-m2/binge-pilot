package app.bingepilot.data

import android.content.Context
import app.bingepilot.AppContainer
import app.bingepilot.BingePilotApp
import app.bingepilot.core.Item

/** Plex tokens, in the user's own settings file ([app.bingepilot.desktop.Config]). */
class TokenStore(context: Context) {
    private val c = (context.applicationContext as BingePilotApp).config
    var accountToken: String? get() = c["accountToken"]; set(v) { c["accountToken"] = v }
    var serverToken: String? get() = c["serverToken"]; set(v) { c["serverToken"] = v }
    var connections: String? get() = c["logins"]; set(v) { c["logins"] = v }
    fun clear() = c.setAll(mapOf("accountToken" to null, "serverToken" to null))
}

/** The language is applied by [app.bingepilot.desktop.Strings]. */
object Locales { fun wrap(base: Context) = base }

/** Android TV's Play Next row; Windows has none. */
@Suppress("UNUSED_PARAMETER")
object WatchNext {
    fun post(app: AppContainer, ctx: Context, items: List<Item>) {}
    fun refresh(app: AppContainer, ctx: Context) {}
    fun clear(ctx: Context) {}
}
