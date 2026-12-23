package app.bingepilot.player

import app.bingepilot.BuildConfig
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.MediaServer
import app.bingepilot.core.MediaVersion
import app.bingepilot.core.RefSync
import app.bingepilot.core.SubMatch
import app.bingepilot.core.SubText
import app.bingepilot.core.Track
import app.bingepilot.core.TrackMatcher
import app.bingepilot.data.SubLangs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * SubPilot's runs in the player: at the start (a subtitle inside the file, a kept translation, else a search),
 * on the user's press, and the next episode's preparation near the end. What a run ends with goes on
 * screen here (a checked human subtitle, a preview while it is checked, a translation).
 */
class PilotRunner(private val s: PlayerSession, private val tracks: PlayerTracks, private val sync: SubSync) {
    // The player's state, by the names the code below has always used
    private var item: Item? get() = s.item; set(v) { s.item = v }
    private var part: MediaVersion? get() = s.part; set(v) { s.part = v }
    private val engine get() = s.engine
    private val server: MediaServer get() = s.server
    private val ui get() = s.ui
    private val app get() = s.app
    private val pilot get() = s.pilot
    private val lifecycleScope get() = s.scope
    private val cacheDir get() = s.ctx.cacheDir
    private var shiftedFrom: String? get() = s.sub.shiftedFrom; set(v) { s.sub.shiftedFrom = v }
    private var mtUrl: String? get() = s.sub.mtUrl; set(v) { s.sub.mtUrl = v }
    private var mtLang: String get() = s.sub.mtLang; set(v) { s.sub.mtLang = v }
    private val subBusy get() = s.sub.busy
    private var pilotBusy: Boolean get() = s.sub.pilotBusy; set(v) { s.sub.pilotBusy = v }
    private val checkedSubs get() = s.sub.checked
    private fun getString(id: Int) = s.str(id)
    private fun getString(id: Int, vararg a: Any) = s.str(id, *a)
    private fun runOnUiThread(r: () -> Unit) = s.runOnUi(r)

    private var autoEnTried: String? = null

    /** Turned off for [m]'s show or season in its menu. */
    fun subsMuted(m: Item) = m.type == ItemType.Episode && (app.prefs.subsOff(m.showId) || app.prefs.subsOff(m.parentId))

    /** No automatic translation for this item's library, show or season (menu, Settings). The menu's
     *  "Machine translation" still translates: the user asked for it. */
    fun mtOff(m: Item) = app.prefs.mtOff(m.libraryId) ||
        (m.type == ItemType.Episode && (app.prefs.mtOff(m.showId) || app.prefs.mtOff(m.parentId)))

    /**
     * Smart sync ([app.bingepilot.data.Prefs.smartSync]) at the start: a subtitle file on screen is synced to
     * the text subtitle inside the video, else to the recommended English one.
     * Nothing is saved on the server; the English choice is kept on the device, so next time costs no download.
     */
    fun smartSyncStart() {
        val m = item ?: return
        if (autoEnTried == m.id) return
        autoEnTried = m.id
        lifecycleScope.launch {
            delay(3000) // the engine loads its subtitle file first
            // A download running (automatic download) syncs when it ends
            if (item?.id != m.id || subBusy || pilotBusy || waitingPrep == m.id || engine?.canDelaySubtitles != true) return@launch
            val url = sync.currentSubUrl() ?: return@launch
            sync.restoreManualDelay() // last time's fine tuning for this subtitle file
            // A machine translation has its English's times: checked already, or nothing to check it by
            if (url == mtUrl) return@launch
            if (app.prefs.smartSync) sync.smartSync(url)
        }
    }

    private var autoSubTried: String? = null

    /**
     * Setting "automatic subtitles": no subtitle in the subtitle language -> the autopilot (a human one that
     * fits the film, else a translation). One prepared ahead (next episode) shows at once; an older
     * translation first looks for a human subtitle again (upgrade).
     */
    fun autoDownloadSub(p: MediaVersion) {
        val m = item ?: return
        // Another item now: a preparation joined for the one before is let go (it goes on for that item)
        if (waitingPrep != null && waitingPrep != m.id) { waitingPrep = null; adoptJob?.cancel(); adoptStep = null; adoptLive = null; pilotBusy = false }
        if (!app.prefs.autoDownloadSub || !server.features.subtitleSearch || autoSubTried == m.id) return
        autoSubTried = m.id
        if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "auto ${m.id}: prep ${prefetched == m.id && prefetchJob?.isActive == true}")
        val lang = app.prefs.subLang
        // A subtitle inside the file in this language (aiSubPilot embeds its own) beats a kept translation,
        // which is dropped; it is selected if nothing in the language is on
        insideSub(p, lang)?.let { t ->
            pilot.dropMachine(m, lang)
            if (pilotState() is PilotState.Missing) tracks.subPairs().firstOrNull { it.first.id == t.id }?.let { engine?.selectSubtitle(it.second.id); tracks.refresh() }
            return
        }
        // This item's preparation (from the previous episode) may still run: the run here joins it, with its ring
        // and its lines on screen from where the user is, as it goes on. Read before it ended, its tries on the server looked like "already has
        // one" and SubPilot never ran (an anime episode); stopped, its work was lost, and stopping took a minute.
        val pending = prefetchJob?.takeIf { it.isActive && prefetched == m.id }
        if (pending == null) { autoAfterPrep(m, p, lang, reload = false); return }
        // Busy meanwhile: the window shows SubPilot working, and no smart sync starts (a sync running made
        // the run below skip itself, E20)
        waitingPrep = m.id
        pilotBusy = true
        sync.clearSyncRing(); sync.syncStep(0.02f)
        adoptStep = pilotStep(lang)
        adoptLive = live(m, lang)
        adoptJob = lifecycleScope.launch {
            try {
                pending.join()
                if (item?.id != m.id) return@launch
                val fresh = attempt { server.item(m.id) }?.version ?: return@launch
                if (item?.id != m.id || waitingPrep != m.id) return@launch
                waitingPrep = null; adoptStep = null; adoptLive = null; pilotBusy = false
                autoAfterPrep(m, fresh, lang, reload = true)
            } finally {
                if (waitingPrep == m.id) {
                    waitingPrep = null; adoptStep = null; adoptLive = null; pilotBusy = false
                    if (item?.id == m.id) sync.clearSyncRing()
                }
            }
        }
    }

    /**
     * Everything that may put a subtitle on screen for this item stops: the SubPilot run (with the translation it
     * makes), this item's preparation and the run joined to it. Its translation is no longer "ours" on screen.
     */
    fun stopAll() {
        sync.stopSync()
        adoptJob?.cancel(); waitingPrep = null; adoptStep = null; adoptLive = null
        if (prefetched == item?.id) { prefetchJob?.cancel(); prefetched = null }
        pilotBusy = false
        previewUrl = null; liveUrl = null; mtUrl = null; shiftedFrom = null
        ui.syncBreaks.value = null; ui.syncMt.value = false
        sync.clearSyncRing()
    }

    /** The prepared episode's run, joined when that episode starts while it runs: its stages and lines go here. */
    @Volatile private var adoptStep: SubPilot.Step? = null
    @Volatile private var adoptLive: SubPilot.Live? = null
    private var adoptJob: Job? = null

    /** The item whose automatic subtitles wait for its preparation to stop. */
    private var waitingPrep: String? = null

    /** The rest of [autoDownloadSub], on the server's subtitles once no preparation runs; [reload]: they changed. */
    private fun autoAfterPrep(m: Item, p: MediaVersion, lang: String, reload: Boolean) {
        if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "auto ${m.id}: saved ${pilot.savedMachine(m, lang) != null}, subs ${p.subtitles.map { it.languageCode }}")
        val want = TrackMatcher.language(lang)
        // A translation kept for this item was chosen over a download on the server: it shows at once.
        // An old one still looks for a human subtitle (upgrade), which replaces it only if one fits.
        pilot.savedMachine(m, lang)?.takeIf { !mtOff(m) }?.let { saved ->
            showMachine(saved.outcome(), lang)
            // Not over a translation the user chose by hand
            if (System.currentTimeMillis() - saved.at >= 6 * 3_600_000L && !pilot.machinePicked(m, lang)) runPilot(lang, human = true, quiet = true, upgrade = true)
            return
        }
        // A download of another show or episode (its name says so) is no subtitle in this language
        if (p.subtitles.any { TrackMatcher.language(it.languageCode ?: it.language) == want && !otherTitle(m, it) }) {
            // The preparation found a human subtitle and left it selected on the server: show that one
            if (reload) { reloadServerSubtitle(); sync.clearSyncRing() }
            return
        }
        autoDownloadNow(m, lang)
    }

    /** A downloaded subtitle whose release name belongs to another show or episode ([SubMatch]). */
    fun otherTitle(m: Item, t: Track, file: String? = part?.file): Boolean {
        if (!t.temporary) return false
        val names = SubMatch.names(m, file)
        return listOfNotNull(t.title, t.label).any { n -> SubMatch.fit(n, names) == SubMatch.Fit.Other }
    }

    private fun autoDownloadNow(m: Item, lang: String) {
        val saved = pilot.savedMachine(m, lang)?.takeIf { !mtOff(m) }
        if (saved != null && System.currentTimeMillis() - saved.at < 6 * 3_600_000L) { showMachine(saved.outcome(), lang); return }
        runPilot(lang, human = true, quiet = true)
    }

    /** A subtitle inside the file in [lang], not signs only (aiSubPilot embeds its own as one). */
    private fun insideSub(p: MediaVersion, lang: String): Track? = TrackMatcher.language(lang).let { want ->
        p.subtitles.firstOrNull { !it.external && !signsOnly(it) && TrackMatcher.language(it.languageCode ?: it.language) == want }
    }

    /** Forced, or named as signs/songs only: not a subtitle to watch by. */
    fun signsOnly(t: Track) = t.forced || listOfNotNull(t.title, t.label).any { SIGNS.containsMatchIn(it) }

    internal fun pilotState(): PilotState {
        if (subBusy || pilotBusy || sync.syncJob?.isActive == true) return PilotState.Busy
        val m = item; val p = part; val eng = engine
        if (m == null || p == null || eng == null) return PilotState.Missing(null)
        val lang = app.prefs.subLang
        val want = TrackMatcher.language(lang)
        val id = eng.subtitleTrack
        val url = if (id == PlaybackEngine.NONE) null else eng.subtitleUrl(id)
        if (url != null && url == mtUrl) return PilotState.Machine
        val t = if (id == PlaybackEngine.NONE) null else tracks.subPairs().firstOrNull { it.second.id == id }?.first
        if (t == null || TrackMatcher.language(t.languageCode ?: t.language) != want || otherTitle(m, t)) return PilotState.Missing(insideSub(p, lang))
        if (!t.external) return PilotState.Good(t)
        val file = server.subtitleUrl(t) ?: return PilotState.Good(t)
        return if (file.substringBefore('?') in checkedSubs || url?.let { "/synced/" in it } == true) PilotState.Good(t)
            else PilotState.Unchecked(file, t)
    }

    /** The engine's subtitle file was deleted on the server: put back the one the server has selected now. */
    fun reloadServerSubtitle() {
        val m = item ?: return
        sync.stopSync()
        lifecycleScope.launch {
            val fresh = attempt { server.item(m.id) } ?: return@launch
            val eng = engine ?: return@launch
            if (item?.id != m.id) return@launch
            item = fresh; part = fresh.version
            val subs = part?.subtitles.orEmpty().filter { it.external }
            val keep = subs.mapNotNull { server.subtitleUrl(it) }.toSet() + listOfNotNull(mtUrl)
            if (mtUrl != null && eng.selectedSubtitleUrl == mtUrl) return@launch // the translation stays on
            val cur = subs.firstOrNull { it.selected } ?: subs.lastOrNull() ?: return@launch
            server.subtitleUrl(cur)?.let { eng.addSubtitle(it, select = true, codec = cur.codec, keep = keep) }
        }
    }

    /** The last run's failure, by item: the card says it until the next run. */
    val lastFail = mutableMapOf<String, String>()

    /** The ring for the autopilot's stages; violet from the translation on. */
    private fun pilotStep(lang: String): SubPilot.Step {
        var last: SubPilot.Stage? = null
        return SubPilot.Step { s, f, i, n -> runOnUiThread {
            if (s == SubPilot.Stage.Model || s == SubPilot.Stage.Translate) ui.syncMt.value = true
            ui.syncStatus.value = when (s) {
                SubPilot.Stage.Reference -> getString(R.string.pilot_ref)
                SubPilot.Stage.English -> getString(R.string.pilot_english, i, n)
                SubPilot.Stage.Judge -> getString(R.string.pilot_judge)
                SubPilot.Stage.Human -> getString(R.string.pilot_human, SubLangs.name(lang), i, n)
                SubPilot.Stage.Model -> getString(R.string.mt_model_get) + if (f > 0) " ${(f * 100).toInt()}%" else ""
                SubPilot.Stage.Translate -> getString(R.string.mt_running, (f * 100).toInt())
                SubPilot.Stage.Restore -> getString(R.string.sync_en_restoring)
            }
            when (s) {
                // The model's own work: its download, then lines translated of all lines (it may go back)
                SubPilot.Stage.Model, SubPilot.Stage.Translate -> sync.syncSet(f)
                SubPilot.Stage.Reference -> sync.syncStep(0.05f)
                SubPilot.Stage.English -> sync.syncStep(0.1f + 0.15f * f)
                SubPilot.Stage.Judge -> sync.syncStep(0.27f)
                SubPilot.Stage.Human -> sync.syncStep(0.3f + 0.2f * f)
                SubPilot.Stage.Restore -> sync.syncStep(0.97f)
            }
            // The card says which file is worked on: another stage, maybe another file
            if (s != last) { last = s; refreshWindow() }
        } }
    }

    private fun refreshWindow() = s.refreshSubs()

    /**
     * The autopilot on the playing item in [lang]; [human] false: translation only (the menu's choice).
     * [force]: search even where the show's record says to skip. [upgrade]: a translation is on screen and
     * only a human subtitle should replace it. [wrong]: the download on the server did not fit the file's
     * subtitle (another title's is found here).
     */
    fun runPilot(lang: String, human: Boolean, quiet: Boolean, force: Boolean = false, upgrade: Boolean = false,
                         wrong: Boolean = false) {
        val m = item ?: return; val p = part ?: return
        // A wrong download is not put back on the server, and leaves the screen with no better one
        val bad = p.subtitles.firstOrNull { it.selected && it.temporary }?.takeIf { wrong || otherTitle(m, it) }
        val badUrl = bad?.let { server.subtitleUrl(it) }
        // A run stopped (another episode started) still counts as busy until it put the server back: not a run
        // to give way to; this one waits for it below. Taken as busy, the next episode got none
        // Nor while this item's preparation is joined (it is the run here): two chains on one item undo each other
        if (subBusy || quiet && (sync.syncJob?.isActive == true || waitingPrep == m.id)) {
            if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "autopilot skipped: sub $subBusy pilot $pilotBusy sync ${sync.syncJob?.isActive}")
            return
        }
        // Automatic runs never interrupt; the user's choice replaces what runs
        // A subtitle in another language (the file's English) goes off while SubPilot works, unless the
        // setting wants English until the translation is ready; back if nothing comes
        val hidden = engine?.takeIf { !upgrade && !app.prefs.mtShowEnglish && (!human || !mtOff(m)) && app.translator.supports(lang) }
            ?.subtitleTrack?.takeIf { it != PlaybackEngine.NONE && pilotState() is PilotState.Missing }
        val prev = sync.syncJob
        sync.stopSync()
        // Kept as the server's track too: a side file added meanwhile may move the engine's numbers
        val hiddenTrack = hidden?.let { h -> tracks.subPairs().firstOrNull { it.second.id == h }?.first }
        if (hidden != null) { engine?.selectSubtitle(PlaybackEngine.NONE); tracks.refresh() }
        pilotBusy = true
        lastFail.remove(m.id)
        sync.syncJob = lifecycleScope.launch {
            // The one stopped puts the server back first: two chains on one item undo each other. Stopped while
            // waiting, this run never reaches the finally below that clears the flag: every automatic run after
            // it would be skipped until the player is left
            try { prev?.join() } catch (e: kotlinx.coroutines.CancellationException) { pilotBusy = false; throw e }
            pilotBusy = true // the one stopped cleared it as it ended
            sync.clearSyncRing(); sync.syncStep(0.02f)
            val started = System.currentTimeMillis()
            // A translation is shown as soon as it is ready; putting the server back can take a while
            var shown = false
            // A subtitle the outcome put on screen: the one hidden at the start must not come back over it
            var applied = false
            val steps = pilotStep(lang)
            val step = SubPilot.Step { s, f, i, n -> if (!shown) steps.on(s, f, i, n) }
            previewUrl = null; liveUrl = null
            // Whatever ends the run (no human one, an error, stopped): a preview still on screen goes
            try {
                val out = try {
                    pilot.run(m, p, lang, step, human = human, force = force, mt = !human || !mtOff(m),
                        // Shown while it is checked; the ring stays on until the outcome.
                        // Not over a translation being upgraded: it stays until something better is sure
                        preview = if (upgrade) null else { h: SubPilot.Outcome.Human -> if (item?.id == m.id && engine != null) showPreview(h) },
                        wrong = bad != null,
                        // Shown while it is made, from where the viewer is; not over a translation being upgraded
                        live = if (upgrade) null else live(m, lang),
                        ready = { o ->
                            if (o is SubPilot.Outcome.Machine && !upgrade && item?.id == m.id && engine != null) { showMachine(o, lang); shown = true }
                        })
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("BingePilot", "subtitle autopilot failed: $e"); null
                } finally {
                    pilotBusy = false
                }
                if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "autopilot $lang: ${out?.javaClass?.simpleName} in ${System.currentTimeMillis() - started}ms")
                attempt { server.item(m.id) }?.let { fresh -> if (item?.id == m.id) { item = fresh; part = fresh.version } }
                if (item?.id != m.id || engine == null || shown) return@launch
                // No human one: the translation on screen stays
                if (upgrade && (out is SubPilot.Outcome.Machine || out == SubPilot.Outcome.NoHuman) && mtUrl != null && engine?.selectedSubtitleUrl == mtUrl) {
                    sync.clearSyncRing(); return@launch
                }
                applied = applyOutcome(lang, out, quiet)
            } finally {
                // The run is over: the screen shows what the server holds, not a preview or a wrong download
                val onScreen = engine?.selectedSubtitleUrl
                // A translation stopped half way is not kept: the same as a preview; its lines go, and the
                // subtitle taken off at the start comes back if the server has none chosen
                val half = liveUrl
                if (half != null && !shown) {
                    engine?.liveSubtitle(half, emptyList())
                    if (mtUrl == half) { mtUrl = null; ui.syncMt.value = false }
                }
                if (item?.id == m.id && onScreen != null && (onScreen == previewUrl || onScreen == badUrl || onScreen == liveUrl)) showServerChoice(m, hiddenTrack)
                // Nothing came instead of the subtitle taken off at the start: it is back. Not after an outcome was
                // put on: the engine is loading it then, and "nothing selected" only means its list is not back yet
                // (on Jellyfin the English came back over the new Hebrew, then off, as the list was empty)
                else if (item?.id == m.id && hidden != null && !shown && !applied && engine?.subtitleTrack == PlaybackEngine.NONE) {
                    engine?.selectSubtitle(hidden); tracks.refresh()
                }
                previewUrl = null; liveUrl = null
                // The window, if open, shows the run's end on its card (posted: this job is still running here), and
                // again once the engine has switched to the new file (it selects a side file when it appears)
                s.post { s.refreshSubs() }
                s.postDelayed(1500) { s.refreshSubs() }
                s.postDelayed(4000) { s.refreshSubs() }
            }
        }
    }

    /** The human subtitle shown while the chain checks it (a local copy), until the outcome. */
    private var previewUrl: String? = null

    /** The server's selection on screen (after a run: it was put back, or it has none). */
    private fun showServerChoice(m: Item, back: Track? = null) {
        lifecycleScope.launch {
            val fresh = attempt { server.item(m.id) }
            val eng = engine ?: return@launch
            if (item?.id != m.id) return@launch
            fresh?.let { item = it; part = it.version }
            val subs = part?.subtitles.orEmpty()
            val chosen = subs.firstOrNull { it.selected }
            val keep = subs.filter { it.external }.mapNotNull { server.subtitleUrl(it) }.toSet()
            when {
                chosen == null -> eng.selectSubtitle(back?.let { b -> tracks.subPairs().firstOrNull { it.first.id == b.id }?.second?.id } ?: PlaybackEngine.NONE)
                chosen.external -> server.subtitleUrl(chosen)?.let { eng.addSubtitle(it, select = true, codec = chosen.codec, keep = keep) }
                    ?: eng.selectSubtitle(PlaybackEngine.NONE)
                else -> tracks.subPairs().firstOrNull { it.first.id == chosen.id }?.let { eng.selectSubtitle(it.second.id) }
                    ?: eng.selectSubtitle(PlaybackEngine.NONE)
            }
            tracks.refresh()
        }
    }

    /** A run that ended with nothing: the message, kept for SubPilot's card until the next run. */
    fun fail(msg: String) {
        item?.id?.let { lastFail[it] = msg }
        sync.syncNotice(msg, failed = true)
    }

    /** True when a subtitle was put on screen. */
    private fun applyOutcome(lang: String, out: SubPilot.Outcome?, quiet: Boolean): Boolean {
        val eng = engine ?: return false
        when (out) {
            is SubPilot.Outcome.Human -> {
                ui.syncMt.value = false
                val url = server.subtitleUrl(out.track) ?: return false
                // Only files the server still has (the tries replaced each other)
                val keep = part?.subtitles.orEmpty().filter { it.external }.mapNotNull { server.subtitleUrl(it) }.toSet()
                mtUrl = null; shiftedFrom = null; ui.syncBreaks.value = null
                eng.addSubtitle(url, select = true, codec = out.track.codec, keep = keep + url)
                tracks.refresh()
                val offs = out.offsets
                if (out.checked) checkedSubs += url.substringBefore('?')
                if (offs != null && !RefSync.inSync(offs)) sync.applySections(eng, out.cues, offs, out.text, url)
                if (out.checked) sync.syncNotice(getString(R.string.pilot_human_ok, out.name))
                else sync.syncNotice(out.name, warn = true)
                // Nothing confirmed it: smart sync tries English, after this job
                if (!out.checked && app.prefs.smartSync && eng.canDelaySubtitles) s.post { sync.smartSync(url) }
                return true
            }
            is SubPilot.Outcome.Machine -> { showMachine(out, lang); return true }
            SubPilot.Outcome.NoHuman -> if (quiet) sync.clearSyncRing()
                else fail(getString(if (item?.let { mtOff(it) } == true) R.string.pilot_none_mt_off else R.string.pilot_none))
            SubPilot.Outcome.NoEnglish -> fail(getString(R.string.mt_no_source))
            is SubPilot.Outcome.Refused -> fail(getString(R.string.pilot_refused, "\u2068${out.name}\u2069"))
            null -> fail(getString(R.string.mt_error))
        }
        return false
    }

    /**
     * A human subtitle still being checked, from a local copy (the next tries replace it on the server).
     * The ring keeps running: the chain's outcome replaces it.
     */
    private fun showPreview(h: SubPilot.Outcome.Human) {
        val eng = engine ?: return
        val ext = when (h.track.codec?.lowercase()) { "ass", "ssa" -> h.track.codec!!.lowercase(); else -> "srt" }
        val dir = java.io.File(cacheDir, "preview").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val f = java.io.File(dir, "pre-${System.currentTimeMillis()}.$ext").apply { writeText(h.text) }
        val url = android.net.Uri.fromFile(f).toString()
        mtUrl = null; shiftedFrom = null; ui.syncBreaks.value = null; ui.syncMt.value = false
        val keep = part?.subtitles.orEmpty().filter { it.external }.mapNotNull { server.subtitleUrl(it) }.toSet()
        eng.addSubtitle(url, select = true, codec = ext, keep = keep + url)
        previewUrl = url
        tracks.refresh()
    }

    /** The track a translation is drawn on while it is made ([live]); its lines come from memory, the file is written at the end. */
    private var liveUrl: String? = null

    /** The lines translated so far on screen (no empty screen for minutes on a weak TV). */
    private fun live(m: Item, lang: String) = SubPilot.Live(posMs = { ui.timeMs.value }, english = app.prefs.mtShowEnglish) { cues ->
        if (item?.id != m.id) return@Live
        val eng = engine ?: return@Live
        // An engine that does not know the track (a new one after a fallback): a new track on it
        liveUrl?.let { url -> if (eng.liveSubtitle(url, cues)) return@Live else liveUrl = null }
        // The first lines: a track for them (its file holds these few, for engines that read it), then memory only
        val f = withContext(Dispatchers.IO) {
            val dir = java.io.File(cacheDir, "mt").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            java.io.File(dir, "mt-${System.currentTimeMillis()}.srt").apply { writeText(SubText.toSrt(cues)) }
        }
        if (item?.id != m.id || engine !== eng) return@Live
        val u = android.net.Uri.fromFile(f).toString()
        liveUrl = u
        mtUrl = u; mtLang = lang; shiftedFrom = null; ui.syncBreaks.value = null
        // The engine's slot when it has one: a new track would reload the video (a jump as the lines come in)
        if (!eng.liveSlot(u)) {
            val keep = part?.subtitles.orEmpty().filter { it.external }.mapNotNull { server.subtitleUrl(it) }.toSet()
            eng.addSubtitle(u, select = true, codec = "srt", keep = keep + u)
        }
        eng.liveSubtitle(u, cues)
        tracks.refresh()
        ui.syncMt.value = true
    }

    /** A translated subtitle into the engine, selected; nothing on the server. */
    fun showMachine(out: SubPilot.Outcome.Machine, lang: String) {
        val srt = out.srt
        val eng = engine ?: return
        // Made while shown: its file gets the whole translation (and its credit), then the engine reads that
        // instead of memory; no reload of the video
        val live = liveUrl?.takeIf { it == mtUrl && eng.selectedSubtitleUrl == it }
        liveUrl = null
        if (live != null) {
            java.io.File(android.net.Uri.parse(live).path!!).writeText(srt)
            if (eng.liveSubtitle(live, null)) {
                mtLang = lang
                ui.syncMt.value = true
                if (out.checked) sync.syncNotice(getString(R.string.mt_done, out.from))
                else sync.syncNotice(getString(R.string.mt_unchecked, out.from), warn = true)
                return
            }
        }
        val dir = java.io.File(cacheDir, "mt").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val f = java.io.File(dir, "mt-${System.currentTimeMillis()}.srt").apply { writeText(srt) }
        val url = android.net.Uri.fromFile(f).toString()
        mtUrl = url; mtLang = lang; shiftedFrom = null; ui.syncBreaks.value = null
        if (!eng.liveSlot(url)) {
            // Only files the server still has (an English download replaced the user's file meanwhile)
            val keep = part?.subtitles.orEmpty().filter { it.external }.mapNotNull { server.subtitleUrl(it) }.toSet()
            eng.addSubtitle(url, select = true, codec = "srt", keep = keep + url)
        }
        tracks.refresh()
        ui.syncMt.value = true
        if (out.checked) sync.syncNotice(getString(R.string.mt_done, out.from))
        else sync.syncNotice(getString(R.string.mt_unchecked, out.from), warn = true)
    }

    private var prefetched: String? = null
    /** The next episode's preparation, waited for when that episode starts (autoDownloadSub). */
    private var prefetchJob: Job? = null

    /** Autopilot: 4 minutes before the end, the next episode's subtitle is prepared (no player needed). */
    fun prefetchNext(t: Long, nextEp: Item?, lenMs: Long) {
        val n = nextEp ?: return
        val len = lenMs
        if (!app.prefs.autoDownloadSub || !server.features.subtitleSearch || prefetched == n.id || len <= 0 ||
            t < len - 240_000 || t < 60_000) return
        prefetched = n.id
        if (subsMuted(n)) return
        val lang = app.prefs.subLang
        prefetchJob = lifecycleScope.launch {
            val fresh = attempt { server.item(n.id) } ?: return@launch
            val v = fresh.version ?: return@launch
            // Another title's download is no subtitle in this language, as when the episode starts
            if (v.subtitles.any { TrackMatcher.language(it.languageCode ?: it.language) == TrackMatcher.language(lang) && !otherTitle(fresh, it, v.file) }) return@launch
            val wrong = v.subtitles.any { it.selected && otherTitle(fresh, it, v.file) }
            val started = System.currentTimeMillis()
            // Joined by the player if the episode starts first (autoDownloadSub): the ring and the lines go there,
            // and the translation goes on from where the user is; before that, from the start
            val step = SubPilot.Step { st, f, i, k -> if (item?.id == n.id) adoptStep?.on(st, f, i, k) }
            val relay = SubPilot.Live(posMs = { adoptLive?.posMs?.invoke() ?: 0L }, english = app.prefs.mtShowEnglish) { cues ->
                adoptLive?.show?.invoke(cues)
            }
            val out = runCatching { pilot.run(fresh, v, lang, step, mt = !mtOff(fresh), wrong = wrong, live = relay) }.getOrNull()
            if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "next episode ${n.id} prepared: ${out?.javaClass?.simpleName} in ${System.currentTimeMillis() - started}ms")
        }
    }

    internal companion object {
        /** Track names that mean signs/songs only, not the dialogue. */
        val SIGNS = Regex("\\b(signs?|songs?|forced)\\b|שלטים", RegexOption.IGNORE_CASE)
    }
}

internal sealed interface PilotState {
    data object Busy : PilotState
    /** Nothing in the language on screen; [inside]: one in the file to switch to. */
    data class Missing(val inside: Track?) : PilotState
    data object Machine : PilotState
    /** A file in the language, not yet checked against the film. */
    data class Unchecked(val url: String, val track: Track) : PilotState
    data class Good(val track: Track) : PilotState
}
