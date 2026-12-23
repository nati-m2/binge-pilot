package app.bingepilot.mobile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bingepilot.AppContainer
import app.bingepilot.LocalContextApp
import app.bingepilot.Profile
import app.bingepilot.R
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.ProfileAvatar
import app.bingepilot.ui.Screen
import app.bingepilot.ui.Spinner
import app.bingepilot.ui.screens.homeOrWizard
import coil3.SingletonImageLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Who is watching: everyone from every server, two in a row. [fromMenu]: Back returns. */
@Composable
fun ProfilesPage(fromMenu: Boolean) {
    val app = LocalContextApp()
    val ctx = LocalContext.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<Profile>?>(null) }
    var pinFor by remember { mutableStateOf<Profile?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) {
        val all = runCatching { app.profiles() }.getOrDefault(emptyList())
        // Nothing to choose at start-up
        if (!fromMenu && all.size < 2 && app.server != null) nav.replaceAll(homeOrWizard(app)) else list = all
    }
    fun leave() { if (fromMenu) nav.pop() else nav.replaceAll(homeOrWizard(app)) }
    /** True, false, or null for a wrong PIN. */
    suspend fun change(p: Profile, pin: String?): Boolean? {
        problem = null
        val ok = try { app.switchTo(p, pin) } catch (e: AppContainer.WrongPin) { return null }
            catch (e: CancellationException) { throw e } catch (e: Exception) { false }
        if (ok) {
            app.theme.stop()
            SingletonImageLoader.get(ctx).memoryCache?.clear() // watched marks differ per profile
            nav.replaceAll(homeOrWizard(app))
        } else problem = if (p.connection?.key != app.activeConnection()?.key) R.string.profile_unreachable else R.string.profile_failed
        return ok
    }
    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0xFF1A1F29), 0.6f to P.Bg)).padding(top = topBar(), bottom = bottomBar() + 28.dp)) {
        Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
            if (fromMenu) IconBtn(Lu.Back, stringResource(R.string.back), { nav.pop() })
        }
        Txt(stringResource(R.string.profile_who), 32f, 800, line = 1.2f, align = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        val all = list
        if (all == null) Waiting(Modifier.weight(1f).fillMaxWidth())
        else {
            LazyVerticalGrid(GridCells.Fixed(maxOf(2, (screenWidth() / 200.dp).toInt())), Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 28.dp, end = 28.dp, top = 48.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(38.dp)) {
                items(all.size) { i -> val p = all[i]
                    Person(p, busy == p.id) {
                        when {
                            busy != null -> {}
                            p.current -> leave()
                            p.hasPin -> { problem = null; pinFor = p }
                            else -> scope.launch { busy = p.id; change(p, null); busy = null }
                        }
                    }
                }
                item { Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(132.dp).drawBehind {
                        drawCircle(P.Faint, size.minDimension / 2 - 1.dp.toPx(), style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))))
                    }.tap(CircleShape) { nav.push(Screen.Welcome(firstRun = false)) }, contentAlignment = Alignment.Center) { Ico(Lu.Plus, 34.dp, P.Dim) }
                    Spacer(Modifier.height(12.dp))
                    Txt(stringResource(R.string.profile_add), 18f, 500, align = TextAlign.Center)
                } }
            }
        }
        problem?.let { Txt(stringResource(it), 14f, color = P.Bad, align = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp).fillMaxWidth()) }
        var auto by remember { mutableStateOf(app.prefs.autoProfile) }
        Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().heightIn(min = 64.dp).background(P.Surface, RoundedCornerShape(16.dp))
            .tap(RoundedCornerShape(16.dp)) { auto = !auto; app.prefs.autoProfile = auto }.padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(stringResource(R.string.auto_profile), 15.5f, modifier = Modifier.weight(1f))
            Toggle(auto)
        }
    }
    pinFor?.let { p -> PinPad(p, { pinFor = null }) { pin -> change(p, pin).let { if (it == false) pinFor = null; it == null } } }
}

@Composable
private fun Person(p: Profile, busy: Boolean, onClick: () -> Unit) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Box(Modifier.size(146.dp), contentAlignment = Alignment.Center) {
        if (p.current) Box(Modifier.size(146.dp).border(3.dp, P.Accent, CircleShape))
        Box(Modifier.size(132.dp).tap(CircleShape, onClick = onClick)) {
            ProfileAvatar(p.name, p.thumb, Modifier.fillMaxSize(), 52.sp, px = 400)
            if (busy) Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) { Spinner() }
        }
    }
    Spacer(Modifier.height(5.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (p.hasPin) Ico(Lu.Lock, 15.dp, P.Dim)
        Txt(p.name, 18f, if (p.current) 700 else 500, lines = 1, content = true, align = TextAlign.Center)
    }
    Txt(if (p.connection?.kind == "jellyfin") "Jellyfin" else "Plex", 13f, color = P.Dim, align = TextAlign.Center)
}

/** A Plex Home member's PIN. [onPin]: true when it was wrong. */
@Composable
private fun PinPad(p: Profile, onDismiss: () -> Unit, onPin: suspend (String) -> Boolean) {
    var pin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val buzz = LocalHapticFeedback.current
    BackHandler(onBack = onDismiss)
    fun digit(c: Char) {
        if (busy || pin.length >= 4) return
        wrong = false; pin += c
        buzz.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (pin.length == 4) scope.launch { busy = true; if (onPin(pin)) { wrong = true; pin = "" }; busy = false }
    }
    Column(Modifier.fillMaxSize().background(P.Bg).tap(enabled = false) {}.padding(top = topBar(), bottom = bottomBar() + 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) { IconBtn(Lu.X, stringResource(R.string.cancel), onDismiss) }
        Spacer(Modifier.weight(1f))
        ProfileAvatar(p.name, p.thumb, Modifier.size(88.dp), 34.sp)
        Txt(stringResource(R.string.profile_pin, iso(p.name)), 20f, 700, align = TextAlign.Center, modifier = Modifier.padding(top = 16.dp, bottom = 22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) { repeat(4) { Box(Modifier.size(16.dp).clip(CircleShape).background(if (it < pin.length) P.Accent else P.Hi)) } }
        Box(Modifier.height(44.dp), contentAlignment = Alignment.Center) {
            if (busy) Txt(stringResource(R.string.profile_switching), 14f, color = P.Dim) else if (wrong) Txt(stringResource(R.string.profile_wrong_pin), 14f, color = P.Bad)
        }
        Spacer(Modifier.weight(1f))
        // A number pad reads left to right in every language
        CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                listOf("123", "456", "789", " 0<").forEach { row -> Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    row.forEach { k -> when (k) {
                        ' ' -> Spacer(Modifier.size(76.dp))
                        '<' -> IconBtn(Lu.Backspace, stringResource(R.string.m_delete_digit), { pin = pin.dropLast(1) }, size = 76.dp, iconSize = 26.dp)
                        else -> Box(Modifier.size(76.dp).background(P.Surface, CircleShape).tap(CircleShape) { digit(k) }, contentAlignment = Alignment.Center) { Txt("$k", 28f, 600) }
                    } }
                } }
            }
        }
        Spacer(Modifier.weight(0.6f))
    }
}
