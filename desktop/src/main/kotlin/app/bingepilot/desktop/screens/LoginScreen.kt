package app.bingepilot.desktop.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bingepilot.desktop.Container
import app.bingepilot.desktop.Pal
import kotlinx.coroutines.delay

/** plex.tv PIN sign-in: opens the Plex page in the browser, and shows the short code for plex.tv/link. */
@Composable
fun LoginScreen(app: Container, done: () -> Unit) {
    var code by remember { mutableStateOf<String?>(null) }
    var authUrl by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("Getting a code…") }
    LaunchedEffect(Unit) {
        while (true) {
            val pin = runCatching { app.account.createPin(strong = true) }.getOrElse { status = "No connection to plex.tv"; delay(5000); continue }
            val short = runCatching { app.account.createPin() }.getOrNull()
            authUrl = app.account.authUrl(pin); code = short?.code
            status = "Waiting for you to sign in…"
            val until = System.currentTimeMillis() + 10 * 60_000
            while (System.currentTimeMillis() < until) {
                delay(2000)
                val token = runCatching { app.account.checkPin(pin.id).authToken }.getOrNull()
                    ?: short?.let { s -> runCatching { app.account.checkPin(s.id).authToken }.getOrNull() }
                if (token != null) {
                    app.config.accountToken = token
                    status = "Finding your server…"
                    if (runCatching { app.connectFirst() }.getOrDefault(false)) { done(); return@LaunchedEffect }
                    status = "No server answered on this network"
                    return@LaunchedEffect
                }
            }
        }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Sign in to Plex", color = Pal.Text, fontSize = 44.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(32.dp))
        Button(onClick = { authUrl?.let { openBrowser(it) } }, enabled = authUrl != null) {
            Text("Sign in with the browser", fontSize = 20.sp)
        }
        Spacer(Modifier.height(32.dp))
        Text("Or go to plex.tv/link and enter", color = Pal.Dim, fontSize = 20.sp)
        Text(code?.toCharArray()?.joinToString(" ") ?: "…", color = Pal.Text, fontSize = 72.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(24.dp))
        Text(status, color = Pal.Dim, fontSize = 18.sp)
    }
}

fun openBrowser(url: String) = runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)) }
