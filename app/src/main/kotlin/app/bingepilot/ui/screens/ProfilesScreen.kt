package app.bingepilot.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.*
import app.bingepilot.AppContainer
import app.bingepilot.BuildConfig
import app.bingepilot.Profile
import app.bingepilot.R
import app.bingepilot.app
import app.bingepilot.data.WatchNext
import app.bingepilot.ui.*
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Size
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * "Who is watching?": everyone on this device as round avatars: the Plex Home profiles of each Plex sign-in
 * and each Jellyfin user signed in here, server by server, then "Add a server". Picking someone on another
 * server connects to it (no sign-out). Opened at start-up (Settings > Server: automatic profile off, or the
 * last server didn't answer) or from the server window ([fromMenu]: Back and the current profile return).
 * A profile with a PIN opens a number pad. After a switch: Home of the new profile.
 */
@Composable
fun ProfilesScreen(fromMenu: Boolean) {
    val ctx = LocalContext.current
    val app = ctx.app
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var profiles by remember { mutableStateOf<List<Profile>?>(null) }
    var pinFor by remember { mutableStateOf<Profile?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    var pin by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        val list = runCatching { app.profiles() }.getOrDefault(emptyList()) +
            // Debug only: made-up profiles (they can't be switched to; one asks for a PIN)
            if (BuildConfig.DEBUG && app.prefs.demoProfiles) listOf(
                Profile("demo-1", "Maya", null, false, false), Profile("demo-2", "Kids", null, false, false),
                Profile("demo-3", "Dana", null, true, false)) else emptyList()
        // At start-up with nothing to choose: straight on
        if (!fromMenu && list.size < 2 && app.server != null) { nav.replaceAll(homeOrWizard(app)); return@LaunchedEffect }
        profiles = list + Profile(ADD, "", null, false, false)
    }

    fun leave() = if (fromMenu) nav.pop() else nav.replaceAll(homeOrWizard(app))
    fun switch(p: Profile, code: String?) {
        if (busy) return
        busy = true; problem = null
        scope.launch {
            val ok = try { app.switchTo(p, code) }
                catch (e: AppContainer.WrongPin) { problem = R.string.profile_wrong_pin; pin = ""; null }
                catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; false }
            busy = false
            when (ok) {
                true -> {
                    app.theme.stop()
                    SingletonImageLoader.get(ctx).memoryCache?.clear() // watched marks differ per profile
                    WatchNext.refresh(app, ctx)
                    nav.replaceAll(homeOrWizard(app))
                }
                // Another server that didn't answer, or a Home profile without access to this one
                false -> problem = if (p.login?.key != app.activeLogin()?.key) R.string.profile_unreachable else R.string.profile_failed
                null -> {}
            }
        }
    }
    fun pick(p: Profile) = when {
        p.id == ADD -> nav.push(Screen.Login)
        p.id.startsWith("demo-") && !p.hasPin -> problem = R.string.profile_failed
        p.current -> leave()
        p.hasPin -> { pinFor = p; pin = ""; problem = null }
        else -> switch(p, null)
    }

    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF181B22), Pal.Bg)))
        .onPreviewKeyEvent { e ->
            // Back from the PIN pad returns to the avatars
            if (pinFor != null && e.key == Key.Back && e.type == KeyEventType.KeyUp) { pinFor = null; problem = null; true } else false
        }, contentAlignment = Alignment.Center) {
        val list = profiles
        val target = pinFor
        when {
            list == null -> LoadingView()
            target != null -> PinPad(target, pin, busy, problem,
                onDigit = { d -> if (!busy && pin.length < 4) { pin += d; problem = null
                if (pin.length == 4) { if (target.id.startsWith("demo-")) { problem = R.string.profile_wrong_pin; pin = "" } else switch(target, pin) } } },
                onDelete = { if (pin.isNotEmpty()) pin = pin.dropLast(1) },
                onCancel = { pinFor = null; problem = null })
            else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.profile_who), style = Type.H1.copy(fontSize = 44.sp))
                Spacer(Modifier.height(40.dp))
                val first = remember { FocusRequester() }
                // Centered while they fit; scrolls with many profiles (Plex Home allows 15)
                androidx.compose.foundation.lazy.LazyRow(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(44.dp, Alignment.CenterHorizontally),
                    contentPadding = PaddingValues(horizontal = 64.dp, vertical = 16.dp)) {
                    // The server type on each avatar, once there is more than one server to tell apart
                    val servers = list.mapNotNull { it.login?.let { l -> l.kind + l.serverId } }.distinct().size
                    items(list.size) { i ->
                        val p = list[i]
                        val start = if (list.any { it.current }) p.current else i == 0
                        val badge = if (p.id == ADD) null else p.login?.takeIf { servers > 1 }?.kind
                        AvatarTile(p, { pick(p) }, if (start) Modifier.focusRequester(first) else Modifier, badge)
                    }
                }
                LaunchedEffect(list) { delay(80); runCatching { first.requestFocus() } }
                Spacer(Modifier.height(40.dp))
                when {
                    busy -> Text(stringResource(R.string.profile_switching), style = Type.Meta)
                    problem != null -> Text(stringResource(problem!!), style = Type.Meta.copy(color = Pal.Danger))
                    else -> Spacer(Modifier.height(20.dp))
                }
            }
        }
    }
}

private val AVATAR = 150.dp

/** Id of the last tile, "Add a server". */
private const val ADD = "add-server"

/** Round avatar, name under it; focus grows it and rings it in the accent. */
@Composable
private fun AvatarTile(p: Profile, onClick: () -> Unit, modifier: Modifier = Modifier, badge: String? = null) {
    var focused by remember { mutableStateOf(false) }
    // Grows with the avatar (the Surface's own focus scale), so the badge stays on its rim
    val grow by androidx.compose.animation.core.animateFloatAsState(if (focused) 1.12f else 1f, label = "badge")
    Column(Modifier.width(AVATAR + 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
      Box(Modifier.size(AVATAR)) {
        Surface(
            onClick = onClick,
            modifier = modifier.size(AVATAR).onFocusChanged { focused = it.isFocused },
            shape = ClickableSurfaceDefaults.shape(CircleShape),
            colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.Transparent),
            border = ClickableSurfaceDefaults.border(
                focusedBorder = Border(BorderStroke(4.dp, Pal.Accent), inset = 0.dp, shape = CircleShape)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
        ) { Avatar(p, Modifier.fillMaxSize()) }
        // Above the Surface, which draws over its siblings while focused
        if (badge != null) Box(Modifier.matchParentSize().zIndex(1f).graphicsLayer { scaleX = grow; scaleY = grow }) {
            ServerBadge(badge, Modifier.absoluteOffset(x = BADGE_AT.first, y = BADGE_AT.second))
        }
      }
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (p.hasPin) Icon(Ic.Lock, null, Modifier.size(16.dp), tint = if (focused) Pal.Text else Pal.TextDim)
            Text(if (p.id == ADD) stringResource(R.string.profile_add) else p.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = Type.H2.copy(color = if (focused) Pal.Text else Pal.TextDim,
                    fontWeight = if (focused) FontWeight.Bold else FontWeight.Normal, textAlign = TextAlign.Center))
        }
    }
}

private val BADGE = 40.dp
/** Top-left of the badge: its center on the avatar's rim at the top right (45°), on the right in RTL too. */
private val BADGE_AT = (AVATAR / 2 + AVATAR / 2 * 0.7071f - BADGE / 2) to (AVATAR / 2 - AVATAR / 2 * 0.7071f - BADGE / 2)

/**
 * Which server a profile is on: a small round mark set into the avatar's rim, ringed in the page color so it
 * reads as cut out of the avatar. Drawn, not the vendors' artwork: Plex's chevron, Jellyfin's triangle.
 */
@Composable
private fun ServerBadge(kind: String, modifier: Modifier = Modifier) {
    val jellyfin = kind == "jellyfin"
    androidx.compose.foundation.Canvas(modifier.size(BADGE)) {
        val r = size.minDimension / 2
        drawCircle(Color(0xFF15181E), r)                       // the cut-out ring
        drawCircle(if (jellyfin) Color(0xFF101418) else Color(0xFF282A2D), r * 0.84f)
        val w = size.width
        fun p(vararg xy: Float) = androidx.compose.ui.graphics.Path().apply {
            moveTo(xy[0] * w, xy[1] * w)
            for (i in 2 until xy.size step 2) lineTo(xy[i] * w, xy[i + 1] * w)
            close()
        }
        if (jellyfin) {
            val brush = Brush.linearGradient(listOf(Color(0xFFAA5CC3), Color(0xFF00A4DC)),
                start = androidx.compose.ui.geometry.Offset(w * 0.3f, w * 0.25f), end = androidx.compose.ui.geometry.Offset(w * 0.7f, w * 0.75f))
            drawPath(p(0.5f, 0.24f, 0.76f, 0.70f, 0.24f, 0.70f), brush)
            drawPath(p(0.5f, 0.43f, 0.61f, 0.62f, 0.39f, 0.62f), Color(0xFF101418))
        } else {
            drawPath(p(0.36f, 0.27f, 0.52f, 0.27f, 0.70f, 0.5f, 0.52f, 0.73f, 0.36f, 0.73f, 0.54f, 0.5f), Color(0xFFE5A00D))
        }
    }
}

/** The profile's picture from plex.tv, or its first letter on a color picked from its name. */
@Composable
private fun Avatar(p: Profile, modifier: Modifier) {
    val ctx = LocalContext.current
    if (p.id == ADD) {
        Box(modifier.clip(CircleShape).background(Pal.SurfaceHi), contentAlignment = Alignment.Center) {
            Text("+", style = Type.H1.copy(fontSize = 72.sp, color = Pal.Text))
        }
        return
    }
    Box(modifier.clip(CircleShape).background(avatarColor(p.name)), contentAlignment = Alignment.Center) {
        Text(p.name.take(1).uppercase(), style = Type.H1.copy(fontSize = 64.sp, color = Color.White))
        if (p.thumb != null) AsyncImage(
            // 300px = 150dp at 2x
            model = ImageRequest.Builder(ctx).data(p.thumb).size(Size(300, 300)).build(),
            contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

private val AvatarColors = listOf(0xFF3B82F6, 0xFFE5484D, 0xFF22A06B, 0xFF8B5CF6, 0xFFF28C28, 0xFF0EA5A4, 0xFFDB2777)
private fun avatarColor(name: String) = Color(AvatarColors[Math.floorMod(name.hashCode(), AvatarColors.size)])

/** PIN for [p]: its avatar, four dots, and a 3×4 pad for the remote (number keys work too). */
@Composable
private fun PinPad(p: Profile, pin: String, busy: Boolean, problem: Int?,
                   onDigit: (Char) -> Unit, onDelete: () -> Unit, onCancel: () -> Unit) {
    val first = remember { FocusRequester() }
    Column(horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val c = e.utf16CodePoint.toChar()
            when {
                c in '0'..'9' -> { onDigit(c); true }
                e.key == Key.Backspace || e.key == Key.Delete -> { onDelete(); true }
                else -> false
            }
        }) {
        Avatar(p, Modifier.size(72.dp))
        Spacer(Modifier.height(14.dp))
        Text(stringResource(R.string.profile_pin, p.name), style = Type.H2)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            repeat(4) { i ->
                Box(Modifier.size(20.dp).clip(CircleShape)
                    .background(if (i < pin.length) Pal.Accent else Pal.SurfaceHi))
            }
        }
        Spacer(Modifier.height(14.dp))
        Box(Modifier.height(22.dp)) {
            when {
                busy -> Text(stringResource(R.string.profile_switching), style = Type.Meta)
                problem != null -> Text(stringResource(problem), style = Type.Meta.copy(color = Pal.Danger))
            }
        }
        Spacer(Modifier.height(14.dp))
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "✕", "0", "⌫")
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            keys.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { k ->
                        Surface(
                            onClick = { when (k) { "✕" -> onCancel(); "⌫" -> onDelete(); else -> onDigit(k[0]) } },
                            modifier = Modifier.size(58.dp).then(if (k == "1") Modifier.focusRequester(first) else Modifier),
                            shape = ClickableSurfaceDefaults.shape(CircleShape),
                            colors = ClickableSurfaceDefaults.colors(containerColor = Pal.Surface, focusedContainerColor = Pal.Accent,
                                contentColor = Pal.Text, focusedContentColor = Pal.OnAccent),
                            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(k, style = Type.H2.copy(color = Color.Unspecified))
                            }
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(p) { delay(80); runCatching { first.requestFocus() } }
}
