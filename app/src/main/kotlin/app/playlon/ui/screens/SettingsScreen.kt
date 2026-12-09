package app.playlon.ui.screens

import app.playlon.data.Languages
import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.tv.material3.Text
import app.playlon.BuildConfig
import app.playlon.LocalContextApp
import app.playlon.R
import app.playlon.data.SubLangs
import app.playlon.diag.Caps
import app.playlon.diag.Mem
import app.playlon.ui.*
import app.playlon.ui.setUiSounds
import kotlinx.coroutines.delay

/** Settings groups, shown as a list on the side; the focused one fills the pane next to it. */
private enum class Cat(val title: Int) {
    General(R.string.settings_general), Playback(R.string.settings_player), Skip(R.string.settings_skip),
    Subtitles(R.string.subtitles), Audio(R.string.settings_audio), Server(R.string.settings_server),
    Diagnostics(R.string.diagnostics),
}

@Composable
fun SettingsScreen() {
    val app = LocalContextApp()
    val ctx = LocalContext.current
    val nav = LocalNav.current
    var audioMode by remember { mutableStateOf(app.prefs.audioMode) }
    var speakers by remember { mutableIntStateOf(app.prefs.speakers) }
    var mem by remember { mutableStateOf(Mem.report(ctx)) }
    var cat by remember { mutableStateOf(Cat.General) }
    val firstCat = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstCat.requestFocus() } }
    LaunchedEffect(cat) { while (cat == Cat.Diagnostics) { delay(2000); mem = Mem.report(ctx) } }

    Row(Modifier.fillMaxSize().padding(start = 48.dp, end = 48.dp, top = 40.dp), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
        Column(Modifier.width(230.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.settings), style = Type.H1, modifier = Modifier.padding(bottom = 18.dp))
            Cat.entries.forEachIndexed { i, c ->
                CatRow(stringResource(c.title), c == cat, if (i == 0) Modifier.focusRequester(firstCat) else Modifier) { cat = c }
            }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = 64.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item(key = cat) { Section(stringResource(cat.title)) }
            when (cat) {
                Cat.General -> {
                    item { Text(stringResource(R.string.settings_language), style = Type.Body) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Languages.all.map { it.code to it.nativeName }.forEach { (code, label) ->
                        PillButton((if (app.prefs.language == code) "✓ " else "") + label, {
                            if (app.prefs.language != code) {
                                app.prefs.language = code
                                (ctx as? Activity)?.recreate()
                            }
                        })
                    }
                }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.uiSounds) }
                OnOffRow(stringResource(R.string.ui_sounds), v) {
                    v = it; app.prefs.uiSounds = it
                    (ctx as? Activity)?.setUiSounds(it)
                }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.themeMusic) }
                OnOffRow(stringResource(R.string.theme_music), v) { v = it; app.prefs.themeMusic = it; if (!it) app.theme.stop() }
            }

            item {
                var v by remember { mutableStateOf(app.prefs.themeVolume) }
                ChoiceRow(stringResource(R.string.theme_volume), listOf(0.03f to stringResource(R.string.vol_low),
                    0.07f to stringResource(R.string.vol_medium), 0.15f to stringResource(R.string.vol_high)), v) {
                    v = it; app.prefs.themeVolume = it
                }
            }
                }
                Cat.Playback -> {
            item {
                var v by remember { mutableStateOf(app.prefs.engine) }
                ChoiceRow(stringResource(R.string.player_engine), listOf("vlc" to "VLC", "media3" to "Media3"), v) {
                    v = it; app.prefs.engine = it
                }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.seekPreviews) }
                ChoiceRow(stringResource(R.string.seek_previews), listOf("all" to stringResource(R.string.previews_all),
                    "server" to stringResource(R.string.previews_server), "off" to stringResource(R.string.off)), v) {
                    v = it; app.prefs.seekPreviews = it
                }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.autoNext) }
                OnOffRow(stringResource(R.string.auto_next), v) { v = it; app.prefs.autoNext = it }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.av1Convert) }
                OnOffRow(stringResource(R.string.av1_convert), v) { v = it; app.prefs.av1Convert = it }
            }
                }
                Cat.Skip -> {
            item {
                var v by remember { mutableStateOf(app.prefs.skipIntro) }
                ChoiceRow(stringResource(R.string.skip_intro_setting), SkipModes.map { it.first to stringResource(it.second) }, v) {
                    v = it; app.prefs.skipIntro = it
                }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.skipCredits) }
                ChoiceRow(stringResource(R.string.skip_credits_setting), SkipModes.map { it.first to stringResource(it.second) }, v) {
                    v = it; app.prefs.skipCredits = it
                }
            }
            item {
                var v by remember { mutableIntStateOf(app.prefs.skipCountdown) }
                ChoiceRow(stringResource(R.string.skip_countdown), listOf(5 to stringResource(R.string.seconds_n, 5),
                    10 to stringResource(R.string.seconds_n, 10)), v) { v = it; app.prefs.skipCountdown = it }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.skipEarly) }
                OnOffRow(stringResource(R.string.skip_early), v) { v = it; app.prefs.skipEarly = it }
            }
                }
                Cat.Subtitles -> {
            item {
                var v by remember { mutableIntStateOf(app.prefs.subScale) }
                ChoiceRow(stringResource(R.string.sub_size), listOf(60 to stringResource(R.string.size_small),
                    80 to stringResource(R.string.size_medium), 100 to stringResource(R.string.size_large)), v) {
                    v = it; app.prefs.subScale = it
                }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.subFont) }
                ChoiceRow(stringResource(R.string.sub_font), listOf("Sans" to stringResource(R.string.font_sans),
                    "Condensed" to stringResource(R.string.font_condensed), "Serif" to stringResource(R.string.font_serif)), v) {
                    v = it; app.prefs.subFont = it
                }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.subColor) }
                ChoiceRow(stringResource(R.string.sub_color), listOf("White" to stringResource(R.string.color_white),
                    "Yellow" to stringResource(R.string.color_yellow)), v) {
                    v = it; app.prefs.subColor = it
                }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.subEdge) }
                ChoiceRow(stringResource(R.string.sub_edge), listOf("Outline" to stringResource(R.string.edge_outline),
                    "Shadow" to stringResource(R.string.edge_shadow), "Box" to stringResource(R.string.edge_box)), v) {
                    v = it; app.prefs.subEdge = it
                }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.subLang) }
                ChoiceRow(stringResource(R.string.sub_search_lang), SubLangs.codes.map { it to SubLangs.name(it) }, v) {
                    v = it; app.prefs.subLang = it
                }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.autoDownloadSub) }
                OnOffRow(stringResource(R.string.auto_download_sub), v) { v = it; app.prefs.autoDownloadSub = it }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.syncAfterDownload) }
                OnOffRow(stringResource(R.string.sync_after_download), v) { v = it; app.prefs.syncAfterDownload = it }
            }
                    item { Text(stringResource(R.string.sub_delay_note), style = Type.Meta) }
                }
                Cat.Audio -> {
            item {
                ChoiceRow(stringResource(R.string.speakers), listOf(2 to stringResource(R.string.speakers_stereo),
                    6 to stringResource(R.string.speakers_surround)), speakers) { speakers = it; app.prefs.speakers = it }
            }
            if (speakers > 2) item {
                var v by remember { mutableStateOf(app.prefs.surroundVia) }
                ChoiceRow(stringResource(R.string.surround_via), listOf("server" to stringResource(R.string.surround_server),
                    "device" to stringResource(R.string.surround_device)), v) { v = it; app.prefs.surroundVia = it }
            }
            item { Text(stringResource(if (speakers > 2) R.string.speakers_note_surround else R.string.speakers_note_stereo), style = Type.Meta) }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("auto" to R.string.audio_auto, "dolby" to R.string.audio_dolby,
                        "dolby_dts" to R.string.audio_dolby_dts, "ac3" to R.string.audio_ac3, "pcm" to R.string.audio_pcm,
                    ).forEach { (mode, label) ->
                        PillButton((if (audioMode == mode) "✓ " else "") + stringResource(label), {
                            audioMode = mode; app.prefs.audioMode = mode
                        })
                    }
                }
            }
                }
                Cat.Server -> {
            item { Text("${app.prefs.serverName ?: "-"}  ·  ${app.prefs.serverUri ?: ""}", style = Type.Meta) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PillButton(stringResource(R.string.choose_libraries), { nav.push(Screen.Libraries(firstRun = false)) })
                    PillButton(stringResource(R.string.change_server), { app.prefs.clearServer(); nav.replaceAll(Screen.Servers) })
                    var ask by remember { mutableStateOf(false) }
                    PillButton(stringResource(R.string.sign_out), { ask = true }, danger = true)
                    if (ask) ServerDialog { ask = false }
                }
            }
                }
                Cat.Diagnostics -> {
            item {
                Column {
                    (mem + Caps.audioReport(ctx) + Caps.hdrReport(ctx) + Caps.videoReport()).forEach { Text(it, style = Type.Small) }
                    Text(stringResource(R.string.version, "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"), style = Type.Small)
                }
            }
                }
            }
        }
    }
}

/** Side-list entry: focus selects it (like TV system settings); the chosen one stays marked. */
@Composable
private fun CatRow(text: String, selected: Boolean, modifier: Modifier, onSelect: () -> Unit) {
    androidx.tv.material3.Surface(
        onClick = onSelect,
        modifier = modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) onSelect() },
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(androidx.compose.foundation.shape.RoundedCornerShape(6.dp)),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = androidx.compose.ui.graphics.Color.Transparent, focusedContainerColor = Pal.Accent,
            contentColor = if (selected) Pal.Accent else Pal.Text, focusedContentColor = Pal.OnAccent,
        ),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Text(text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = Type.Body.copy(color = androidx.compose.ui.graphics.Color.Unspecified))
    }
}

private val SkipModes = listOf("button" to R.string.mode_button, "auto" to R.string.mode_auto, "off" to R.string.mode_off)

@Composable
private fun <T> ChoiceRow(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, style = Type.Body, modifier = Modifier.width(240.dp))
        // Options wrap instead of running off the pane
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (value, text) -> PillButton((if (value == selected) "✓ " else "") + text, { onSelect(value) }) }
        }
    }
}

@Composable
private fun OnOffRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) =
    ChoiceRow(label, listOf(true to stringResource(R.string.on), false to stringResource(R.string.off)), on, onChange)

@Composable
private fun Section(title: String) = Text(title, style = Type.H2, modifier = Modifier.padding(top = 18.dp))
