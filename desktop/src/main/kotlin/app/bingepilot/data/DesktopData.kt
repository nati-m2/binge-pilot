package app.bingepilot.data

import android.content.Context
import app.bingepilot.AppContainer
import app.bingepilot.BingePilotApp
import app.bingepilot.core.Item
import app.bingepilot.core.OpenSubtitles
import com.sun.jna.Platform
import com.sun.jna.platform.win32.Crypt32Util
import java.util.Base64

/**
 * Server tokens, in the user's own settings file ([app.bingepilot.desktop.Config]). The OpenSubtitles sign-in holds a
 * password, so it is kept there only encrypted for this Windows user (DPAPI); elsewhere only until the app closes.
 */
class TokenStore(context: Context) : OpenSubtitles.Saved {
    private val c = (context.applicationContext as BingePilotApp).config
    var accountToken: String? get() = c["accountToken"]; set(v) { c["accountToken"] = v }
    var serverToken: String? get() = c["serverToken"]; set(v) { c["serverToken"] = v }
    var connections: String? get() = c["logins"]; set(v) { c["logins"] = v }
    fun clear() = c.setAll(mapOf("accountToken" to null, "serverToken" to null))

    override var osUser: String? get() = secret("osUser"); set(v) = secret("osUser", v)
    override var osPassword: String? get() = secret("osPassword"); set(v) = secret("osPassword", v)
    override var osToken: String? get() = secret("osToken"); set(v) = secret("osToken", v)
    override var osHost: String? get() = secret("osHost"); set(v) = secret("osHost", v)

    private val memory = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun secret(k: String): String? {
        if (!Platform.isWindows()) return memory[k]
        val b64 = c[k] ?: return null
        return runCatching { String(Crypt32Util.cryptUnprotectData(Base64.getDecoder().decode(b64)), Charsets.UTF_8) }.getOrNull()
    }

    private fun secret(k: String, v: String?) {
        if (!Platform.isWindows()) { if (v == null) memory.remove(k) else memory[k] = v; return }
        c[k] = v?.let { Base64.getEncoder().encodeToString(Crypt32Util.cryptProtectData(it.toByteArray(Charsets.UTF_8))) }
    }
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
