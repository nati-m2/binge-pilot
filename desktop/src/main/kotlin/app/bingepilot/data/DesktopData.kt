package app.bingepilot.data

import android.content.Context
import app.bingepilot.AppContainer
import app.bingepilot.BingePilotApp
import app.bingepilot.core.Item
import java.io.File
import okhttp3.OkHttpClient

/** Plex tokens, in the user's own settings file ([app.bingepilot.desktop.Config]). */
class TokenStore(context: Context) {
    private val c = (context.applicationContext as BingePilotApp).config
    var accountToken: String? get() = c["accountToken"]; set(v) { c["accountToken"] = v }
    var serverToken: String? get() = c["serverToken"]; set(v) { c["serverToken"] = v }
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

/** Not on the desktop yet: there is no Windows release to look for (CLAUDE.md), and its button is left out. */
@Suppress("UNUSED_PARAMETER")
object Updater {
    data class Release(val version: String, val code: Long, val url: String, val size: Long)
    suspend fun check(http: OkHttpClient): Result<Release?> = Result.failure(UnsupportedOperationException())
    suspend fun download(http: OkHttpClient, ctx: Context, rel: Release, progress: (Float) -> Unit): File = throw UnsupportedOperationException()
    fun install(ctx: Context, apk: File) {}
}
