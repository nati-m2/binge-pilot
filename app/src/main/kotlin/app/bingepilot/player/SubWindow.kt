package app.bingepilot.player

import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.MediaServer
import app.bingepilot.core.MediaVersion
import app.bingepilot.core.SubtitleIssue
import app.bingepilot.core.RefSync
import app.bingepilot.core.SubMatch
import app.bingepilot.core.SubScore
import app.bingepilot.core.SubtitleResult
import app.bingepilot.core.Track
import app.bingepilot.core.TrackMatcher
import app.bingepilot.data.SubLangs
import app.bingepilot.ui.Ic
import app.bingepilot.ui.streamLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The subtitles window (the subtitles button): SubPilot's page with its card and plan, then a page per
 * subtitle language with what the player has and what can be downloaded; choosing and downloading here.
 */
class SubWindow(private val s: PlayerSession, private val tracks: PlayerTracks, private val sync: SubSync,
                private val runner: PilotRunner) {
    // The player's state, by the names the code below has always used
    private var item: Item? get() = s.item; set(v) { s.item = v }
    private var part: MediaVersion? get() = s.part; set(v) { s.part = v }
    private val engine get() = s.engine
    private val server: MediaServer get() = s.server
    private val ui get() = s.ui
    private val app get() = s.app
    private val pilot get() = s.pilot
    private val lifecycleScope get() = s.scope
    private var shiftedFrom: String? get() = s.sub.shiftedFrom; set(v) { s.sub.shiftedFrom = v }
    private val mtUrl get() = s.sub.mtUrl
    private val mtLang get() = s.sub.mtLang
    private var subBusy: Boolean get() = s.sub.busy; set(v) { s.sub.busy = v }
    private val pilotBusy get() = s.sub.pilotBusy
    private fun getString(id: Int) = s.str(id)
    private fun getString(id: Int, vararg a: Any) = s.str(id, *a)

    // ---- Online subtitle search, in the side panel ----

    /** The page shown: a language, or [PILOT]. */
    var subLang = ""; private set
    /** [subLang] of SubPilot's page. */
    val PILOT = "pilot"
    private var subResults: List<SubtitleResult>? = null
    private var subStatus: String? = null
    private var subJob: Job? = null

    /** The English page was opened to choose what [pickBaseFor] is translated from: a download there translates at once. */
    var pickBaseFor: String? = null

    /** Search results by our score, the most likely first; the show's confirmed family counts. */
    private fun scoreSubs(m: Item, rs: List<SubtitleResult>): List<SubScore.Scored> =
        SubScore.score(rs, part?.file, SubMatch.names(m, part?.file), pilot.showFamily(m))

    /** Nothing for this title, and nothing of another one is offered instead. */
    private fun noneFound(m: Item) = if (m.type == ItemType.Movie) R.string.sub_none_movie else R.string.sub_none_found

    fun openSubSearch(lang: String) {
        val m = item ?: return
        if (subBusy) return
        ui.panelAlt.value = false
        if (lang == PILOT) {
            subJob?.cancel()
            subLang = PILOT; subResults = null; subStatus = null
            ui.panel.value = "subsearch"
            buildSubPanel()
            ui.panelIndex.value = ui.firstSelectable()
            return
        }
        // A server that can't download (Jellyfin with no subtitle plugin, or a user not allowed): say so instead
        val issue = server.features.subtitleIssue
        subLang = lang; subResults = null
        subStatus = when (issue) {
            SubtitleIssue.NoProvider -> getString(R.string.sub_issue_no_provider)
            SubtitleIssue.NotAllowed -> getString(R.string.sub_issue_not_allowed)
            null -> getString(R.string.sub_searching)
        }
        ui.panel.value = "subsearch"
        buildSubPanel()
        ui.lastChip = -1
        // The subtitle on screen, else SubPilot
        val on = engine?.subtitleTrack?.takeIf { it != PlaybackEngine.NONE } != null
        ui.panelIndex.value = ui.panelItems.value.indexOfLast { on && it is PanelItem.Choice && it.selected }.takeIf { it >= 0 } ?: ui.firstSelectable()
        subJob?.cancel()
        if (issue != null) return
        subJob = lifecycleScope.launch {
            val r = attempt { server.searchSubtitles(m, lang) }.orEmpty()
            if (subLang != lang || ui.panel.value != "subsearch") return@launch
            subResults = r
            val shown = SubMatch.arrange(m, r, app.prefs.otherSubs)
            subStatus = when {
                shown.isEmpty() -> getString(noneFound(m))
                else -> null
            }
            // The rows already there (the player's own subtitles) keep their place; the highlight stays, but not on
            // the buttons at the bottom (they were first only while the list was empty)
            val at = ui.panelIndex.value
            buildSubPanel()
            val items = ui.panelItems.value
            ui.panelIndex.value = if (ui.selectable(at) && !items[at].isAction()) at
                else items.indices.firstOrNull { ui.selectable(it) && !items[it].isAction() } ?: ui.firstSelectable()
        }
    }

    /** For a translation on screen: the English it was made from, with our score of it. */
    private fun machineFrom(r: SubRow): String? {
        val m = item ?: return null
        if (r.src != R.string.src_device) return null
        val saved = pilot.savedMachine(m, mtLang) ?: return null
        val from = saved.from.ifEmpty { return saved.by }
        val pct = pilot.englishScore(m)?.takeIf { from == pilot.englishScoreName(m) }
        return getString(R.string.mt_option_from, from) + (pct?.let { " · " + getString(R.string.sub_fit, it) } ?: "") +
            (if (from == pilot.judgedName(m)) " · " + getString(R.string.judge_chosen) else "")
    }

    /** A subtitle the engine has: [src] says where it comes from (inside the file, a file on the server, this device). */
    private class SubRow(val id: Int, val name: String, val lang: String?, val src: Int, val signs: Boolean = false)

    private fun subRows(): List<SubRow> {
        val eng = engine ?: return emptyList()
        tracks.refresh()
        val names = ui.subTracks.value.toMap()
        val server = tracks.subPairs().associate { (s, e) -> e.id to s }
        // A synced copy on screen stands for the file it was made from
        val syncedFrom = eng.subtitleUrl(eng.subtitleTrack)?.takeIf { "/synced/" in it }?.let { shiftedFrom?.substringBefore('?') }
        return eng.subtitleTracks.mapNotNull { t ->
            val u = eng.subtitleUrl(t.id)
            val active = t.id == eng.subtitleTrack
            // Older synced copies of a file: the original is listed
            if (u != null && "/synced/" in u && !active) return@mapNotNull null
            if (!active && syncedFrom != null && u?.substringBefore('?') == syncedFrom) return@mapNotNull null
            val s = server[t.id]
            val name = names[t.id] ?: t.name
            when {
                u != null && u == mtUrl -> SubRow(t.id, name, mtLang, R.string.src_device)
                // The server's copy of the translation on screen
                s != null && !active && mtUrl != null && SubPilot.ours(s) != null &&
                    TrackMatcher.language(s.languageCode ?: s.language) == TrackMatcher.language(mtLang) -> null
                s != null -> SubRow(t.id, name, s.languageCode ?: s.language, if (s.external) R.string.src_server else R.string.src_inside, runner.signsOnly(s))
                u == null -> SubRow(t.id, name, t.info.language, R.string.src_inside, t.info.forced == true)
                active -> SubRow(t.id, name, null, R.string.src_server)
                else -> null // a file the server no longer has
            }
        }.sortedBy { it.signs }
    }

    /**
     * The subtitles window, one page per language of [Prefs.subLangs] (‹ ›): SubPilot and Off, the subtitle on
     * screen with ✓, the others the player has in that language (signs only last), machine translation and the
     * English it is made from, then what can be downloaded. Where it comes from is said on each row.
     */
    private fun buildSubPanel() {
        if (subLang == PILOT) { buildPilotPanel(); return }
        // Language in the title; ‹ › anywhere in the dialog changes it
        ui.panelTitle.value = getString(R.string.subs_download_title, SubLangs.name(subLang))
        val want = TrackMatcher.language(subLang)
        val langs = app.prefs.subLangs
        val known = langs.map { TrackMatcher.language(it) }
        val rows = subRows()
        val activeId = engine?.subtitleTrack ?: PlaybackEngine.NONE
        // The subtitle on screen: on its language's page; one in no listed language on the first page
        val active = rows.firstOrNull { it.id == activeId }?.takeIf { r ->
            val l = TrackMatcher.language(r.lang)
            l == want || (subLang == langs.first() && l !in known)
        }
        ui.panelItems.value = buildList {
            val m = item
            val forBase = pickBaseFor?.takeIf { want == "eng" }
            if (m != null && runner.subsMuted(m)) add(PanelItem.Note(getString(R.string.subs_muted_note)))
            else if (m != null && runner.mtOff(m)) add(PanelItem.Note(getString(R.string.mt_off_note)))
            if (forBase != null) add(PanelItem.Note(getString(R.string.mt_base_for, SubLangs.name(forBase))))
            // ---- Files: the name first, where it comes from as a tag ----
            if (active != null) add(PanelItem.Header(getString(R.string.subs_on_screen)))
            // The ✓ row again: subtitles off
            active?.let { add(PanelItem.Choice(it.name, true, if (it.signs) getString(R.string.signs_only) else machineFrom(it), tag = getString(it.src)) {
                selectSub(PlaybackEngine.NONE); s.closePanel() }) }
            val files = rows.filter { it.id != activeId && TrackMatcher.language(it.lang) == want }
            if (files.isNotEmpty()) add(PanelItem.Header(getString(R.string.subs_in_player)))
            files.forEach { r ->
                // English inside the file: "translate from this", as a download has
                val inside = m?.takeIf { want == "eng" && app.translator.supports(app.prefs.subLang) && !runner.mtOff(it) }
                    ?.let { tracks.subPairs().firstOrNull { (_, e) -> e.id == r.id }?.first }?.takeIf { t -> part?.let { pilot.canUseInside(it, t) } == true }
                add(PanelItem.Choice(r.name, false, if (r.signs) getString(R.string.signs_only) else null, tag = getString(r.src),
                    alt = inside?.let { getString(R.string.btn_translate_this) }, altRun = inside?.let { t -> { translateInside(t) } }) {
                    // Chosen by hand: a translation kept for this language no longer comes back on its own
                    if (m != null && r.src != R.string.src_device && !r.signs) pilot.dropMachine(m, subLang)
                    selectSub(r.id); s.closePanel()
                })
            }
            val base = m?.let { pilot.englishName(it) }.takeIf { want == "eng" }
            add(PanelItem.Header(getString(R.string.subs_results_for, SubLangs.name(subLang))))
            // Plex keeps one download per item: a new one replaces it
            part?.subtitles?.firstOrNull { it.external && it.temporary }?.let { add(PanelItem.Note(getString(R.string.sub_replaces, streamLabel(it)))) }
            subStatus?.let { add(PanelItem.Note(it)) }
            // Our score first (SubScore), the most likely on top; another title never shows (a count says so), another episode per the setting
            val scored = subResults?.let { rs -> m?.let { scoreSubs(it, rs) } }.orEmpty().associateBy { it.result }
            val shown = subResults?.let { rs -> if (m == null) rs.map { it to false } else SubMatch.arrange(m, scored.keys.toList(), app.prefs.otherSubs) }
            shown?.forEach { (r, other) ->
                val head = listOfNotNull(scored[r]?.let { getString(R.string.chip_name_fit, SubScore.percent(it.p)) },
                    if (r.hearingImpaired) "SDH" else null, if (other) getString(R.string.sub_other_title) else null,
                    if (base != null && r.name == base) getString(R.string.en_base) else null).joinToString(" · ")
                // English: "translate from this" too (SubPilot's language), the user's own choice of what it translates
                val alt = m?.takeIf { want == "eng" && server.features.subtitleSearch && app.translator.supports(app.prefs.subLang) && !runner.mtOff(it) }
                add(PanelItem.Choice(r.name, false, head, dim = other, tag = "↓",
                    alt = alt?.let { getString(R.string.btn_translate_this) },
                    altRun = alt?.let { { pickBaseFor = app.prefs.subLang; downloadSub(r) } }) { downloadSub(r) })
            }
            val hidden = (subResults?.size ?: 0) - (shown?.size ?: 0)
            if (hidden > 0 && shown?.isNotEmpty() == true) add(PanelItem.Note(getString(R.string.sub_hidden_other, hidden)))
            // ---- At the bottom: the other actions in one row (Off, translation, the English it comes from) ----
            add(PanelItem.Choice(getString(R.string.chip_off), activeId == PlaybackEngine.NONE, getString(R.string.subs_disable),
                icon = Ic.Off, action = true) {
                selectSub(PlaybackEngine.NONE); s.closePanel() })
            add(PanelItem.Note(getString(R.string.subs_legend)))
        }
    }

    /** SubPilot's page: what it will try for the subtitle language (its plan, by item and language). */
    private val plans = mutableMapOf<String, SubPilot.Plan>()
    private val planning = mutableSetOf<String>()

    /**
     * SubPilot's page (the first): its card (what is on screen, or what it will do or is doing), then what it
     * will try in its order, each with our name score and what the last run did with it. OK on one takes it
     * instead ([pickCand]).
     */
    private fun buildPilotPanel() {
        val lang = app.prefs.subLang
        val name = SubLangs.name(lang)
        ui.panelTitle.value = getString(R.string.pilot_page_title, name)
        val m = item
        val plan = m?.let { plans[planKey(it, lang)] }
        if (m != null && plan == null) loadPilotPlan(m, lang)
        val marks = plan?.cands.orEmpty().mapNotNull { c -> m?.let { pilot.mark(it, c.result) }?.let { c.result.id to it } }.toMap()
        val busy = pilotBusy
        ui.panelItems.value = buildList {
            add(pilotCard(plan, marks))
            if (m != null && runner.subsMuted(m)) add(PanelItem.Note(getString(R.string.subs_muted_note)))
            else if (m != null && runner.mtOff(m)) add(PanelItem.Note(getString(R.string.mt_off_note)))
            add(PanelItem.Header(getString(R.string.pilot_list)))
            if (plan == null) { add(PanelItem.Note(getString(R.string.sub_searching))); return@buildList }
            val anyHuman = plan.cands.any { it.human }
            // A kept translation (no run this session) was made from one of these
            val saved = m?.let { pilot.savedMachine(it, lang) }
            val humans = plan.cands.count { it.human }
            fun addReady() = plan.ready.forEachIndexed { k, e ->
                val on = saved?.from == e.name
                val status = getString(if (on) R.string.mark_chosen_mt else R.string.mark_ready)
                add(PanelItem.Choice(e.name, on, listOf(SubLangs.name("en"), status).joinToString(" · "), tag = "${humans + k + 1}") {
                    pickReady(e, lang)
                })
            }
            if (humans == 0) addReady()
            plan.cands.forEachIndexed { i, c ->
                val mk = marks[c.result.id] ?: saved?.takeIf { !c.human && it.from == c.result.name }
                    ?.let { if (it.checked) SubPilot.Mark.Chosen else SubPilot.Mark.ChosenUnchecked }
                val status = when (mk) {
                    SubPilot.Mark.Trying -> getString(R.string.mark_trying)
                    SubPilot.Mark.Refused -> getString(R.string.mark_refused)
                    SubPilot.Mark.BadTiming -> getString(R.string.mark_bad)
                    SubPilot.Mark.Unconfirmed -> getString(R.string.mark_unconfirmed)
                    SubPilot.Mark.Skipped -> getString(R.string.mark_skipped)
                    SubPilot.Mark.Chosen -> getString(if (c.human) R.string.mark_chosen else R.string.mark_chosen_mt)
                    SubPilot.Mark.ChosenUnchecked -> getString(if (c.human) R.string.mark_chosen_unchecked else R.string.mark_chosen_mt_unchecked)
                    null -> when {
                        m?.let { pilot.ran(it) } == true && !busy -> getString(R.string.mark_not_tried)
                        !c.human && anyHuman -> getString(R.string.mark_queue_en, name)
                        plan.number(i) == 1 && !busy -> getString(R.string.mark_first)
                        else -> getString(R.string.mark_queue)
                    }
                }
                val head = listOfNotNull(if (c.human) name else SubLangs.name("en"), c.pct?.let { getString(R.string.pct, it) }, status).joinToString(" · ")
                add(PanelItem.Choice(c.result.name, mk == SubPilot.Mark.Chosen || mk == SubPilot.Mark.ChosenUnchecked, head,
                    dim = mk == SubPilot.Mark.BadTiming || mk == SubPilot.Mark.Refused || mk == SubPilot.Mark.Skipped, tag = "${plan.number(i)}") { pickCand(c, lang) })
                if (i == humans - 1) addReady()
            }
            // Nothing to try (or the search failed): one short line, not an empty list
            if (plan.cands.isEmpty() && plan.ready.isEmpty()) add(PanelItem.Note(getString(m?.let { noneFound(it) } ?: R.string.sub_none_found)))
            if (m != null && !runner.mtOff(m)) part?.let { pilot.insideIssue(m, it) }?.let { add(PanelItem.Note(getString(when (it) {
                SubPilot.InsideIssue.Container -> R.string.inside_container
                SubPilot.InsideIssue.Image -> R.string.inside_image
                SubPilot.InsideIssue.Unreadable -> R.string.inside_unreadable
            }))) }
        }
    }

    /**
     * SubPilot's card: the subtitle it works with. Its state in small, the file's name, then a fact each: where it
     * came from, its language, its timing, its translation. While it works: the file it is on, and what it does.
     */
    private fun pilotCard(plan: SubPilot.Plan?, marks: Map<String, SubPilot.Mark>): PanelItem.Choice {
        val lang = app.prefs.subLang
        val name = SubLangs.name(lang)
        val m = item; val p = part
        fun card(head: String?, title: String, facts: List<PanelItem.Fact>, button: String?, tone: Int = 0, detail: String? = null) =
            PanelItem.Choice(title, false, detail, card = true, head = head, facts = facts, button = button, tone = tone) {
                if (button != null) pilotPress() }
        fun file(n: String) = "\u2068$n\u2069"
        val onScreen = getString(R.string.subs_on_screen)
        return when (val st = runner.pilotState()) {
            PilotState.Busy -> {
                val i = plan?.cands?.indexOfFirst { marks[it.result.id] == SubPilot.Mark.Trying }?.takeIf { it >= 0 }
                val c = i?.let { plan.cands[it] }
                val doing = PanelItem.Fact(if (ui.syncMt.value) Ic.Translate else Ic.Clock, PanelItem.Look.Working) { ui.syncStatus.value }
                val head = getString(R.string.pilot_card_busy)
                val base = m?.let { pilot.englishName(it) }
                // Reading the English inside the file comes before any download, when none is kept
                val reading = plan?.ready?.firstOrNull { it.inside != null }?.takeIf { base == null }
                when {
                    c != null -> card(getString(R.string.pilot_card_trying, plan.number(i)), file(c.result.name),
                        listOf(fromFact(SubPilot.From.Download, if (c.human) lang else "en"), doing), getString(R.string.btn_stop))
                    ui.syncMt.value && base != null && p != null -> card(head, file(base),
                        listOf(fromFact(pilot.englishFrom(m, p, base), "en"), doing), getString(R.string.btn_stop))
                    pilotBusy && reading != null -> card(head, file(reading.name),
                        listOf(fromFact(SubPilot.From.Inside, "en"), doing), getString(R.string.btn_stop))
                    else -> card(null, head, listOf(doing), getString(R.string.btn_stop))
                }
            }
            is PilotState.Missing -> {
                val saved = m?.let { pilot.savedMachine(it, lang) }?.takeIf { !runner.mtOff(m) }
                val fail = m?.let { runner.lastFail[it.id] }
                when {
                    st.inside != null -> card(getString(R.string.pilot_card_inside, name), file(trackName(st.inside)), trackFacts(st.inside, true), getString(R.string.btn_show))
                    saved != null -> card(getString(R.string.pilot_card_saved), file(saved.from.ifEmpty { saved.by }), machineFacts(saved, lang), getString(R.string.btn_show), if (timed(saved)) 0 else 1)
                    fail != null -> card(null, getString(R.string.pilot_card_failed), emptyList(), getString(R.string.btn_retry), 2, fail)
                    else -> card(null, getString(R.string.pilot_card_none, name), emptyList(), getString(R.string.btn_run))
                }
            }
            PilotState.Machine -> {
                val saved = m?.let { pilot.savedMachine(it, mtLang) }
                if (saved == null) card(null, onScreen, listOf(translatedFact(mtLang, app.translator.creditName(mtLang))), null)
                else card(onScreen, file(saved.from.ifEmpty { saved.by }), machineFacts(saved, mtLang), null, if (timed(saved)) 0 else 1)
            }
            is PilotState.Unchecked -> card(onScreen, file(trackName(st.track)), trackFacts(st.track, false), getString(R.string.btn_check_sync), 1)
            is PilotState.Good -> card(onScreen, file(trackName(st.track)), trackFacts(st.track, true), null)
        }
    }

    /** The release name alone where there is one: language and format are facts of their own. */
    private fun trackName(t: Track) = t.title?.takeIf { it.isNotBlank() } ?: streamLabel(t)

    /** Where the file came from and its own language, whatever it is translated into. */
    private fun fromFact(f: SubPilot.From, lang: String) = when (f) {
        SubPilot.From.Inside -> PanelItem.Fact(Ic.Film) { getString(R.string.fact_source, getString(R.string.src_inside), langName(lang)) }
        SubPilot.From.Side -> PanelItem.Fact(Ic.Server) { getString(R.string.fact_source, getString(R.string.src_server), langName(lang)) }
        SubPilot.From.Download -> PanelItem.Fact(Ic.Download) { getString(R.string.fact_source, getString(R.string.fact_download), langName(lang)) }
    }

    /** In the UI's language, to read as part of a phrase. */
    private fun langName(code: String) = java.util.Locale.forLanguageTag(code).displayLanguage.ifBlank { code }

    private fun translatedFact(lang: String, by: String) = PanelItem.Fact(Ic.Translate, PanelItem.Look.Good) { getString(R.string.fact_translated, langName(lang), "\u2068$by\u2069") }

    /** Null for one inside the file: made with it, so nothing was compared or synced. [shift]: how far it was moved; null: not at all. */
    private fun timingFact(from: SubPilot.From, checked: Boolean, shift: Long?) = when {
        from == SubPilot.From.Inside -> null
        !checked -> PanelItem.Fact(Ic.Clock, PanelItem.Look.Warn) { getString(R.string.fact_time_no) }
        shift != null -> PanelItem.Fact(Ic.Clock, PanelItem.Look.Good) { getString(R.string.fact_synced, "\u2066%+.1f\u2069".format(java.util.Locale.US, shift / 1000f)) }
        else -> PanelItem.Fact(Ic.Clock, PanelItem.Look.Good) { getString(R.string.fact_time_ok) }
    }

    /** The translation's times were checked against the film, not only taken as they are. */
    private fun timed(saved: SubPilot.Saved) = saved.checked && item?.let { pilot.englishName(it) == saved.from && pilot.englishUnverified(it) } != true

    private fun machineFacts(saved: SubPilot.Saved, lang: String): List<PanelItem.Fact> {
        val m = item; val p = part
        // Made on another device: how is not known here
        if (saved.from.isEmpty()) return listOf(fromFact(SubPilot.From.Side, lang), translatedFact(lang, saved.by))
        val from = if (m != null && p != null) pilot.englishFrom(m, p, saved.from) else SubPilot.From.Download
        val shift = m?.takeIf { pilot.englishName(it) == saved.from }?.let { pilot.englishShift(it) }
        return listOfNotNull(fromFact(from, "en"), timingFact(from, timed(saved), shift), translatedFact(lang, saved.by))
    }

    /** A subtitle shown as it is, not translated. */
    private fun trackFacts(t: Track, checked: Boolean): List<PanelItem.Fact> {
        SubPilot.ours(t)?.let { by -> return listOf(fromFact(SubPilot.From.Side, app.prefs.subLang), translatedFact(app.prefs.subLang, by)) }
        val from = if (!t.external) SubPilot.From.Inside else if (t.temporary) SubPilot.From.Download else SubPilot.From.Side
        val shift = ui.syncBreaks.value?.map { it.second }?.sorted()?.let { it[it.size / 2] }
        return listOfNotNull(fromFact(from, app.prefs.subLang), timingFact(from, checked, shift),
            PanelItem.Fact(Ic.Translate, PanelItem.Look.Off) { getString(R.string.fact_not_translated) })
    }

    /** Another English kept, or the one inside the file not readable: another plan. */
    private fun planKey(m: Item, lang: String) = "${m.id}-$lang-${pilot.englishName(m)}" +
        if (part?.let { pilot.insideIssue(m, it) } == SubPilot.InsideIssue.Unreadable) "-unreadable" else ""

    /** The user chose [c] from SubPilot's list: a human one goes on screen and is synced, English is translated. */
    private fun pickCand(c: SubPilot.Cand, lang: String) {
        if (subBusy) return
        pickBaseFor = if (c.human) null else lang
        downloadSub(c.result, lang = if (c.human) lang else "en", picked = true)
    }

    /** The user chose [e] from SubPilot's list: English that needs no download. */
    private fun pickReady(e: SubPilot.Ready, lang: String) {
        val m = item ?: return
        if (subBusy) return
        // Translated from it already: that one is shown
        val done = pilot.savedMachine(m, lang)?.from == e.name
        if (!done) {
            e.inside?.let { translateInside(it); return }
            pilot.dropMachine(m, lang)
            pilot.pickKept(m)
        }
        s.closePanel()
        pilot.pickMachine(m, lang)
        runner.runPilot(lang, human = false, quiet = false)
    }

    /** The user chose [t], English inside the file, to translate from. */
    private fun translateInside(t: Track) {
        val m = item ?: return; val p = part ?: return
        if (subBusy) return
        val lang = app.prefs.subLang
        val prev = sync.syncJob
        sync.stopSync()
        s.closePanel()
        // It may read the whole file: the sync job, so the card's button, a new choice or another episode stops it
        sync.syncJob = lifecycleScope.launch {
            prev?.join() // a stopped SubPilot puts the server back first
            sync.clearSyncRing(); sync.syncStep(0.05f)
            val ok = pilot.useInside(m, p, t)
            if (item?.id != m.id || engine == null) return@launch
            if (!ok) { runner.fail(getString(R.string.inside_unreadable)); return@launch }
            pilot.pickMachine(m, lang)
            // Posted: this job counts as busy until it ends
            s.post { if (item?.id == m.id && sync.syncJob?.isActive != true) runner.runPilot(lang, human = false, quiet = false) }
        }
    }

    /** Looks up [SubPilot.plan] once per item and language (searches, no download), then redraws the window. */
    private fun loadPilotPlan(m: Item, lang: String) {
        val p = part ?: return
        val key = planKey(m, lang)
        if (!planning.add(key)) return
        lifecycleScope.launch {
            plans[key] = attempt { pilot.plan(m, p, lang, mt = !runner.mtOff(m)) } ?: SubPilot.Plan(emptyList(), emptyList(), 0, 0)
            planning.remove(key)
            if (item?.id == m.id) refreshSubPanel()
        }
    }

    /** A try's mark changed: SubPilot's page, if shown, follows it. */
    fun onPilotMark() { if (subLang == PILOT) refreshSubPanel() }

    /** Redraws the subtitle window if it is open, keeping the focused row. */
    fun refreshSubPanel() {
        if (ui.panel.value != "subsearch") return
        val at = ui.panelIndex.value
        buildSubPanel()
        ui.panelIndex.value = if (ui.selectable(at)) at else ui.firstSelectable()
    }

    /** The window on its first page. */
    fun open() {
        pickBaseFor = null
        openSubSearch(subPages().first())
    }

    /** The window's pages (‹ ›): SubPilot's (where search exists), then one per subtitle language, chosen by hand. */
    fun subPages() = (if (server.features.subtitleSearch) listOf(PILOT) else emptyList()) + app.prefs.subLangs

    private fun pilotPress() {
        val st = runner.pilotState()
        s.closePanel()
        val m = item ?: return
        val lang = app.prefs.subLang
        when (st) {
            // A second press stops the work; the server is put back as it ends
            // No words on the film: the ring going away says it
            PilotState.Busy -> if (sync.syncJob?.isActive == true) sync.stopSync()
            is PilotState.Missing -> when {
                st.inside != null -> tracks.subPairs().firstOrNull { it.first.id == st.inside.id }?.let {
                    engine?.selectSubtitle(it.second.id); tracks.refresh()
                } ?: runner.runPilot(lang, human = true, quiet = false, force = true)
                else -> pilot.savedMachine(m, lang)?.takeIf { !runner.mtOff(m) }?.let { runner.showKept(m, it, lang) }
                    ?: runner.runPilot(lang, human = true, quiet = false, force = true)
            }
            // Checked against the film; one that does not fit the file's own subtitle is replaced
            is PilotState.Unchecked -> sync.smartSync(st.url) { ok ->
                if (!ok && sync.syncRefs().isNotEmpty()) s.post { runner.runPilot(lang, human = true, quiet = false, force = true, wrong = true) }
            }
            // These cards have no button (pilotCard); the upgrade search runs on its own for old translations
            PilotState.Machine, is PilotState.Good -> {}
        }
    }

    fun selectSub(id: Int) {
        val eng = engine ?: return
        sync.stopSync() // its offsets belong to the subtitle on screen now
        ui.syncBreaks.value = null; shiftedFrom = null
        eng.selectSubtitle(id)
        ui.subId.value = id
        val p = part ?: return
        if (!server.features.rememberTracks) return
        // The server holds what is watched, even when that deletes a download on it
        // (Plex keeps one only while selected); a translation is not on the server, so nothing changes for it
        val s = if (id == PlaybackEngine.NONE) null
            else tracks.subPairs().firstOrNull { it.second.id == id }?.first ?: return
        if (s?.selected == true) return
        val m = item ?: return
        lifecycleScope.launch {
            attempt { server.rememberSubtitle(p, s) }
            // A download it deleted is gone from the lists too
            attempt { server.item(m.id) }?.let { fresh -> if (item?.id == m.id) { item = fresh; part = fresh.version } }
        }
    }

    fun stepSubLang(d: Int) {
        pickBaseFor = null
        val all = subPages()
        val i = all.indexOf(subLang).coerceAtLeast(0)
        openSubSearch(all[(i + d + all.size) % all.size])
    }

    /** Saves the subtitle on the server, adds it to the engine and selects it. */
    /** [quiet]: the automatic download; no dialog to update. [picked]: from SubPilot's list, whose marks follow it. */
    private fun downloadSub(r: SubtitleResult, quiet: Boolean = false, lang: String = subLang, picked: Boolean = false) {
        val m = item ?: return
        if (subBusy) return
        subBusy = true
        val prev = sync.syncJob
        sync.stopSync(); ui.syncBreaks.value = null; shiftedFrom = null
        if (!quiet) { subStatus = getString(R.string.sub_downloading); buildSubPanel() }
        if (picked) pilot.markPicked(m, r, SubPilot.Mark.Trying)
        lifecycleScope.launch {
            // A stopped SubPilot puts the server back first; after that the download is ours
            prev?.join()
            val t = attempt { server.downloadSubtitle(m, r) }
            subBusy = false
            val eng = engine
            if (t == null || eng == null || item?.id != m.id) {
                if (picked) {
                    pickBaseFor = null
                    pilot.markPicked(m, r, SubPilot.Mark.Refused)
                    if (item?.id == m.id) { runner.fail(getString(R.string.pilot_refused, "\u2068${r.name}\u2069")); refreshSubPanel() }
                    return@launch
                }
                if (!quiet && ui.panel.value == "subsearch") { subStatus = getString(R.string.sub_failed); buildSubPanel() }
                return@launch
            }
            // Fresh tracks, so the panel's names line up with the engine again
            attempt { server.item(m.id) }?.let { fresh -> if (item?.id == m.id) { item = fresh; part = fresh.version } }
            // The server deletes the subtitle this one replaces: keep only files it still has
            val keep = part?.subtitles.orEmpty().filter { it.external }.mapNotNull { server.subtitleUrl(it) }.toSet()
            val url = server.subtitleUrl(t)
            url?.let { eng.addSubtitle(it, select = true, codec = t.codec, keep = keep + it) }
            if (!quiet && ui.panel.value == "subsearch") s.closePanel()
            tracks.refresh()
            // Picked by hand: a translation kept for this language no longer comes back on its own
            if (!quiet) pilot.dropMachine(m, lang)
            // English picked by hand: what translations are made from from now on (the user's fix for a wrong pick)
            val target = pickBaseFor.also { pickBaseFor = null }
            if (!quiet && TrackMatcher.language(lang) == "eng") {
                val text = url?.let { withContext(Dispatchers.IO) { SubPilot.readUrl(it) } }
                val v = part
                if (text != null && v != null && RefSync.cueTimes(text).size >= 20) {
                    // Not usable as a base: the red ring; the reason is on SubPilot's card
                    if (!pilot.useEnglish(m, v, r.name, text)) {
                        if (picked) pilot.markPicked(m, r, SubPilot.Mark.BadTiming)
                        runner.fail(getString(R.string.en_base_bad, r.name))
                    } else if (target != null && item?.id == m.id) { pilot.pickMachine(m, target); runner.runPilot(target, human = false, quiet = false); return@launch }
                } else if (target != null && item?.id == m.id) {
                    // Not read, or only a few lines
                    if (picked) pilot.markPicked(m, r, if (text == null) SubPilot.Mark.Refused else SubPilot.Mark.BadTiming)
                    runner.fail(if (text == null) getString(R.string.sub_failed) else getString(R.string.en_base_bad, r.name))
                }
            }
            if (picked && target == null) pilot.markPicked(m, r, SubPilot.Mark.ChosenUnchecked)
            // Setting: check the new file against the built-in subtitle; it is synced only if it is off
            // Smart sync: the new file is checked and synced if it is off
            if (url != null && app.prefs.smartSync && eng.canDelaySubtitles) sync.smartSync(url) { ok ->
                if (ok && picked && target == null) pilot.markPicked(m, r, SubPilot.Mark.Chosen)
            }
        }
    }
}
