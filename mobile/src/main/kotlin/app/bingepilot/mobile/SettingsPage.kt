package app.bingepilot.mobile

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bingepilot.BuildConfig
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Library
import app.bingepilot.core.LibraryType
import app.bingepilot.core.ModelCard
import app.bingepilot.core.OpenSubtitles
import app.bingepilot.data.Connection
import app.bingepilot.data.Connections
import app.bingepilot.data.DevTools
import app.bingepilot.data.Languages
import app.bingepilot.data.OpusMt
import app.bingepilot.data.Reports
import app.bingepilot.data.SubLangs
import app.bingepilot.data.Updater
import app.bingepilot.diag.Caps
import app.bingepilot.diag.Mem
import app.bingepilot.player.SubPilot
import app.bingepilot.ui.Accents
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.ProfileAvatar
import app.bingepilot.ui.Screen
import app.bingepilot.ui.UpdateHost
import app.bingepilot.ui.Updates
import app.bingepilot.ui.screens.LICENSES_URL
import app.bingepilot.ui.screens.SOURCE_URL
import app.bingepilot.ui.screens.modelError
import app.bingepilot.ui.screens.ownModelsCredit
import app.bingepilot.ui.screens.paintLegend
import app.bingepilot.ui.screens.rememberLibraryEdit
import app.bingepilot.ui.screens.save
import app.bingepilot.ui.screens.testerAnswer
import app.bingepilot.ui.signOut
import app.bingepilot.visibleEntries
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.bingepilot.ui.Spinner
import app.bingepilot.watchlistEntry
import app.bingepilot.ui.listRes

private enum class Part(val title: Int, val icon: ImageVector) {
    General(R.string.settings_general, Lu.Palette), Playback(R.string.settings_player, Lu.MonitorPlay),
    Subtitles(R.string.subtitles, Lu.Captions), Libraries(R.string.choose_libraries, Lu.Library), Downloads(R.string.m_downloads, Lu.Download),
    Connections(R.string.settings_connections, Lu.Server),
    Diagnostics(R.string.diagnostics, Lu.Stethoscope), About(R.string.about, Lu.Info),
    /** Testers' phones only ([DevTools]). */
    Developer(R.string.dev_tools, Lu.Sliders),
}

private val SkipModes = listOf("button" to R.string.mode_button, "auto" to R.string.mode_auto, "off" to R.string.mode_off)

/** The profile, then the settings by subject, each showing what it is set to. Only what matters on a phone. */
@Composable
fun SettingsPage() {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val nav = LocalNav.current
    val dev by LocalContextApp().devTools.isOpen.collectAsState()
    LaunchedEffect(dev) { if (!dev && open == Part.Developer.name) open = null }
    BackHandler(open != null) { open = null }
    AnimatedContent(open, label = "part", transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(100)) }) { o ->
        val part = Part.entries.find { it.name == o }
        Column(Modifier.fillMaxSize().imePadding()) {
            Row(Modifier.padding(top = topBar() + 4.dp, start = 6.dp, end = 16.dp).fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconBtn(Lu.Back, stringResource(R.string.back), { if (open != null) open = null else nav.pop() })
                Txt(stringResource(part?.title ?: R.string.settings), 24f, 800, lines = 1, modifier = Modifier.weight(1f))
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = bottomBar() + 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                when (part) {
                    null -> Front { open = it.name }
                    Part.General -> General()
                    Part.Playback -> Playback()
                    Part.Subtitles -> Subtitles()
                    Part.Libraries -> Libraries()
                    Part.Downloads -> OnPhone()
                    Part.Connections -> Servers()
                    Part.Diagnostics -> Diagnostics()
                    Part.About -> About()
                    Part.Developer -> Developer()
                }
            }
        }
    }
}

@Composable
private fun Front(onOpen: (Part) -> Unit) {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val pr = app.prefs
    val watchlist = stringResource(listRes(app.server, R.string.watchlist))
    val shown by produceState<Int?>(null) {
        value = runCatching { val s = app.requireServer()
            app.visibleEntries(s.libraries() + listOfNotNull(s.personalList?.let { watchlistEntry(watchlist) })).size }.getOrNull()
    }
    val here = onPhone()
    var address by remember { mutableStateOf(false) }
    var moved by remember { mutableIntStateOf(0) }
    val name = pr.profileName ?: pr.serverName.orEmpty()
    Row(Modifier.fillMaxWidth().background(P.Surface, RoundedCornerShape(18.dp)).tap(RoundedCornerShape(18.dp)) { nav.push(Screen.Profiles(fromMenu = true)) }.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        ProfileAvatar(name, pr.profileThumb, Modifier.size(60.dp), 24.sp, px = 200)
        Column(Modifier.weight(1f)) {
            Txt(name, 19f, 700, lines = 1, content = true, modifier = Modifier.fillMaxWidth())
            Txt(kindName(pr.serverKind), 14f, color = P.Dim, modifier = Modifier.fillMaxWidth())
        }
        Pill(stringResource(R.string.profile_switch), { nav.push(Screen.Profiles(fromMenu = true)) })
    }
    @Composable fun row(p: Part, value: String) = PartRow(p.icon, stringResource(p.title), value) { onOpen(p) }
    Group {
        row(Part.General, "${iso(Languages.byCode(pr.language).nativeName)} · ${stringResource(Accents.byId(pr.accent).name)}")
        row(Part.Playback, if (pr.autoNext) stringResource(R.string.auto_next) else "")
        row(Part.Subtitles, listOfNotNull(iso(SubLangs.name(pr.subLang)), if (pr.autoDownloadSub) stringResource(R.string.m_subpilot_auto) else null).joinToString(" · "))
    }
    // The one in use; those of the other connections are in their part
    val active = remember(moved) { app.activeConnection() }
    if (active != null) Group {
        PartRow(Lu.Globe, stringResource(R.string.m_address), active.address?.let { iso(it.removePrefix("http://")) } ?: stringResource(R.string.m_address_auto)) { address = true }
    }
    if (address && active != null) {
        val scope = LocalContextScope.current
        AddressSheet(active, { address = false }) { moved++; scope.launch { runCatching { app.connectSaved() } } }
    }
    Group {
        row(Part.Libraries, shown?.let { stringResource(R.string.m_shown, it) }.orEmpty())
        row(Part.Downloads, if (here.second > 0) iso(sizeText(here.second)) else "")
        row(Part.Connections, app.connections().map { kindName(it.kind) }.distinct().joinToString(", ").ifEmpty { kindName(pr.serverKind) })
        row(Part.Diagnostics, "")
        row(Part.About, stringResource(R.string.version, iso(BuildConfig.VERSION_NAME)))
        val dev by app.devTools.isOpen.collectAsState()
        if (dev) row(Part.Developer, "")
    }
}

private fun kindName(kind: String) = if (kind == "jellyfin") "Jellyfin" else "Plex"

@Composable
private fun PartRow(icon: ImageVector, name: String, value: String, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().height(61.dp).background(P.Surface).tap(onClick = onClick).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Ico(icon, 22.dp, P.Accent)
        Txt(name, 16.5f, 500, lines = 1, modifier = Modifier.padding(horizontal = 16.dp))
        Txt(value, 14f, color = P.Dim, lines = 1, align = TextAlign.End, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(16.dp))
        Ico(Lu.Next, 18.dp, P.Dim)
    }

// The rows of a setting

@Composable
private fun Row2(name: String, value: String?, onClick: () -> Unit, icon: ImageVector? = Lu.Next, danger: Boolean = false, end: @Composable (() -> Unit)? = null) =
    Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).background(P.Surface).tap(onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Txt(name, 16f, 500, if (danger) P.Bad else P.Text, modifier = Modifier.fillMaxWidth(), content = false)
            if (!value.isNullOrEmpty()) Txt(value, 13.5f, color = P.Dim, modifier = Modifier.padding(top = 1.dp).fillMaxWidth())
        }
        if (end != null) end() else if (icon != null) Ico(icon, 18.dp, P.Dim)
    }

@Composable
private fun <T> Pick(name: String, options: List<Pair<T, String>>, start: T, note: String? = null, onPick: (T) -> Unit) {
    var v by remember { mutableStateOf(start) }
    var open by remember { mutableStateOf(false) }
    Row2(name, options.firstOrNull { it.first == v }?.second, { open = true })
    if (open) PickSheet(name, options, v, { open = false }, note) { v = it; onPick(it) }
}

@Composable
private fun Switch(name: String, start: Boolean, onChange: (Boolean) -> Unit) {
    var v by remember { mutableStateOf(start) }
    Row2(name, null, { v = !v; onChange(v) }) { Toggle(v) }
}

/** Several of a list; the sheet stays open. */
@Composable
private fun <T> Several(name: String, options: List<Pair<T, String>>, on: Set<T>, value: String, note: String? = null, onToggle: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row2(name, value, { open = true })
    if (open) Sheet({ open = false }) {
        SheetTitle(name)
        if (note != null) Txt(note, 13.5f, color = P.Dim, line = 1.45f, modifier = Modifier.padding(start = 22.dp, end = 22.dp, bottom = 8.dp))
        LazyColumn(Modifier.weight(1f, fill = false)) { items(options.size) { i -> val (v, t) = options[i]
            SheetRow(null, t, { onToggle(v) }, on = v in on, content = true) } }
    }
}

@Composable private fun Label(text: String) = Txt(text, 14f, 600, P.Accent, Modifier.padding(start = 6.dp, end = 6.dp, top = 8.dp).fillMaxWidth())
@Composable private fun Small(text: String) = Txt(text, 13.5f, color = P.Dim, line = 1.5f, modifier = Modifier.padding(horizontal = 6.dp).fillMaxWidth())

@Composable
private fun General() {
    val app = LocalContextApp(); val pr = app.prefs; val ctx = LocalContext.current
    Group {
        Pick(stringResource(R.string.settings_language), Languages.all.map { it.code to it.nativeName }, pr.language) {
            if (it != pr.language) { pr.language = it; ctx.activity()?.recreate() }
        }
        Pick(stringResource(R.string.settings_accent), Accents.all.map { it.id to stringResource(it.name) }, pr.accent) {
            if (it != pr.accent) { pr.accent = it; Accents.current = Accents.byId(it); ctx.activity()?.recreate() }
        }
    }
    Group {
        Switch(stringResource(R.string.theme_music), pr.themeMusic) { pr.themeMusic = it; if (!it) app.theme.stop() }
        Pick(stringResource(R.string.theme_volume), listOf(0.03f to stringResource(R.string.vol_low), 0.07f to stringResource(R.string.vol_medium),
            0.15f to stringResource(R.string.vol_high)), pr.themeVolume) { pr.themeVolume = it }
    }
    var limit by remember { mutableIntStateOf(pr.storeLimitMb) }
    var used by remember { mutableStateOf(-1L) }
    LaunchedEffect(limit) { used = withContext(Dispatchers.IO) { app.store.trim(); app.store.sizeBytes() } }
    Group {
        Pick(stringResource(R.string.store_limit) + if (used < 0) "" else stringResource(R.string.store_used, "%.1f".format(used / 1048576f)),
            listOf(5, 10, 20, 50, 100, 200).map { it to stringResource(R.string.mb_n, it) }, limit) { limit = it; pr.storeLimitMb = it }
    }
}

@Composable
private fun Playback() {
    val pr = LocalContextApp().prefs
    Group {
        Switch(stringResource(R.string.auto_next), pr.autoNext) { pr.autoNext = it }
        Pick(stringResource(R.string.seek_previews), listOf("all" to stringResource(R.string.previews_all), "server" to stringResource(R.string.previews_server),
            "off" to stringResource(R.string.off)), pr.seekPreviews) { pr.seekPreviews = it }
        Switch(stringResource(R.string.av1_convert), pr.av1Convert) { pr.av1Convert = it }
    }
    Label(stringResource(R.string.settings_skip))
    val modes = SkipModes.map { it.first to stringResource(it.second) }
    Group {
        Pick(stringResource(R.string.skip_intro_setting), modes, pr.skipIntro) { pr.skipIntro = it }
        Pick(stringResource(R.string.skip_credits_setting), modes, pr.skipCredits) { pr.skipCredits = it }
    }
    Group {
        Pick(stringResource(R.string.skip_countdown), listOf(0 to stringResource(R.string.skip_now)) + listOf(5, 7, 10, 15).map { it to stringResource(R.string.seconds_n, it) },
            pr.skipCountdown) { pr.skipCountdown = it }
        Pick(stringResource(R.string.skip_early), listOf(0 to stringResource(R.string.off)) + listOf(2, 5, 10).map { it to stringResource(R.string.seconds_n, it) },
            pr.skipEarlySec) { pr.skipEarlySec = it }
    }
}

@Composable
private fun Subtitles() {
    val app = LocalContextApp(); val pr = app.prefs
    Label(stringResource(R.string.sub_group_look))
    Group {
        Pick(stringResource(R.string.sub_size), listOf(60 to stringResource(R.string.size_small), 80 to stringResource(R.string.size_medium),
            100 to stringResource(R.string.size_large), 130 to stringResource(R.string.size_xlarge)), pr.subScale) { pr.subScale = it }
        Pick(stringResource(R.string.sub_font), listOf("Sans" to stringResource(R.string.font_sans), "Condensed" to stringResource(R.string.font_condensed),
            "Serif" to stringResource(R.string.font_serif)), pr.subFont) { pr.subFont = it }
        Pick(stringResource(R.string.sub_color), listOf("White" to stringResource(R.string.color_white), "Yellow" to stringResource(R.string.color_yellow)), pr.subColor) { pr.subColor = it }
        Pick(stringResource(R.string.sub_edge), listOf("Outline" to stringResource(R.string.edge_outline), "Shadow" to stringResource(R.string.edge_shadow),
            "Box" to stringResource(R.string.edge_box)), pr.subEdge) { pr.subEdge = it }
    }
    Label(stringResource(R.string.sub_group_langs))
    var langs by remember { mutableStateOf(pr.subLangs) }
    Group {
        Pick(stringResource(R.string.sub_search_lang), SubLangs.codes.map { it to SubLangs.name(it) }, langs.first()) { pr.subLang = it; langs = pr.subLangs }
        val extra = langs.drop(1)
        Several(stringResource(R.string.sub_more_langs), SubLangs.codes.filter { it != langs.first() }.map { it to SubLangs.name(it) }, extra.toSet(),
            extra.joinToString(", ") { SubLangs.name(it) }.ifEmpty { stringResource(R.string.sub_langs_none) }) { c ->
            pr.subLangs = listOf(langs.first()) + if (c in extra) extra - c else (extra + c).sortedBy { SubLangs.codes.indexOf(it) }
            langs = pr.subLangs
        }
        Pick(stringResource(R.string.other_subs), listOf("dim" to stringResource(R.string.other_subs_dim), "hide" to stringResource(R.string.other_subs_hide)), pr.otherSubs) { pr.otherSubs = it }
    }
    Label(stringResource(R.string.sub_group_downloads))
    Group { SubtitleAccount() }
    Label(stringResource(R.string.sub_group_auto))
    Group {
        Switch(stringResource(R.string.auto_download_sub), pr.autoDownloadSub) { pr.autoDownloadSub = it }
        Switch(stringResource(R.string.smart_sync), pr.smartSync) { pr.smartSync = it }
        Switch(stringResource(R.string.mt_show_english), pr.mtShowEnglish) { pr.mtShowEnglish = it }
        if (app.server?.features?.subtitleUpload == true) Switch(stringResource(R.string.sub_upload), pr.subUpload) { pr.subUpload = it }
        val libs by produceState(emptyList<Library>()) { value = runCatching { app.server?.libraries().orEmpty() }.getOrDefault(emptyList()).filter { it.type != LibraryType.PersonalList } }
        var off by remember { mutableStateOf(emptySet<String>()) }
        LaunchedEffect(libs) { off = libs.filter { pr.mtOff(it.id) }.map { it.id }.toSet() }
        // Two libraries may share a name: the second gets (2)
        val names = libs.mapIndexed { i, l -> l.id to (l.title + libs.take(i).count { it.title == l.title }.let { n -> if (n > 0) " (${n + 1})" else "" }) }
        if (libs.isNotEmpty()) Several(stringResource(R.string.mt_off_libs), names, off,
            names.filter { it.first in off }.joinToString(", ") { it.second }.ifEmpty { stringResource(R.string.mt_off_libs_none) }) { id ->
            pr.setMtOff(id, id !in off); off = if (id in off) off - id else off + id
        }
        Models(langs)
    }
    Small(stringResource(R.string.mt_opus_note))
    Group { ResetSubs() }
    Small(stringResource(R.string.sub_delay_note))
}

/** The translation models for the subtitle languages: each opens a sheet that says what it is, with the download, or the delete of one that is here. */
@Composable
private fun Models(langs: List<String>) {
    val app = LocalContextApp(); val tr = app.translator
    val scope = LocalContextScope.current
    val busy by tr.opus.downloading.collectAsState()
    val cards by tr.opus.cards.collectAsState()
    val changes by tr.opus.changes.collectAsState()
    val listing by tr.opus.listing.collectAsState()
    var ready by remember { mutableStateOf(emptySet<String>()) }
    var failed by remember { mutableStateOf(emptyMap<String, Int>()) } // what to say of each
    LaunchedEffect(Unit) { tr.refreshLater(10 * 60_000L) }
    LaunchedEffect(changes) { ready = tr.opus.installed().toSet() }
    val models = remember(cards, ready, langs) { tr.models(langs) }
    val lang = Languages.byCode(app.prefs.language).tag
    val version = stringResource(R.string.mt_model_version)
    fun family(m: String) = tr.opus.family(m)
    fun name(m: String): String { val n = SubLangs.name(family(m)); val own = tr.opus.name(m)
        return if (own != null) "$n · $own" else if (tr.opus.version(m) > 1 || models.count { family(it) == family(m) } > 1) version.format(n, "${tr.opus.version(m)}") else n }
    val experimental = stringResource(R.string.mt_model_experimental); val recommended = stringResource(R.string.mt_model_recommended); val size = stringResource(R.string.mt_size)
    fun mark(c: ModelCard) = if (c.experimental) experimental else if (c.recommended && models.count { family(it) == c.lang } > 1) recommended else null
    fun size(m: String) = tr.opus.size(m).takeIf { it > 0 }?.let { iso(size.format("${it / 1_000_000}")) }
    fun turn(m: String, want: Boolean) {
        failed = failed - m
        scope.launch {
            runCatching { if (want) tr.opus.install(m) else tr.delete(m) }.exceptionOrNull()?.let { failed = failed + (m to modelError(it)) }
            ready = tr.opus.installed().toSet()
        }
    }
    var ask by remember { mutableStateOf<ModelCard?>(null) }
    var open by remember { mutableStateOf(false) }
    if (models.isEmpty()) {
        // No list yet (none ships inside the app): what stands in its place, where a language could be translated
        val waiting = when (listing) { OpusMt.Listing.Searching -> R.string.mt_models_searching; OpusMt.Listing.Failed -> R.string.mt_models_none; else -> null }
        if (waiting != null && langs.any { it != "en" && it in SubLangs.codes }) Row2(stringResource(R.string.mt_models), stringResource(waiting), {}, icon = null)
        return // else: subtitles only in a language nothing is translated into
    }
    val now = busy.entries.firstOrNull { it.key in models }
    Row2(stringResource(R.string.mt_models), if (now != null) "${name(now.key)} · ${stringResource(R.string.mt_downloading)} ${now.value}%"
        else models.filter { it in ready }.joinToString(", ") { name(it) }.ifEmpty { stringResource(R.string.sub_langs_none) }, { open = true })
    if (open) Sheet({ open = false }) {
        SheetTitle(stringResource(R.string.mt_models))
        LazyColumn(Modifier.weight(1f, fill = false)) { items(models.size) { i ->
            val m = models[i]; val c = cards.firstOrNull { it.id == m }
            val state = listOfNotNull(when {
                m in busy -> stringResource(R.string.mt_downloading) + (busy[m]?.takeIf { it > 0 }?.let { " $it%" } ?: "")
                m in failed -> stringResource(failed.getValue(m))
                c == null -> if (listing == OpusMt.Listing.Ready) stringResource(R.string.mt_model_old) else null // with no list: not known to be withdrawn
                else -> mark(c)
            }, if (m in busy) null else size(m)).joinToString(" · ")
            SheetRow(null, name(m), {
                // With no list, a model on the device still has its own card to tell of it
                if (m !in busy) { ask = c ?: tr.opus.card(m).takeIf { listing != OpusMt.Listing.Ready }; if (ask == null && m in ready) turn(m, false) } // withdrawn: nothing to tell of it
            }, on = m in ready, detail = state.ifEmpty { null }, content = true,
                end = if (m in busy) ({ Spinner(size = 20.dp) }) else if (m in ready) null else ({ Ico(Lu.Download, 20.dp, P.Dim) }))
        } }
    }
    ask?.let { c -> ModelSheet(c, name(c.id), listOfNotNull(c.label(lang), mark(c), size(c.id)), lang, c.id in ready, { ask = null }) { turn(c.id, it) } }
}

private val LINK = Regex("""https://\S+""")
/** A model's credits without what is a row of its own below them: a line that is only the first address, and the line that names it ("...:"). */
internal fun creditsText(credits: String): String = credits.lines().let { l ->
    val at = l.indexOfFirst { it.isNotBlank() && LINK.replaceFirst(it, "").isBlank() }
    l.filterIndexed { i, x -> at < 0 || i != at && !(i == at - 1 && x.trimEnd(' ', '\u200f').endsWith(':')) }.joinToString("\n")
}
@Composable
private fun LicensesRow(url: String) {
    val web = LocalUriHandler.current
    Row2(stringResource(R.string.mt_licenses), iso(url.removePrefix("https://")), { runCatching { web.openUri(url) } }, icon = Lu.External)
}

/** A model: its number, [facts] (recommended, size), what it does and who made it, in [lang]; at the end the download, or for one that is [here] the delete. */
@Composable
internal fun ModelSheet(card: ModelCard, name: String, facts: List<String>, lang: String, here: Boolean, onDismiss: () -> Unit, onTurn: (Boolean) -> Unit) = Sheet(onDismiss) {
    SheetTitle(name)
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
        Column(Modifier.padding(horizontal = 22.dp)) {
            Txt((listOf(card.generation) + facts).joinToString(" · "), 14f, color = P.Accent)
            card.about(lang)?.let { Txt(it, 15f, color = P.Body, line = 1.5f, modifier = Modifier.padding(top = 12.dp)) }
            card.credits(lang)?.let {
                Txt(stringResource(R.string.mt_model_credits), 14f, 600, P.Accent, Modifier.padding(top = 18.dp))
                Txt(creditsText(it), 13.5f, color = P.Dim, line = 1.6f, modifier = Modifier.padding(top = 4.dp))
            }
        }
        // Here it opens; on a TV it is only to read
        card.credits(lang)?.let { LINK.find(it) }?.let { Group(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp)) { LicensesRow(it.value) } }
        Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MainBtn(stringResource(if (here) R.string.close else R.string.cancel), onDismiss, Modifier.weight(1f), second = true)
            MainBtn(stringResource(if (here) R.string.menu_delete else R.string.mt_model_dl), { onDismiss(); onTurn(!here) }, Modifier.weight(1f), danger = here)
        }
    }
}

@Composable
private fun ResetSubs() {
    val app = LocalContextApp(); val ctx = LocalContext.current
    val scope = LocalContextScope.current
    var ask by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    Row2(stringResource(R.string.sub_reset), stringResource(if (done) R.string.sub_reset_done else R.string.sub_reset_detail), { ask = true; done = false }, icon = null, danger = true)
    if (ask) ConfirmSheet(stringResource(R.string.sub_reset), stringResource(R.string.sub_reset_detail), stringResource(R.string.menu_delete), { ask = false }) {
        scope.launch { withContext(Dispatchers.IO) { SubPilot.forgetAll(app.store, ctx.cacheDir) }; done = true }
    }
}

/** A question before something that can't be undone. */
@Composable
fun ConfirmSheet(title: String, text: String, go: String, onDismiss: () -> Unit, onGo: () -> Unit) = Sheet(onDismiss) {
    SheetTitle(title, content = true)
    Txt(text, 15f, color = P.Body, line = 1.5f, modifier = Modifier.padding(horizontal = 22.dp))
    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MainBtn(stringResource(R.string.cancel), onDismiss, Modifier.weight(1f), second = true)
        MainBtn(go, { onDismiss(); onGo() }, Modifier.weight(1f), danger = true)
    }
}

/** The user's own OpenSubtitles account on this phone. */
@Composable
private fun SubtitleAccount() {
    val app = LocalContextApp(); val os = app.openSubtitles
    val scope = LocalContextScope.current
    var signedIn by remember { mutableStateOf(os.signedIn) }
    var account by remember { mutableStateOf<OpenSubtitles.Account?>(null) }
    var sheet by remember { mutableStateOf(false) }
    var out by remember { mutableStateOf(false) }
    LaunchedEffect(signedIn) { account = if (signedIn) withContext(Dispatchers.IO) { runCatching { os.account() }.getOrNull() } else null }
    val a = account
    Row2(stringResource(R.string.os_account), when {
        !os.usable -> stringResource(R.string.os_unavailable)
        !signedIn -> stringResource(R.string.os_signed_out)
        else -> stringResource(if (a?.vip == true) R.string.os_signed_in_vip else R.string.os_signed_in, iso(os.user.orEmpty())) +
            (a?.remaining?.let { " · " + stringResource(R.string.os_left, it) } ?: "")
    }, { if (os.usable) { if (signedIn) out = true else sheet = true } })
    if (out) ConfirmSheet(stringResource(R.string.os_account), stringResource(R.string.os_signed_in, iso(os.user.orEmpty())), stringResource(R.string.sign_out), { out = false }) {
        scope.launch { withContext(Dispatchers.IO) { os.signOut() }; app.subtitleAccountChanged(); signedIn = false }
    }
    if (sheet) {
        var user by remember { mutableStateOf(os.user.orEmpty()) }
        var pass by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var problem by remember { mutableStateOf<String?>(null) }
        val wrong = stringResource(R.string.jf_wrong)
        fun signIn() {
            if (busy || user.isBlank() || pass.isEmpty()) return
            busy = true; problem = null
            scope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { os.signIn(user.trim(), pass) } }
                busy = false
                r.onSuccess { sheet = false; account = it; signedIn = true; app.subtitleAccountChanged() }
                    .onFailure { e -> problem = if (e is OpenSubtitles.Failure && (e.code == 401 || e.code == 400)) wrong else e.message ?: e.javaClass.simpleName }
            }
        }
        Sheet({ if (!busy) sheet = false }) {
            SheetTitle(stringResource(R.string.os_account))
            Column(Modifier.padding(horizontal = 16.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Small(stringResource(R.string.os_sign_in_hint))
                Field(user, { user = it; problem = null }, stringResource(R.string.jf_user))
                Field(pass, { pass = it; problem = null }, stringResource(R.string.jf_pass), password = true, action = ImeAction.Go) { signIn() }
                problem?.let { Txt(it, 14f, color = P.Bad) }
                MainBtn(stringResource(if (busy) R.string.os_signing_in else R.string.jf_sign_in), { signIn() }, Modifier.fillMaxWidth(), enabled = !busy)
            }
        }
    }
}

@Composable
private fun Libraries() {
    val app = LocalContextApp()
    var reload by remember { mutableIntStateOf(0) }
    val ed = rememberLibraryEdit(reload)
    val r = ed.result
    Small(stringResource(R.string.libraries_profile_note, iso(app.prefs.profileName ?: app.prefs.serverName ?: "")))
    when {
        r == null -> Waiting(Modifier.fillMaxWidth().height(200.dp))
        r.isFailure -> { Small(r.exceptionOrNull()?.message ?: stringResource(R.string.profile_unreachable)); Pill(stringResource(R.string.retry), { reload++ }, icon = Lu.Refresh) }
        else -> { LibraryRows(ed) { app.save(ed) }; Box(Modifier.padding(horizontal = 6.dp)) { LibraryNote(ed) } }
    }
}

/** How many titles are on the phone, and their size. */
@Composable
private fun onPhone(): Pair<Int, Long> {
    val off = rememberOffline()
    val all by off.store.saved.collectAsState()
    val size by produceState(0L, all) { value = withContext(Dispatchers.IO) { off.store.usedBytes() } }
    return all.count { off.mine(it.scope) } to size
}

@Composable
private fun OnPhone() {
    val off = rememberOffline(); val nav = LocalNav.current
    val (count, size) = onPhone()
    val free by produceState(0L, size) { value = withContext(Dispatchers.IO) { off.store.freeBytes() } }
    var remove by remember { mutableStateOf(false) }
    Group { Row2(stringResource(R.string.m_dl_go), stringResource(R.string.m_dl_space, iso(sizeText(size)), iso(sizeText(free))), { nav.toDownloads() }) }
    Label(stringResource(R.string.m_keep))
    var number by remember { mutableIntStateOf(off.keepCount) }
    Group {
        Row(Modifier.fillMaxWidth().background(P.Surface).padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Txt(stringResource(R.string.m_keep_setting), 16f, 500, modifier = Modifier.weight(1f))
            Stepper(number, { number = it }) { if (off.keepCount != number) off.keepCount = number }
        }
    }
    Small(stringResource(R.string.m_keep_setting_note))
    Group { Switch(stringResource(R.string.m_dl_mobile), off.mobileData) { off.mobileData = it } }
    Small(stringResource(R.string.m_dl_mobile_note))
    if (count > 0) Group { Row2(stringResource(R.string.m_dl_remove_all), null, { remove = true }, icon = null, danger = true) }
    if (remove) ConfirmSheet(stringResource(R.string.m_dl_remove_all), stringResource(R.string.m_dl_remove_note), stringResource(R.string.menu_delete), { remove = false }) { off.removeAll() }
}

@Composable
private fun Servers() {
    val app = LocalContextApp(); val nav = LocalNav.current; val ctx = LocalContext.current
    var reload by remember { mutableIntStateOf(0) }
    val active = remember(reload) { if (app.server != null) app.activeConnection() else null }
    val list = remember(reload) { active?.let { Connections.upsert(app.connections(), it) } ?: app.connections() }
    var remove by remember { mutableStateOf<Connection?>(null) }
    var address by remember { mutableStateOf<Connection?>(null) }
    val scope = LocalContextScope.current
    val off = rememberOffline()
    val online by off.online.collectAsState()
    list.forEach { c ->
        Group {
            Row(Modifier.fillMaxWidth().background(P.Surface).padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                ServerFace(c.kind, 38.dp)
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    Txt(listOfNotNull(c.serverName, c.userName?.takeIf { it != c.serverName }).joinToString(" · ") { iso(it) }, 16f, 600, lines = 1, modifier = Modifier.fillMaxWidth())
                    val on = c.key == active?.key
                    Txt("${kindName(c.kind)} · ${((if (on) app.serverAt else null) ?: c.uri).substringAfter("://")}", 13f, color = P.Dim, lines = 1, content = true, modifier = Modifier.fillMaxWidth())
                    if (on && online) Txt(stringResource(R.string.server_connected), 13f, 600, P.Accent, modifier = Modifier.fillMaxWidth())
                }
                IconBtn(Lu.LogOut, stringResource(R.string.sign_out), { remove = c }, tint = P.Bad, iconSize = 20.dp)
            }
            Row2(stringResource(R.string.m_address), c.address?.let { iso(it.removePrefix("http://")) } ?: stringResource(R.string.m_address_auto), { address = c })
        }
    }
    Group {
        Row2(stringResource(R.string.profile_add), null, { nav.push(Screen.Welcome(firstRun = false)) }) { Ico(Lu.Plus, 20.dp, P.Dim) }
        Row2(stringResource(R.string.profile_switch), null, { nav.push(Screen.Profiles(fromMenu = true)) })
    }
    Group { Switch(stringResource(R.string.auto_profile), app.prefs.autoProfile) { app.prefs.autoProfile = it } }
    Small(stringResource(R.string.auto_profile_note))
    address?.let { c -> AddressSheet(c, { address = null }) {
        reload++
        // The one in use moves to its new address at once
        if (c.key == app.activeConnection()?.key) scope.launch { runCatching { app.connectSaved() }; reload++ }
    } }
    remove?.let { c -> ConfirmSheet(c.serverName, stringResource(R.string.server_forget_confirm) + if (off.count(c) > 0) "\n" + stringResource(R.string.m_dl_sign_out) else "",
        stringResource(R.string.sign_out), { remove = null }) {
        off.signedOut(c, c.key == app.activeConnection()?.key)
        if (c.key == app.activeConnection()?.key) signOut(ctx, nav) else { app.removeConnection(c); reload++ }
    } }
}

@Composable
private fun Diagnostics() {
    val app = LocalContextApp(); val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<Int?>(null) }
    var report by remember { mutableStateOf(false) }
    var mem by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(Unit) { while (true) { mem = withContext(Dispatchers.Default) { Mem.report(ctx) }; delay(2000) } }
    Group {
        Row2(stringResource(R.string.update_check), status?.let { stringResource(it) } ?: stringResource(R.string.version, iso("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")), {
            status = R.string.update_checking
            scope.launch { Updater.check(app.http, app.prefs.betaUpdates).fold({ rel -> status = if (rel == null) R.string.update_none else null; Updates.offer = rel }, { status = R.string.update_error }) }
        })
        Pick(stringResource(R.string.update_channel), listOf(false to stringResource(R.string.update_stable), true to stringResource(R.string.update_beta)), app.prefs.betaUpdates) {
            app.prefs.betaUpdates = it; status = null
        }
    }
    Small(stringResource(R.string.update_beta_note))
    if (Reports.available) Group { Row2(stringResource(R.string.report_button_send), null, { report = true }) }
    Column(Modifier.fillMaxWidth().background(P.Surface, RoundedCornerShape(18.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val tech = remember { Caps.hdrReport(ctx) + Caps.videoReport() }
        (mem + tech).forEach { Txt(it, 12.5f, color = P.Dim, ltr = true, modifier = Modifier.fillMaxWidth()) }
    }
    if (report) ReportSheet { report = false }
}

@Composable
private fun About() {
    val uri = LocalUriHandler.current
    // The version pressed several times asks about the developer tools
    var presses by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxWidth().background(P.Surface, RoundedCornerShape(18.dp)).padding(16.dp)) {
        Txt(stringResource(R.string.app_name), 19f, 700, modifier = Modifier.fillMaxWidth())
        Txt(stringResource(R.string.version, iso("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")), 14f, color = P.Dim,
            modifier = Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null) { presses++ })
    }
    if (presses >= DevTools.PRESSES) DevToolsSheet { presses = 0 }
    Label(stringResource(R.string.about_source))
    Small(stringResource(R.string.about_license))
    Group { Row2("GitHub", iso(SOURCE_URL.removePrefix("https://")), { runCatching { uri.openUri(SOURCE_URL) } }, icon = Lu.External) }
    Label(stringResource(R.string.mt_models))
    ownModelsCredit()?.let { Small(iso(it)) }
    Small(stringResource(R.string.about_opus))
    Group { LicensesRow(LICENSES_URL) }
}

/** Turns the developer tools on, where the developer added this phone. */
@Composable
private fun DevToolsSheet(onDismiss: () -> Unit) {
    val app = LocalContextApp()
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(if (app.devTools.isOpen.value) R.string.dev_opened else R.string.dev_note) }
    val answered = status == R.string.dev_opened || status == R.string.dev_not_listed
    Sheet(onDismiss) {
        SheetTitle(stringResource(if (answered) R.string.dev_tools else R.string.dev_ask))
        Txt(stringResource(status), 15f, color = P.Body, line = 1.5f, modifier = Modifier.padding(horizontal = 22.dp).fillMaxWidth())
        if (status == R.string.dev_not_listed) Txt(stringResource(R.string.dev_code, iso(app.devTools.code)), 15f, 600, modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 8.dp).fillMaxWidth())
        Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MainBtn(stringResource(if (answered) R.string.close else R.string.cancel), onDismiss, Modifier.weight(1f), second = true)
            if (!answered) MainBtn(stringResource(R.string.dev_yes), {
                status = R.string.update_checking
                scope.launch { status = testerAnswer(app.devTools.check()) }
            }, Modifier.weight(1f), enabled = status != R.string.update_checking)
        }
    }
}

@Composable
private fun Developer() {
    val app = LocalContextApp()
    Group { Switch(stringResource(R.string.dev_paint), app.devTools.paintTags) { app.devTools.paintTags = it } }
    Column(Modifier.padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        paintLegend.forEach { (text, colour) -> Txt("● " + stringResource(text), 14f, color = colour ?: P.Text, modifier = Modifier.fillMaxWidth()) }
    }
    Small(stringResource(R.string.dev_paint_note))
    Small(stringResource(R.string.dev_code, iso(app.devTools.code)))
}

@Composable
private fun ReportSheet(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    Sheet({ if (!busy) onDismiss() }) {
        SheetTitle(stringResource(R.string.report_title))
        Column(Modifier.padding(horizontal = 16.dp).weight(1f, fill = false).verticalScroll(rememberScrollState()).imePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val code = sent
            if (code != null) {
                Txt(stringResource(R.string.report_done, iso(code)), 17f, 600, modifier = Modifier.padding(horizontal = 6.dp).fillMaxWidth())
                MainBtn(stringResource(R.string.close), onDismiss, Modifier.fillMaxWidth(), second = true)
            } else {
                Field(text, { text = it.take(2000) }, stringResource(R.string.report_what), lines = 3, action = ImeAction.Default)
                Small(stringResource(R.string.report_note_send))
                if (failed) Txt(stringResource(R.string.report_send_failed), 14f, color = P.Bad, modifier = Modifier.padding(horizontal = 6.dp))
                MainBtn(stringResource(if (busy) R.string.report_sending_net else R.string.report_send_go), {
                    busy = true; failed = false
                    scope.launch { Reports.send(ctx, text).fold({ sent = it }, { failed = true }); busy = false }
                }, Modifier.fillMaxWidth(), enabled = !busy)
            }
        }
    }
}

/** An update on offer, as a sheet. The browser downloads the file, and the user opens it: this app may not install apps. */
@Composable
fun PhoneUpdates() = UpdateHost { rel, dismiss ->
    val app = LocalContextApp(); val web = LocalUriHandler.current
    var failed by remember { mutableStateOf(false) }
    Sheet(dismiss) {
        SheetTitle(stringResource(R.string.update_title, iso(rel.version)))
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Small(stringResource(R.string.update_body, iso(BuildConfig.VERSION_NAME)))
            if (failed) Txt(stringResource(R.string.update_failed), 14f, color = P.Bad, modifier = Modifier.padding(horizontal = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MainBtn(stringResource(R.string.update_later), { app.prefs.updateSkipped = rel.code; dismiss() }, Modifier.weight(1f), second = true)
                MainBtn(stringResource(R.string.update_now), {
                    runCatching { web.openUri(rel.url) }.fold({ dismiss() }, { failed = true })
                }, Modifier.weight(1f))
            }
        }
    }
}
