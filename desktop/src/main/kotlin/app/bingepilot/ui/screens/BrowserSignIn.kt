package app.bingepilot.ui.screens

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import app.bingepilot.desktop.Strings
import app.bingepilot.ui.PillButton
import java.net.URI
import kotlin.concurrent.thread

/** Opens the page behind the sign-in screen's QR code in this computer's browser: no phone needed. */
object BrowserSignIn {
    /** Replaced in tests. */
    internal var browse: (String) -> Unit = { url ->
        // Not on the UI thread: starting a browser can take a while
        thread(isDaemon = true) {
            runCatching { java.awt.Desktop.getDesktop().browse(URI(url)) }.onFailure { android.util.Log.w("BingePilot", "browser: ${it.javaClass.simpleName}") }
        }
    }

    // Only Windows has this button, so its text isn't in the TV app's strings.xml
    private val text = mapOf("en" to "Sign in with the browser", "he" to "התחברות דרך הדפדפן", "ar" to "تسجيل الدخول عبر المتصفح",
        "es" to "Iniciar sesión en el navegador", "fr" to "Se connecter dans le navigateur", "de" to "Im Browser anmelden",
        "pt" to "Entrar pelo navegador", "ru" to "Войти через браузер")
    internal val label get() = text[Strings.language.tag.substringBefore('-')] ?: text.getValue("en")

    @Composable
    fun Button(url: String) {
        val focus = remember { FocusRequester() }
        PillButton(label, { browse(url) }, Modifier.focusRequester(focus))
        Spacer(Modifier.height(28.dp))
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    }
}
