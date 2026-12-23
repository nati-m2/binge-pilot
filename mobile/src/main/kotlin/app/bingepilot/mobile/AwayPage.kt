package app.bingepilot.mobile

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.data.Connection
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.Screen
import kotlinx.coroutines.delay
import java.io.IOException

/** A page that couldn't load: not reaching the server is explained, anything else is said as it is. */
@Composable
fun Problem(e: Throwable, modifier: Modifier = Modifier, bar: Boolean = false, back: Boolean = false, onRetry: () -> Unit) = Box(modifier) {
    if (e is IOException) Away(onRetry, bottom = 24.dp)
    else Column(Modifier.align(Alignment.Center).padding(36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Badge(Lu.Alert)
        Spacer(Modifier.height(24.dp))
        Txt(stringResource(R.string.error_generic, iso(e.message ?: e.javaClass.simpleName)), 16f, color = P.Body, line = 1.5f, align = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        MainBtn(stringResource(R.string.retry), onRetry, icon = Lu.Refresh)
    }
    if (bar) { val nav = LocalNav.current; BrandBar(Modifier.padding(top = topBar())) { nav.push(Screen.Settings) } }
    if (back) { val nav = LocalNav.current
        IconBtn(Lu.Back, stringResource(R.string.back), { nav.pop() }, Modifier.padding(top = topBar() + 6.dp, start = 12.dp), glass = true) }
}

/** A page's own picture when it has nothing else to show. */
@Composable
fun Badge(icon: ImageVector) = Box(Modifier.size(120.dp).background(P.Surface, CircleShape), contentAlignment = Alignment.Center) { Ico(icon, 52.dp, P.Accent) }

/**
 * The server isn't reachable from here: what can be watched anyway, and what will bring it back. Tries again by itself.
 * [onDownloads]: before the pages are up, what opens them at the downloads.
 */
@Composable
fun Away(onRetry: () -> Unit, bottom: androidx.compose.ui.unit.Dp = 20.dp + bottomBar(), onDownloads: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val app = LocalContextApp()
    val off = rememberOffline()
    val again by rememberUpdatedState(onRetry)
    fun retry() { off.again(); again() }
    val saved by off.store.saved.collectAsState()
    val some = remember(saved) { off.hasAny() }
    var address by remember { mutableStateOf<Connection?>(null) }
    val online by off.online.collectAsState()
    val was = remember { booleanArrayOf(online) }
    LaunchedEffect(online) { if (online && !was[0]) again(); was[0] = online }
    var joined by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val now = cm.activeNetwork
        val seen = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { if (network != now) joined++ }
        }
        runCatching { cm.registerDefaultNetworkCallback(seen) }
        onDispose { runCatching { cm.unregisterNetworkCallback(seen) } }
    }
    // A moment for the new network to settle
    LaunchedEffect(joined) { if (joined > 0) { delay(1200); retry() } }
    val glow = Color(0xFF1D2530)
    Column(Modifier.fillMaxSize().drawBehind {
        drawRect(Brush.radialGradient(0f to glow, 0.75f to Color.Transparent, center = Offset(size.width / 2, size.height * 0.34f), radius = size.width * 1.1f))
    }.padding(start = 16.dp, end = 16.dp, bottom = bottom), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Badge(Lu.WifiOff)
        Spacer(Modifier.height(28.dp))
        Txt(stringResource(R.string.m_away_title), 26f, 800, line = 1.2f, align = TextAlign.Center, modifier = Modifier.padding(horizontal = 20.dp))
        Spacer(Modifier.height(12.dp))
        Txt(stringResource(R.string.m_away_body), 16f, color = P.Dim, line = 1.55f, align = TextAlign.Center, modifier = Modifier.padding(horizontal = 20.dp))
        Spacer(Modifier.weight(1.2f))
        val wifi = { runCatching { ctx.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }; Unit }
        if (some) {
            val nav = if (onDownloads == null) LocalNav.current else null
            MainBtn(stringResource(R.string.m_dl_go), { if (nav != null) nav.toDownloads() else onDownloads!!() }, Modifier.fillMaxWidth(), Lu.Download)
        } else MainBtn(stringResource(R.string.m_wifi_settings), wifi, Modifier.fillMaxWidth(), Lu.Wifi)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MainBtn(stringResource(R.string.retry), { retry() }, Modifier.weight(1f), Lu.Refresh, second = true, size = 15f)
            if (app.activeConnection() != null) MainBtn(stringResource(R.string.m_address_short), { address = app.activeConnection() }, Modifier.weight(1f), Lu.Globe, second = true, size = 15f)
        }
    }
    address?.let { c -> AddressSheet(c, { address = null }) { retry() } }
}
