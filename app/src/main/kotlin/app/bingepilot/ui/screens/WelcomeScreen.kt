package app.bingepilot.ui.screens

import android.app.Activity
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.*
import app.bingepilot.R
import app.bingepilot.app
import app.bingepilot.data.Languages
import app.bingepilot.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Once per process: a language change recreates the Activity and lands here again, without the intro. */
private var introPlayed = false

/**
 * The way in, with no server on this device yet ([firstRun]) or from "Add a server" on the profiles screen.
 * Neutral: the app's own mark, then the server types side by side as round tiles, like the profiles.
 * First run plays a short intro (the mark springs in with two rings, the name follows, then both rise
 * to make room for the choice) and offers the UI language, since the app starts in English.
 */
@Composable
fun WelcomeScreen(firstRun: Boolean) {
    val ctx = LocalContext.current
    val app = ctx.app
    val nav = LocalNav.current
    val play = remember { firstRun && !introPlayed }
    val mark = remember { Animatable(if (play) 0f else 1f) }
    val name = remember { Animatable(if (play) 0f else 1f) }
    val rise = remember { Animatable(if (play) 0f else 1f) }
    val choice = remember { Animatable(if (play) 0f else 1f) }
    val rings = remember { Animatable(0f) }
    val first = remember { FocusRequester() }
    var choiceHeight by remember { mutableIntStateOf(0) }
    var languages by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (play) {
            introPlayed = true
            delay(300)
            launch { rings.animateTo(1f, tween(1700, easing = LinearOutSlowInEasing)) }
            mark.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 180f))
            name.animateTo(1f, tween(450, easing = FastOutSlowInEasing))
            delay(700)
            launch { rise.animateTo(1f, tween(800, easing = FastOutSlowInEasing)) }
            delay(350)
            choice.animateTo(1f, tween(600, easing = FastOutSlowInEasing))
        }
        // Only once the tiles show, so an early OK during the intro picks nothing
        delay(60)
        runCatching { first.requestFocus() }
    }

    Box(Modifier.fillMaxSize().background(Pal.Bg)) {
        AmbientLight(Modifier.matchParentSize())
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            // The mark: alone in the middle during the intro, then up and a little smaller
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.graphicsLayer {
                translationY = (1 - rise.value) * (choiceHeight / 2f + GAP.toPx() / 2)
                // Big while alone, its laid-out size once settled
                val s = 1.7f - 0.7f * rise.value
                scaleX = s; scaleY = s
            }) {
                Box(Modifier.size(MARK), contentAlignment = Alignment.Center) {
                    if (play && rings.value < 1f) Canvas(Modifier.requiredSize(MARK + 150.dp)) {
                        // Two rings out of the mark, the second a beat later
                        for (k in 0..1) {
                            val t = ((rings.value - k * 0.18f) / 0.82f).coerceIn(0f, 1f)
                            if (t <= 0f) continue
                            drawCircle(Pal.Accent.copy(alpha = 0.45f * (1 - t)), radius = MARK.toPx() / 2 + t * 70.dp.toPx(),
                                style = Stroke(width = (2 - 1.2f * t).dp.toPx()))
                        }
                    }
                    Image(painterResource(R.drawable.ic_launcher_fg), null,
                        Modifier.size(MARK)
                            .graphicsLayer {
                                val m = mark.value
                                scaleX = 0.4f + 0.6f * m; scaleY = scaleX
                                alpha = m.coerceIn(0f, 1f)
                                rotationZ = (1 - m) * -14f
                            }
                            .clip(RoundedCornerShape(16.dp))
                            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp)))
                }
                Spacer(Modifier.height(10.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.graphicsLayer {
                    alpha = name.value
                    translationY = (1 - name.value) * 14.dp.toPx()
                }) {
                    Text(stringResource(R.string.app_name), style = Type.H1.copy(fontSize = 30.sp))
                    Spacer(Modifier.height(2.dp))
                    Text(stringResource(R.string.welcome_tagline), style = Type.Meta)
                }
            }
            Spacer(Modifier.height(GAP))
            // The choice, rising in after the mark
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier
                .onSizeChanged { choiceHeight = it.height }
                .graphicsLayer { alpha = choice.value; translationY = (1 - choice.value) * 36.dp.toPx() }) {
                Text(stringResource(R.string.welcome_pick), style = Type.H2.copy(fontSize = 24.sp))
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.welcome_pick_note), style = Type.Meta)
                Spacer(Modifier.height(26.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(64.dp)) {
                    KindTile("plex", "Plex", stringResource(R.string.welcome_plex), { nav.push(Screen.Login) },
                        Modifier.focusRequester(first), appear = choice.value, order = 0)
                    KindTile("jellyfin", "Jellyfin", stringResource(R.string.welcome_jellyfin), { nav.push(Screen.Jellyfin) },
                        appear = choice.value, order = 1)
                }
                if (firstRun) {
                    Spacer(Modifier.height(22.dp))
                    DropPill("${stringResource(R.string.settings_language)}: ${Languages.byCode(app.prefs.language).nativeName}",
                        { languages = true })
                }
            }
        }
    }
    if (languages) ChoiceDialog(stringResource(R.string.settings_language), Languages.all.map { it.code to it.nativeName },
        app.prefs.language, { code ->
            if (app.prefs.language != code) { app.prefs.language = code; (ctx as? Activity)?.recreate() }
        }, { languages = false })
}

private val TILE = 132.dp
private val MARK = 68.dp
/** Between the mark and the choice. */
private val GAP = 30.dp

/** A server type: its mark on a round tile (grows and rings in the accent on focus), name and a line under it. */
@Composable
private fun KindTile(kind: String, title: String, line: String, onClick: () -> Unit, modifier: Modifier = Modifier,
                     appear: Float, order: Int) {
    var focused by remember { mutableStateOf(false) }
    val glow by animateFloatAsState(if (focused) 1f else 0f, tween(300), label = "glow")
    // Each tile a little after the one before it
    val t = ((appear - order * 0.25f) / 0.75f).coerceIn(0f, 1f)
    Column(Modifier.width(280.dp).graphicsLayer { alpha = t; translationY = (1 - t) * 24.dp.toPx() },
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(TILE), contentAlignment = Alignment.Center) {
            // Soft light behind the focused tile
            Canvas(Modifier.requiredSize(TILE * 1.9f)) {
                if (glow > 0f) drawCircle(Brush.radialGradient(listOf(Pal.Accent.copy(alpha = 0.32f * glow), Color.Transparent)))
            }
            Surface(
                onClick = onClick,
                modifier = modifier.size(TILE).onFocusChanged { focused = it.isFocused },
                shape = ClickableSurfaceDefaults.shape(CircleShape),
                colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.Transparent),
                border = ClickableSurfaceDefaults.border(
                    border = Border(BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)), inset = 0.dp, shape = CircleShape),
                    focusedBorder = Border(BorderStroke(4.dp, Pal.Accent), inset = 0.dp, shape = CircleShape)),
                scale = ClickableSurfaceDefaults.scale(focusedScale = 1.12f),
            ) { Canvas(Modifier.fillMaxSize()) { drawServerMark(kind) } }
        }
        Spacer(Modifier.height(16.dp))
        Text(title, style = Type.H2.copy(fontSize = 22.sp, color = if (focused) Pal.Text else Pal.TextDim,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold))
        Spacer(Modifier.height(2.dp))
        Text(line, style = Type.Meta.copy(textAlign = TextAlign.Center))
    }
}
