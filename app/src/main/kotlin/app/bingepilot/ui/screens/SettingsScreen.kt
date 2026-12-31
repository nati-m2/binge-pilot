package app.bingepilot.ui.screens

import app.bingepilot.data.Reports
import app.bingepilot.ui.ReportDialog
import app.bingepilot.data.DevTools
import app.bingepilot.data.Languages
import app.bingepilot.data.MachineTranslator
import app.bingepilot.data.MachineTranslator.Change
import app.bingepilot.data.OpusMt
import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.tv.material3.Icon
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.tv.material3.Text
import app.bingepilot.BuildConfig
import app.bingepilot.LocalContextApp
import app.bingepilot.player.SubPilot
import app.bingepilot.R
import app.bingepilot.data.SubLangs
import app.bingepilot.core.Library
import app.bingepilot.core.LibraryType
import app.bingepilot.core.ModelCard
import app.bingepilot.diag.Caps
import app.bingepilot.diag.Mem
import app.bingepilot.ui.*
import app.bingepilot.ui.setUiSounds
import app.bingepilot.data.Updater
import app.bingepilot.data.WatchNext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings groups, shown as a list on the side; the focused one fills the pane next to it. */
private enum class Cat(val title: Int) {
    General(R.string.settings_general), Playback(R.string.settings_player),
    Subtitles(R.string.subtitles), Libraries(R.string.choose_libraries),
    Connections(R.string.settings_connections), Diagnostics(R.string.diagnostics),
    About(R.string.about),
    /** Testers' devices only ([DevTools]). */
    Developer(R.string.dev_tools),
}

/** What to tell the user of a translation model that did not come. */
fun modelError(e: Throwable): Int = if (e is OpusMt.NoSpace) R.string.mt_no_space else R.string.mt_failed

@Composable
fun SettingsScreen() {
    val app = LocalContextApp()
    val ctx = LocalContext.current
    val nav = LocalNav.current
    var audioMode by remember { mutableStateOf(app.prefs.audioMode) }
    var speakers by remember { mutableIntStateOf(app.prefs.speakers) }
    var subLangs by remember { mutableStateOf(app.prefs.subLangs) }
    var mem by remember { mutableStateOf(Mem.report(ctx)) }
    var cat by remember { mutableStateOf(Cat.General) }
    val dev by app.devTools.isOpen.collectAsState()
    LaunchedEffect(dev) { if (!dev && cat == Cat.Developer) cat = Cat.About }
    val firstCat = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstCat.requestFocus() } }
    LaunchedEffect(cat) { while (cat == Cat.Diagnostics) { delay(2000); mem = Mem.report(ctx) } }

    Row(Modifier.fillMaxSize().padding(start = 48.dp, end = 48.dp, top = 40.dp), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
        Column(Modifier.width(230.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.settings), style = Type.H1, modifier = Modifier.padding(bottom = 18.dp))
            Cat.entries.filter { it != Cat.Developer || dev }.forEachIndexed { i, c ->
                CatRow(stringResource(c.title), c == cat, if (i == 0) Modifier.focusRequester(firstCat) else Modifier) { cat = c }
            }
        }
        var libsReload by remember { mutableIntStateOf(0) }
        val libs = rememberLibraryEdit(libsReload, active = cat == Cat.Libraries) // loads on first visit
        // The TV's Play Next row filters by the shown libraries: refresh it once, on leaving, if they changed
        var libsChanged by remember { mutableStateOf(false) }
        DisposableEffect(Unit) { onDispose { if (libsChanged) WatchNext.refresh(app, ctx) } }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = 64.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item(key = cat) { Section(stringResource(cat.title)) }
            when (cat) {
                Cat.General -> {
            item {
                ChoiceRow(stringResource(R.string.settings_language), Languages.all.map { it.code to it.nativeName }, app.prefs.language) { code ->
                    if (app.prefs.language != code) { app.prefs.language = code; (ctx as? Activity)?.recreate() }
                }
            }
            item {
                // Read once per Activity, so a change recreates it, like language
                ChoiceRow(stringResource(R.string.settings_accent), Accents.all.map { it.id to stringResource(it.name) }, app.prefs.accent) { id ->
                    if (app.prefs.accent != id) {
                        app.prefs.accent = id; Accents.current = Accents.byId(id); (ctx as? Activity)?.recreate()
                    }
                }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.wrapRows) }
                OnOffRow(stringResource(R.string.wrap_rows), v) { v = it; app.prefs.wrapRows = it }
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
            item {
                // Device data (sync choices, subtitle tuning): one cap in MB, least used goes first
                var v by remember { mutableIntStateOf(app.prefs.storeLimitMb) }
                var used by remember { mutableStateOf(-1L) }
                LaunchedEffect(v) { used = withContext(kotlinx.coroutines.Dispatchers.IO) { app.store.trim(); app.store.sizeBytes() } }
                val usedText = if (used < 0) "" else stringResource(R.string.store_used, "%.1f".format(used / 1048576f))
                ChoiceRow(stringResource(R.string.store_limit) + usedText,
                    listOf(5, 10, 20, 50, 100, 200).map { it to stringResource(R.string.mb_n, it) }, v) {
                    v = it; app.prefs.storeLimitMb = it
                }
            }
                }
                Cat.Playback -> {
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
                var v by remember { mutableStateOf(app.prefs.sleepTimerOption) }
                OnOffRow(stringResource(R.string.sleep_timer_option), v) { v = it; app.prefs.sleepTimerOption = it }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.nightOption) }
                OnOffRow(stringResource(R.string.night_option), v) { v = it; app.prefs.nightOption = it }
            }
            item { Text(stringResource(R.string.player_options_note), style = Type.Meta) }
            item {
                var v by remember { mutableStateOf(app.prefs.av1Convert) }
                OnOffRow(stringResource(R.string.av1_convert), v) { v = it; app.prefs.av1Convert = it }
            }
            item { SubSection(stringResource(R.string.settings_skip)) }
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
                ChoiceRow(stringResource(R.string.skip_countdown), listOf(0 to stringResource(R.string.skip_now)) +
                    listOf(5, 7, 10, 15).map { it to stringResource(R.string.seconds_n, it) }, v) { v = it; app.prefs.skipCountdown = it }
            }
            item {
                var v by remember { mutableIntStateOf(app.prefs.skipEarlySec) }
                ChoiceRow(stringResource(R.string.skip_early), listOf(0 to stringResource(R.string.off)) +
                    listOf(2, 5, 10).map { it to stringResource(R.string.seconds_n, it) }, v) { v = it; app.prefs.skipEarlySec = it }
            }
            item { SubSection(stringResource(R.string.settings_audio)) }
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
                ChoiceRow(stringResource(R.string.audio_passthrough), listOf("auto" to R.string.audio_auto, "dolby" to R.string.audio_dolby,
                    "dolby_dts" to R.string.audio_dolby_dts, "ac3" to R.string.audio_ac3, "pcm" to R.string.audio_pcm,
                ).map { it.first to stringResource(it.second) }, audioMode) { audioMode = it; app.prefs.audioMode = it }
            }
                }
                Cat.Subtitles -> {
            item { SubSection(stringResource(R.string.sub_group_look)) }
            item {
                var v by remember { mutableIntStateOf(app.prefs.subScale) }
                ChoiceRow(stringResource(R.string.sub_size), listOf(60 to stringResource(R.string.size_small),
                    80 to stringResource(R.string.size_medium), 100 to stringResource(R.string.size_large), 130 to stringResource(R.string.size_xlarge)), v) {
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
            item { SubSection(stringResource(R.string.sub_group_langs)) }
            item {
                val v = subLangs
                Column {
                ChoiceRow(stringResource(R.string.sub_search_lang), SubLangs.codes.map { it to SubLangs.name(it) }, v.first()) {
                    app.prefs.subLang = it; subLangs = app.prefs.subLangs
                }
                Spacer(Modifier.height(6.dp))
                // More languages for the download list (‹ ›), after the default, in this order
                val extra = v.drop(1)
                MultiRow(stringResource(R.string.sub_more_langs), SubLangs.codes.filter { it != v.first() }.map { it to SubLangs.name(it) },
                    extra.toSet(), extra.joinToString(", ") { SubLangs.name(it) }.ifEmpty { stringResource(R.string.sub_langs_none) }) { code ->
                    val now = if (code in extra) extra - code else (extra + code).sortedBy { SubLangs.codes.indexOf(it) }
                    app.prefs.subLangs = listOf(v.first()) + now; subLangs = app.prefs.subLangs
                }
                }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.otherSubs) }
                ChoiceRow(stringResource(R.string.other_subs), listOf("dim" to stringResource(R.string.other_subs_dim),
                    "hide" to stringResource(R.string.other_subs_hide)), v) { v = it; app.prefs.otherSubs = it }
            }
            item { SubSection(stringResource(R.string.sub_group_downloads)) }
            item { SubtitleAccountRow() }
            item { SubSection(stringResource(R.string.sub_group_auto)) }
            item {
                var v by remember { mutableStateOf(app.prefs.autoDownloadSub) }
                OnOffRow(stringResource(R.string.auto_download_sub), v) { v = it; app.prefs.autoDownloadSub = it }
            }
            // Libraries where SubPilot never translates by itself (a show's or season's is in its menu)
            item {
                var libs by remember { mutableStateOf<List<Library>>(emptyList()) }
                LaunchedEffect(Unit) {
                    libs = runCatching { app.server?.libraries().orEmpty() }.getOrDefault(emptyList())
                        .filter { it.type != LibraryType.PersonalList }
                }
                var off by remember { mutableStateOf(emptySet<String>()) }
                LaunchedEffect(libs) { off = libs.filter { app.prefs.mtOff(it.id) }.map { it.id }.toSet() }
                // Two libraries may share a name: the second gets (2)
                val names = libs.mapIndexed { i, l -> l.id to (l.title + libs.take(i).count { it.title == l.title }.let { n -> if (n > 0) " (${n + 1})" else "" }) }
                if (libs.isNotEmpty()) MultiRow(stringResource(R.string.mt_off_libs), names, off,
                    names.filter { it.first in off }.joinToString(", ") { it.second }.ifEmpty { stringResource(R.string.mt_off_libs_none) }) { id ->
                    val now = id !in off
                    app.prefs.setMtOff(id, now); off = if (now) off + id else off - id
                }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.mtShowEnglish) }
                OnOffRow(stringResource(R.string.mt_show_english), v) { v = it; app.prefs.mtShowEnglish = it }
            }
            if (app.server?.features?.subtitleUpload == true) item {
                var v by remember { mutableStateOf(app.prefs.subUpload) }
                OnOffRow(stringResource(R.string.sub_upload), v) { v = it; app.prefs.subUpload = it }
            }
            item {
                var v by remember { mutableStateOf(app.prefs.smartSync) }
                OnOffRow(stringResource(R.string.smart_sync), v) { v = it; app.prefs.smartSync = it }
            }
            // Translation models (they cannot ship in the app): one row, a panel to get or delete each
            item {
                val tr = app.translator
                val scope = rememberCoroutineScope()
                var ready by remember { mutableStateOf(emptySet<String>()) }
                // Downloads outlive this screen: their progress comes from OpusMt (lang -> percent)
                val busy by tr.opus.downloading.collectAsState()
                var failed by remember { mutableStateOf(emptyMap<String, Int>()) } // what to say of each
                val cards by tr.opus.cards.collectAsState()
                val changes by tr.opus.changes.collectAsState()
                val listing by tr.opus.listing.collectAsState()
                LaunchedEffect(Unit) { tr.refreshLater(10 * 60_000L) }
                // Again when a model came or left, also from outside this screen
                LaunchedEffect(changes) { ready = tr.opus.installed().toSet() }
                val downloading = stringResource(R.string.mt_downloading)
                val fails = listOf(R.string.mt_failed, R.string.mt_no_space).associateWith { stringResource(it) }
                val size = stringResource(R.string.mt_size)
                val withdrawn = stringResource(R.string.mt_model_old)
                val experimental = stringResource(R.string.mt_model_experimental)
                val recommended = stringResource(R.string.mt_model_recommended)
                val v2 = stringResource(R.string.mt_model_version)
                val uiLang = Languages.byCode(app.prefs.language).tag
                val models = remember(cards, ready, subLangs) { tr.models(subLangs) }
                fun family(m: String) = tr.opus.family(m)
                fun name(m: String) = SubLangs.name(family(m)).let { n ->
                    val own = tr.opus.name(m)
                    if (own != null) "$n · $own" else if (tr.opus.version(m) > 1 || models.count { family(it) == family(m) } > 1) v2.format(n, "${tr.opus.version(m)}") else n }
                fun mark(c: ModelCard) = if (c.experimental) experimental
                    // Only where there is something to choose from
                    else if (c.recommended && models.count { family(it) == c.lang } > 1) recommended else null
                fun size(m: String) = tr.opus.size(m).takeIf { it > 0 }?.let { "\u2068" + size.format("${it / 1_000_000}") + "\u2069" }
                // The row runs as the screen does, not as its first word, a language's own name
                val way = if (LocalLayoutDirection.current == LayoutDirection.Rtl) "\u200F" else "\u200E"
                val options = models.map { m ->
                    val c = cards.firstOrNull { it.id == m }
                    m to listOfNotNull(name(m), when {
                        m in busy -> downloading + (busy[m]?.takeIf { it > 0 }?.let { " $it%" } ?: "")
                        m in failed -> fails[failed[m]]
                        c == null -> withdrawn.takeIf { listing == OpusMt.Listing.Ready } // with no list: not known to be withdrawn
                        else -> mark(c)
                    }, if (m in busy) null else size(m)).joinToString(" · ", way)
                }
                fun turn(m: String, want: Boolean) {
                    failed = failed - m
                    scope.launch {
                        // One version of a language at a time: the one ticked replaces the others once it is there
                        runCatching { if (want) tr.opus.install(m) else tr.delete(m) }.exceptionOrNull()?.let { failed = failed + (m to modelError(it)) }
                        ready = tr.opus.installed().toSet()
                    }
                }
                var ask by remember { mutableStateOf<ModelCard?>(null) } // its window: what it is, and the download or the delete
                // No list yet (none ships inside the app): what stands in its place, where a language could be translated
                val waiting = when (listing) { OpusMt.Listing.Searching -> R.string.mt_models_searching; OpusMt.Listing.Failed -> R.string.mt_models_none; else -> null }
                if (models.isEmpty() && waiting != null && subLangs.any { it != "en" && it in SubLangs.codes })
                    stringResource(waiting).let { w -> MultiRow(stringResource(R.string.mt_models), listOf("" to w), emptySet(), w) { } } // the panel says it too
                // None: subtitles only in a language nothing is translated into
                else if (models.isNotEmpty()) MultiRow(stringResource(R.string.mt_models), options, ready,
                    models.filter { it in ready }.joinToString(", ") { name(it) }.ifEmpty { stringResource(R.string.sub_langs_none) }) { m ->
                    if (m in busy) return@MultiRow
                    // With no list, a model on the device still has its own card to tell of it
                    ask = cards.firstOrNull { it.id == m } ?: tr.opus.card(m).takeIf { listing != OpusMt.Listing.Ready }
                    if (ask == null && m in ready) turn(m, false) // withdrawn: nothing to tell of it
                }
                ask?.let { c -> ModelDialog(c, name(c.id), listOfNotNull(c.label(uiLang), mark(c), size(c.id)), uiLang, c.id in ready, { turn(c.id, it) }) { ask = null } }
            }
            item { Text(stringResource(R.string.mt_opus_note), style = Type.Meta) }
            item { ResetSubsRow() }
                    item { Text(stringResource(R.string.sub_delay_note), style = Type.Meta) }
                }
                Cat.Libraries -> {
            // The profile's own choices, saved as they change; Home reads them when it opens again
            val ed = libs
            val r = ed.result
            item { Text(stringResource(R.string.libraries_profile_note, app.prefs.profileName ?: app.prefs.serverName ?: ""), style = Type.Meta) }
            item { LibraryHint(ed) }
            when {
                r == null -> item { Text(stringResource(R.string.loading), style = Type.Meta) }
                r.isFailure -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(r.exceptionOrNull()?.message ?: stringResource(R.string.profile_unreachable), style = Type.Meta.copy(color = Pal.Danger))
                        PillButton(stringResource(R.string.retry), { libsReload++ })
                    }
                }
                else -> libraryItems(ed, null, fill = true) { app.save(ed); libsChanged = true }
            }
                }
                Cat.Connections -> {
            item { ServerManager() }
            item {
                var v by remember { mutableStateOf(app.prefs.autoProfile) }
                OnOffRow(stringResource(R.string.auto_profile), v) { v = it; app.prefs.autoProfile = it }
            }
            item { Text(stringResource(R.string.auto_profile_note), style = Type.Meta) }
                }
                Cat.Diagnostics -> {
            item {
                Column {
                    (mem + Caps.audioReport(ctx) + Caps.hdrReport(ctx) + Caps.videoReport()).forEach { Text(it, style = Type.Small) }
                }
            }
            item { Text(stringResource(R.string.version, "\u2068${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\u2069"), style = Type.Small) }
            item {
                var beta by remember { mutableStateOf(app.prefs.betaUpdates) }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    UpdateCheckRow(beta)
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        ChoicePill(stringResource(R.string.update_channel), listOf(false to stringResource(R.string.update_stable), true to stringResource(R.string.update_beta)), beta) {
                            beta = it; app.prefs.betaUpdates = it
                        }
                        Text(stringResource(R.string.update_beta_note), style = Type.Meta)
                    }
                }
            }
            // Reports (data/Reports): only by hand, and only in a build with the address they go to
            if (Reports.available) item {
                var open by remember { mutableStateOf(false) }
                PillButton(stringResource(R.string.report_button_send), { open = true })
                if (open) ReportDialog { open = false }
            }
                }
                Cat.About -> {
            item { Text(stringResource(R.string.app_name), style = Type.Body) }
            item { VersionRow() }
            item { SubSection(stringResource(R.string.about_source)) }
            item { Text(stringResource(R.string.about_license), style = Type.Meta) }
            item { Text(SOURCE_URL, style = Type.Meta) }
            item { SubSection(stringResource(R.string.mt_models)) }
            item { ownModelsCredit()?.let { Text(it, style = Type.Meta) } }
            item { Text(stringResource(R.string.about_opus), style = Type.Meta) }
            item { Text(stringResource(R.string.mt_licenses) + ": \u2068$LICENSES_URL\u2069", style = Type.Meta) }
                }
                Cat.Developer -> {
            item {
                var v by remember { mutableStateOf(app.devTools.paintTags) }
                OnOffRow(stringResource(R.string.dev_paint), v) { v = it; app.devTools.paintTags = it }
            }
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    paintLegend.forEach { (text, colour) -> Text("● " + stringResource(text), style = Type.Meta.copy(color = colour ?: Pal.Text)) }
                }
            }
            item { Text(stringResource(R.string.dev_paint_note), style = Type.Meta) }
            item { Text(stringResource(R.string.dev_code, "\u2068${app.devTools.code}\u2069"), style = Type.Meta, modifier = Modifier.padding(top = 14.dp)) }
                }
            }
        }
    }
}

/** What the colours of a translation mean ([MachineTranslator.paint]), the last with none. */
val paintLegend: List<Pair<Int, androidx.compose.ui.graphics.Color?>> = listOf(R.string.dev_paint_tag to Change.Tag, R.string.dev_paint_word to Change.Word, R.string.dev_paint_none to null)
    .map { (text, c) -> text to c?.let { androidx.compose.ui.graphics.Color(0xFF000000 or it.colour.drop(1).toLong(16)) } }

/** The answer about this device, in words ([DevTools.check]). */
fun testerAnswer(on: Boolean?): Int = when (on) { true -> R.string.dev_opened; false -> R.string.dev_not_listed; null -> R.string.dev_check_failed }

/** The version, as plain text; pressed [DevTools.PRESSES] times it asks about the developer tools. */
@Composable
private fun VersionRow() {
    var presses by remember { mutableIntStateOf(0) }
    androidx.tv.material3.Surface(
        onClick = { presses++ },
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(androidx.compose.foundation.shape.RoundedCornerShape(6.dp)),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = androidx.compose.ui.graphics.Color.Transparent, focusedContainerColor = androidx.compose.ui.graphics.Color(0x1FFFFFFF),
            contentColor = Pal.TextDim, focusedContentColor = Pal.Text,
        ),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Text(stringResource(R.string.version, "\u2068${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\u2069"),
            style = Type.Meta.copy(color = androidx.compose.ui.graphics.Color.Unspecified), modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp))
    }
    if (presses >= DevTools.PRESSES) DevToolsDialog { presses = 0 }
}

/** Turns the developer tools on, where the developer added this device. */
@Composable
private fun DevToolsDialog(onDismiss: () -> Unit) {
    val app = LocalContextApp()
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(if (app.devTools.isOpen.value) R.string.dev_opened else R.string.dev_note) }
    val answered = status == R.string.dev_opened || status == R.string.dev_not_listed
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        val first = remember { FocusRequester() }
        Column(Modifier.width(520.dp).background(Pal.Surface, androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(if (answered) R.string.dev_tools else R.string.dev_ask), style = Type.H2)
            Text(stringResource(status), style = Type.Body)
            if (status == R.string.dev_not_listed) Text(stringResource(R.string.dev_code, "\u2068${app.devTools.code}\u2069"), style = Type.Meta)
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // One button that changes: a button that is taken away takes the focus with it
                PillButton(stringResource(if (answered) R.string.close else R.string.dev_yes), {
                    if (answered) onDismiss()
                    else if (status != R.string.update_checking) { status = R.string.update_checking; scope.launch { status = testerAnswer(app.devTools.check()) } }
                }, Modifier.focusRequester(first))
                if (!answered) PillButton(stringResource(R.string.cancel), onDismiss)
            }
        }
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        LaunchedEffect(answered) { if (answered) focus.clearFocus(force = true); delay(50); runCatching { first.requestFocus() } }
    }
}

/** Everything SubPilot keeps, for every show and film; a second press within 5 s confirms. */
@Composable
private fun ResetSubsRow() {
    val app = LocalContextApp()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var armed by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(armed) { if (armed) { delay(5000); armed = false } }
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        PillButton(stringResource(R.string.sub_reset), {
            if (!armed) { armed = true; done = false }
            else {
                armed = false
                scope.launch {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { SubPilot.forgetAll(app.store, ctx.cacheDir) }
                    done = true
                }
            }
        })
        Text(stringResource(when { armed -> R.string.sub_reset_confirm; done -> R.string.sub_reset_done; else -> R.string.sub_reset_detail }), style = Type.Meta)
    }
}

/** Manual check, for [beta] versions too; an update opens the same dialog as on start. */
@Composable
private fun UpdateCheckRow(beta: Boolean) {
    val app = LocalContextApp()
    val scope = rememberCoroutineScope()
    var status by remember(beta) { mutableStateOf<Int?>(null) }
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        PillButton(stringResource(R.string.update_check), {
            status = R.string.update_checking
            scope.launch {
                Updater.check(app.http, beta).fold(
                    { rel -> status = if (rel == null) R.string.update_none else null; Updates.offer = rel },
                    { status = R.string.update_error })
            }
        })
        status?.let { Text(stringResource(it), style = Type.Meta) }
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

/** Where the app's source is, as shown in About. */
const val SOURCE_URL = "https://github.com/nati-m2/binge-pilot"
/**
 * The models that are ours, by the names in their cards: a new name needs no new app. They are made of parts under several
 * licenses: the files that list them, a model each, are at [LICENSES_URL].
 */
@Composable
fun ownModelsCredit(): String? {
    val opus = LocalContextApp().translator.opus
    val cards by opus.cards.collectAsState(); val changes by opus.changes.collectAsState()
    val names = remember(cards, changes) { opus.ours() }
    return names.takeIf { it.isNotEmpty() }?.let { "${it.joinToString()} © 2026 natilab, CC BY-NC 4.0 (opus-mt, UltraBERT, ModernBERT)" }
}
const val LICENSES_URL = "$SOURCE_URL/tree/master/models/licenses"

private val SkipModes = listOf("button" to R.string.mode_button, "auto" to R.string.mode_auto, "off" to R.string.mode_off)

/** One line: the setting and its value. OK opens its options in a panel at the side. */
@Composable
private fun <T> ChoiceRow(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val row = remember { FocusRequester() }
    androidx.tv.material3.Surface(
        onClick = { open = true },
        modifier = Modifier.fillMaxWidth().focusRequester(row),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(androidx.compose.foundation.shape.RoundedCornerShape(6.dp)),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = androidx.compose.ui.graphics.Color(0x0DFFFFFF), focusedContainerColor = Pal.Accent,
            contentColor = Pal.Text, focusedContentColor = Pal.OnAccent,
        ),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, style = Type.Body.copy(color = androidx.compose.ui.graphics.Color.Unspecified), modifier = Modifier.weight(1f))
            Text(options.firstOrNull { it.first == selected }?.second ?: "", style = Type.Meta.copy(color = androidx.compose.ui.graphics.Color.Unspecified),
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 360.dp))
            Text("›", style = Type.Body.copy(color = androidx.compose.ui.graphics.Color.Unspecified))
        }
    }
    if (open) OptionsPanel(label, options, selected, onPick = onSelect) {
        open = false
        row.requestFocusSoon()
    }
}

/** A [ChoiceRow] as small as the buttons it stands among. */
@Composable
private fun <T> ChoicePill(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val pill = remember { FocusRequester() }
    PillButton("$label: ${options.firstOrNull { it.first == selected }?.second ?: ""} ›", { open = true }, Modifier.focusRequester(pill))
    if (open) OptionsPanel(label, options, selected, onPick = onSelect) {
        open = false
        pill.requestFocusSoon()
    }
}

/** Several of a list: the chosen ones joined as the value; OK in the panel ticks or unticks, Back closes. */
@Composable
private fun <T> MultiRow(label: String, options: List<Pair<T, String>>, chosen: Set<T>, value: String, onToggle: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val row = remember { FocusRequester() }
    androidx.tv.material3.Surface(
        onClick = { open = true },
        modifier = Modifier.fillMaxWidth().focusRequester(row),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(androidx.compose.foundation.shape.RoundedCornerShape(6.dp)),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = androidx.compose.ui.graphics.Color(0x0DFFFFFF), focusedContainerColor = Pal.Accent,
            contentColor = Pal.Text, focusedContentColor = Pal.OnAccent,
        ),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, style = Type.Body.copy(color = androidx.compose.ui.graphics.Color.Unspecified), modifier = Modifier.weight(1f))
            Text(value, style = Type.Meta.copy(color = androidx.compose.ui.graphics.Color.Unspecified),
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 360.dp))
            Text("›", style = Type.Body.copy(color = androidx.compose.ui.graphics.Color.Unspecified))
        }
    }
    if (open) OptionsPanel(label, options, null, onPick = onToggle, isSelected = { it in chosen }, keepOpen = true) {
        open = false
        row.requestFocusSoon()
    }
}

/** The options of one setting, in a panel on the end side over a dimmed screen; Back closes it. */
@Composable
private fun <T> OptionsPanel(title: String, options: List<Pair<T, String>>, selected: T?, onPick: (T) -> Unit,
                             isSelected: (T) -> Boolean = { it == selected }, keepOpen: Boolean = false, onDismiss: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        val first = remember { FocusRequester() }
        val uiAlign = if (LocalLayoutDirection.current == LayoutDirection.Rtl)
            androidx.compose.ui.text.style.TextAlign.Right else androidx.compose.ui.text.style.TextAlign.Left
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
            LazyColumn(Modifier.fillMaxHeight().width(400.dp).background(androidx.compose.ui.graphics.Color(0xF70C0F16)),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 40.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                item { Text(title, style = Type.H2, modifier = Modifier.padding(start = 10.dp, bottom = 14.dp)) }
                items(options.size) { i ->
                    val (value, text) = options[i]
                    val isSel = isSelected(value)
                    androidx.tv.material3.Surface(
                        onClick = { onPick(value); if (!keepOpen) onDismiss() },
                        modifier = Modifier.fillMaxWidth().then(
                            if ((!keepOpen && isSel) || ((keepOpen || options.none { it.first == selected }) && i == 0)) Modifier.focusRequester(first) else Modifier),
                        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(androidx.compose.foundation.shape.RoundedCornerShape(6.dp)),
                        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
                            containerColor = androidx.compose.ui.graphics.Color.Transparent, focusedContainerColor = Pal.Accent,
                            contentColor = Pal.Text, focusedContentColor = Pal.OnAccent,
                        ),
                        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = 1f),
                    ) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                            // Lined up with the interface, also for a name in another script (עברית in an English UI)
                            Text(text, style = Type.Body.copy(color = androidx.compose.ui.graphics.Color.Unspecified, textAlign = uiAlign),
                                modifier = Modifier.weight(1f))
                            if (isSel) Icon(Ic.Check, null, Modifier.padding(start = 10.dp).size(16.dp))
                        }
                    }
                }
            }
        }
        LaunchedEffect(Unit) { delay(50); runCatching { first.requestFocus() } }
    }
}

private fun FocusRequester.requestFocusSoon() {
    // After the dialog window is gone, so focus lands in this window
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching { requestFocus() } }, 80)
}

@Composable
private fun OnOffRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) =
    ChoiceRow(label, listOf(true to stringResource(R.string.on), false to stringResource(R.string.off)), on, onChange)

@Composable
private fun Section(title: String) = Text(title, style = Type.H2, modifier = Modifier.padding(top = 18.dp))

/** A group's heading inside a category (Subtitles: look, languages, SubPilot). */
@Composable
private fun SubSection(title: String) = Text(title, style = Type.Meta.copy(color = Pal.Accent),
    modifier = Modifier.padding(top = 14.dp, start = 4.dp))
