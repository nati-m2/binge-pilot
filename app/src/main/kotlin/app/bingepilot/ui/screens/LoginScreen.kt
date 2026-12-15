package app.bingepilot.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.ui.*
import kotlinx.coroutines.delay

@Composable
fun LoginScreen() {
    val app = LocalContextApp()
    val nav = LocalNav.current
    var code by remember { mutableStateOf<String?>(null) }
    var qr by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf(R.string.login_waiting) }
    var error by remember { mutableStateOf<Throwable?>(null) }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(attempt) {
        error = null
        runCatching {
            while (true) {
                // Two pins: the short code to type at plex.tv/link, and a strong one behind the QR
                val pin = app.account.createPin()
                val strong = runCatching { app.account.createPin(strong = true) }.getOrNull()
                code = pin.code
                qr = strong?.let { app.account.authUrl(it) }
                status = R.string.login_waiting
                // Pins live ~15 min; poll every 2s
                val deadline = System.currentTimeMillis() + (pin.expiresIn ?: 900) * 1000L
                while (System.currentTimeMillis() < deadline) {
                    delay(2000)
                    val token = app.account.checkPin(pin.id).authToken?.takeIf { it.isNotEmpty() }
                        ?: strong?.let { runCatching { app.account.checkPin(it.id).authToken }.getOrNull() }
                    if (!token.isNullOrEmpty()) {
                        // Kept aside until a server is chosen: the active sign-in stays as it is until then
                        app.pendingAccount = token
                        nav.replaceAll(Screen.Servers)
                        return@LaunchedEffect
                    }
                }
                status = R.string.login_expired
            }
        }.onFailure { error = it }
    }

    error?.let { ErrorView(it) { attempt++ }; return }
    Centered {
        Text(stringResource(R.string.login_title), style = Type.H1)
        Spacer(Modifier.height(12.dp))
        // QR first: on the start side (left in English, right in Hebrew)
        Row(verticalAlignment = Alignment.CenterVertically) {
            qr?.let { url ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    QrCode(url, Modifier.size(280.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.login_qr), style = Type.Body)
                    Text(stringResource(R.string.login_qr_note), style = Type.Meta)
                }
                Spacer(Modifier.width(56.dp))
                Box(Modifier.width(1.dp).height(280.dp).background(Pal.TextDim.copy(alpha = 0.4f)))
                Spacer(Modifier.width(56.dp))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.login_step1), style = Type.Body)
                Text("plex.tv/link", style = Type.H2.copy(color = Pal.Accent))
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.login_step2), style = Type.Body)
                Spacer(Modifier.height(16.dp))
                Text(code ?: "····", style = TextStyle(fontSize = 64.sp, fontWeight = FontWeight.Bold, color = Pal.Text, letterSpacing = 12.sp))
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(stringResource(status), style = Type.Meta)
        Spacer(Modifier.height(14.dp))
        // The other way in: a Jellyfin server (its own sign-in, no plex.tv). The only button, so it has focus.
        val jellyfin = remember { FocusRequester() }
        PillButton(stringResource(R.string.jf_use), { nav.push(Screen.Jellyfin) }, Modifier.focusRequester(jellyfin))
        LaunchedEffect(Unit) { delay(100); runCatching { jellyfin.requestFocus() } }
    }
}

/**
 * QR code in the app's style: soft square cells, rounded orange corner eyes, the app mark in the middle
 * (error correction M still covers it), on a white rounded card.
 */
@Composable
private fun QrCode(text: String, modifier: Modifier = Modifier) {
    val m = remember(text) {
        QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M))
    }
    val logo = ImageBitmap.imageResource(R.drawable.ic_launcher_fg)
    val ink = Color(0xFF14171D)
    val accent = Pal.Accent
    Box(modifier.clip(RoundedCornerShape(18.dp)).background(Color.White).padding(14.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val n = m.width
            val cell = size.minDimension / n
            // Corner eyes (7x7) and the middle logo area are drawn separately
            val eyes = listOf(0 to 0, n - 7 to 0, 0 to n - 7)
            fun inEye(x: Int, y: Int) = eyes.any { (ex, ey) -> x in ex until ex + 7 && y in ey until ey + 7 }
            val logoCells = (n * 0.2f).toInt().let { if ((n - it) % 2 == 1) it + 1 else it }
            val lo = (n - logoCells) / 2
            fun inLogo(x: Int, y: Int) = x in lo until lo + logoCells && y in lo until lo + logoCells
            for (y in 0 until n) for (x in 0 until n) {
                // Nearly full squares with soft corners: round dots looked nice but cost contrast at a distance
                if (m[x, y] && !inEye(x, y) && !inLogo(x, y))
                    drawRoundRect(ink, Offset(x * cell + cell * 0.04f, y * cell + cell * 0.04f), Size(cell * 0.92f, cell * 0.92f),
                        CornerRadius(cell * 0.3f))
            }
            eyes.forEach { (ex, ey) ->
                val o = Offset(ex * cell, ey * cell)
                drawRoundRect(accent, o + Offset(cell * 0.5f, cell * 0.5f), Size(cell * 6, cell * 6),
                    CornerRadius(cell * 2f), style = Stroke(cell))
                drawRoundRect(ink, o + Offset(cell * 2, cell * 2), Size(cell * 3, cell * 3), CornerRadius(cell))
            }
            // App mark on a white tile
            val tile = logoCells * cell
            val tl = Offset(lo * cell, lo * cell)
            drawRoundRect(Color.White, tl, Size(tile, tile), CornerRadius(cell * 1.5f))
            val pad = cell * 0.6f
            drawRoundRect(ink, tl + Offset(pad, pad), Size(tile - 2 * pad, tile - 2 * pad), CornerRadius(cell * 1.2f))
            drawImage(logo, dstOffset = IntOffset((tl.x + pad).toInt(), (tl.y + pad).toInt()),
                dstSize = IntSize((tile - 2 * pad).toInt(), (tile - 2 * pad).toInt()))
        }
    }
}
