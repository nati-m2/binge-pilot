package app.bingepilot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.tv.material3.Text
import app.bingepilot.BuildConfig
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.data.Updater
import kotlinx.coroutines.launch

/** The update on offer; the Settings button sets it too. */
object Updates {
    var offer by mutableStateOf<Updater.Release?>(null)
    var checked = false // once per process
}

/** Checks once on start (release builds) and shows [dialog] when there is an update. */
@Composable
fun UpdateHost(dialog: @Composable (Updater.Release, () -> Unit) -> Unit = { rel, dismiss -> UpdateDialog(rel, dismiss) }) {
    val app = LocalContextApp()
    // The translation models on offer: once a day
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(15_000)
        while (true) { app.translator.refreshLater(24 * 3_600_000L); kotlinx.coroutines.delay(3_600_000) }
    }
    // On a tester's device, whether it still is one: each time the app comes to the front
    var opened by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { opened++ }
    LaunchedEffect(opened) { if (opened > 0) app.devTools.recheck() }
    LaunchedEffect(Unit) {
        if (Updates.checked || BuildConfig.DEBUG) return@LaunchedEffect
        Updates.checked = true
        Updater.check(app.http, app.prefs.betaUpdates).getOrNull()?.takeIf { it.code > app.prefs.updateSkipped }?.let { Updates.offer = it }
    }
    Updates.offer?.let { dialog(it) { Updates.offer = null } }
}

@Composable
private fun UpdateDialog(rel: Updater.Release, onDismiss: () -> Unit) {
    val app = LocalContextApp()
    val ctx = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<Float?>(null) }
    var failed by remember { mutableStateOf(false) }
    androidx.compose.ui.window.Dialog(onDismissRequest = { if (progress == null) onDismiss() }) {
        val first = remember { FocusRequester() }
        Column(Modifier.width(520.dp).background(Pal.Surface, RoundedCornerShape(10.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.update_title, "\u2068${rel.version}\u2069"), style = Type.H2)
            Text(stringResource(R.string.update_body, "\u2068${BuildConfig.VERSION_NAME}\u2069"), style = Type.Meta)
            val p = progress
            when {
                p != null && p >= 1f -> Text(stringResource(R.string.update_installing), style = Type.Body)
                p != null -> {
                    Text(stringResource(R.string.update_downloading, (p * 100).toInt()), style = Type.Body)
                    Box(Modifier.fillMaxWidth().height(4.dp).background(Pal.SurfaceHi)) {
                        Box(Modifier.fillMaxWidth(p).fillMaxHeight().background(Pal.Accent))
                    }
                }
                failed -> Text(stringResource(R.string.update_failed), style = Type.Body.copy(color = Pal.Accent))
            }
            if (p == null) Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(stringResource(R.string.update_now), {
                    failed = false; progress = 0f
                    scope.launch {
                        runCatching {
                            // Whole percents only: fewer recompositions while downloading
                            val apk = Updater.download(app.http, ctx, rel) { progress = (it * 100).toInt().coerceAtMost(99) / 100f }
                            progress = 1f
                            Updater.install(ctx, apk) // the system replaces the app from here
                        }.onFailure { failed = true; progress = null }
                    }
                }, Modifier.focusRequester(first))
                PillButton(stringResource(R.string.update_later), { app.prefs.updateSkipped = rel.code; onDismiss() })
            }
        }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    }
}
