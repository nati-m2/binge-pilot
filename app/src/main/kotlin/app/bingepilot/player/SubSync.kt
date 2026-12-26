package app.bingepilot.player

import app.bingepilot.BuildConfig
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.MediaServer
import app.bingepilot.core.MediaVersion
import app.bingepilot.core.RefPick
import app.bingepilot.core.RefSync
import app.bingepilot.core.SubMatch
import app.bingepilot.core.SubTries
import app.bingepilot.core.SubtitleResult
import app.bingepilot.core.Track
import app.bingepilot.core.TrackMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Subtitle timing: auto sync to a subtitle inside the file ([RefSync]), sync to a downloaded English one
 * ([RefPick]), the sections or shifted copy that carry it, the manual delay kept per item, and the ring
 * in the corner that shows the work.
 */
class SubSync(private val s: PlayerSession, private val tracks: PlayerTracks) {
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
    private val mtUrl get() = s.sub.mtUrl
    private var subBusy: Boolean get() = s.sub.busy; set(v) { s.sub.busy = v }
    private val pilotBusy get() = s.sub.pilotBusy
    private val checkedSubs get() = s.sub.checked
    private fun getString(id: Int) = s.str(id)
    private fun getString(id: Int, vararg args: Any) = s.str(id, *args)
    private fun closePanel() = s.closePanel()

    // ---- Auto sync: subtitle lines aligned to a subtitle inside the file (core/RefSync) ----

    var syncJob: kotlinx.coroutines.Job? = null

    fun stopSync() {
        if (syncJob?.isActive != true) return
        syncJob?.cancel(); clearSyncRing()
    }

    /** Subtitles inside the file to sync against (none: no auto sync). */
    fun syncRefs(): List<Track> {
        val p = part ?: return emptyList()
        val audioLang = p.audio.firstOrNull { it.selected }?.languageCode ?: p.audio.firstOrNull()?.languageCode
        return RefSync.references(p, audioLang)
    }

    /**
     * Sync the selected (downloaded) subtitle against a subtitle inside the file ([RefSync]); only line
     * times are compared, read from the file's index ([MediaServer.subtitleTimes]): no server work, ~1s.
     * [check]: started by itself after a download; a file already in time ([RefSync.inSync])
     * is left as it is. [fileUrl]: the file just added, before the engine reports it.
     */
    fun autoSync(check: Boolean = false, fileUrl: String? = null, done: ((Boolean) -> Unit)? = null) {
        if (syncJob?.isActive == true) return
        val m = item ?: return; val p = part ?: return; val eng = engine ?: return
        val refs = syncRefs()
        if (refs.isEmpty()) { if (!check) syncNotice(getString(R.string.sync_failed), failed = true); return }
        val url = fileUrl ?: currentSubUrl()
        if (url == null) { syncNotice(getString(R.string.sync_need_external), failed = true); return }
        syncJob = lifecycleScope.launch {
            ui.syncProgress.value = null; syncStep(0.08f)
            ui.syncStatus.value = getString(if (check) R.string.sync_ref_checking else R.string.sync_ref_running,
                refs.first().language ?: refs.first().languageCode ?: "")
            val started = System.currentTimeMillis()
            var res: RefSync.Result? = null
            var cues: List<LongRange> = emptyList()
            var text = ""
            try {
                text = readSub(m, url) ?: error("subtitle file not found")
                syncStep(0.3f)
                cues = RefSync.cueTimes(text)
                if (cues.size < 20) error("too few line times in the subtitle (${cues.size})")
                // First reference that has enough lines and matches; at most three tries
                for (ref in refs.take(3)) {
                    val times = server.subtitleTimes(p, ref) ?: continue
                    syncStep(0.6f)
                    if (times.size < 100 || times.size < cues.size / 2) continue
                    res = withContext(Dispatchers.Default) { RefSync.align(cues, times) } ?: continue
                    if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "ref sync: track ${ref.streamIndex} ${ref.languageCode} " +
                        "(${times.size} lines) ratio ${res.ratio} score ${"%.2f".format(res.score)} z ${"%.1f".format(res.z)}")
                    break
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("BingePilot", "auto sync failed: $e")
            }
            if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "auto sync ${res != null} in ${System.currentTimeMillis() - started}ms")
            if (item?.id != m.id || engine !== eng) return@launch
            val offs = res?.offsets
            val inSync = offs != null && RefSync.inSync(offs)
            if (offs != null && !(check && inSync)) applySections(eng, cues, offs, text, url, keepManual = check)
            if (check && inSync) { ui.syncBreaks.value = null; eng.setSubtitleSections(null) } // keep the file's own timing
            syncNotice(when {
                inSync -> getString(R.string.sync_in_time)
                offs != null -> getString(R.string.sync_done, delayText(ui.subTotalMs()))
                else -> getString(R.string.sync_failed)
            }, failed = offs == null)
            s.refreshDelay()
            if (offs != null) checkedSubs += url.substringBefore('?')
            done?.invoke(offs != null)
        }
    }

    /** The selected subtitle's file on the server (downloaded or side file); null: one inside the video. */
    fun currentSubUrl(): String? {
        val eng = engine ?: return null
        // The engine knows its side file; otherwise match server and engine tracks
        return eng.selectedSubtitleUrl ?: tracks.subPairs()
            .firstOrNull { it.second.id == ui.subId.value }?.first?.takeIf { it.external }?.let { server.subtitleUrl(it) }
    }

    /** A subtitle file's text. The server keeps one downloaded subtitle per item: if this one was replaced
     *  meanwhile, the one it has selected now. */
    suspend fun readSub(m: Item, url: String): String? =
        withContext(Dispatchers.IO) { SubPilot.readUrl(url) }
            ?: attempt { server.item(m.id) }?.version?.subtitles?.firstOrNull { it.external && it.selected }
                ?.let { server.subtitleUrl(it) }
                ?.let { u -> withContext(Dispatchers.IO) { SubPilot.readUrl(u) } }

    // ---- Sync to a downloaded English subtitle (files with no text subtitle inside; RefPick) ----

    /** English results for this item, in the order to try. */
    private var enResults: List<SubtitleResult>? = null

    /** The English subtitle chosen for an item: its name, then one "start end" line per subtitle line. */
    private fun saveEnRef(id: String, name: String, times: List<LongRange>) =
        app.store.write("enref", id, name.replace('\n', ' ') + "\n" + times.joinToString("\n") { "${it.first} ${it.last}" })

    private fun loadEnRef(id: String): Pair<String, List<LongRange>>? = runCatching {
        val lines = app.store.read("enref", id)?.lines() ?: return null
        lines.first() to lines.drop(1).mapNotNull { l -> l.split(' ').takeIf { it.size == 2 }?.let { it[0].toLong()..it[1].toLong() } }
    }.getOrNull()?.takeIf { it.second.size >= 20 }

    // ---- Manual delay per item: the fine tuning on top of sync, kept for the same subtitle file ----

    /** The subtitle file in use, without the query (no token on disk); null: none. */
    private fun subIdent(): String? = (shiftedFrom ?: currentSubUrl())?.substringBefore('?')

    private var delaySaveJob: kotlinx.coroutines.Job? = null

    fun saveManualDelay() {
        val m = item ?: return; val id = subIdent() ?: return
        val d = ui.subDelayMs.value
        delaySaveJob?.cancel()
        delaySaveJob = lifecycleScope.launch {
            delay(1500) // one write after the key presses stop
            withContext(Dispatchers.IO) { if (d == 0L) app.store.delete("subdelay", m.id) else app.store.write("subdelay", m.id, "$id\n$d") }
        }
    }

    /** The saved manual delay for the subtitle on screen, or 0. */
    private fun savedManualDelay(): Long {
        val m = item ?: return 0; val id = subIdent() ?: return 0
        val l = app.store.read("subdelay", m.id)?.lines() ?: return 0
        return if (l.size >= 2 && l[0] == id) l[1].toLongOrNull() ?: 0 else 0
    }

    /** Puts the saved manual delay back (start of play, after an automatic sync). */
    fun restoreManualDelay() {
        val eng = engine ?: return
        val d = savedManualDelay()
        if (d != 0L && ui.subDelayMs.value != d) { ui.subDelayMs.value = d; eng.setSubtitleDelay(d) }
    }

    /**
     * Times the selected subtitle by an English one downloaded for the purpose ([pick], or automatic:
     * up to [RefPick.MAX_TRIES] results; [check]: only the choice saved for this item; [auto]: that choice,
     * else a new one). A subtitle already in time is left as it is by [check] and [auto]. The server keeps one downloaded subtitle
     * per item, so each English download replaces the user's; it is downloaded again at the end
     * (same [SubtitleResult.sourceKey]). The engine keeps showing the text it already has.
     */
    fun syncToEnglish(pick: SubtitleResult?, check: Boolean = false, fileUrl: String? = null, auto: Boolean = false,
                              done: ((Boolean) -> Unit)? = null) {
        if (syncJob?.isActive == true || subBusy || pilotBusy) return
        val m = item ?: return; val eng = engine ?: return; val p = part ?: return
        val url = fileUrl ?: currentSubUrl() ?: run { syncNotice(getString(R.string.sync_need_external), failed = true); return }
        closePanel()
        val orig = part?.subtitles.orEmpty().let { s -> s.firstOrNull { it.external && server.subtitleUrl(it) == url }
            ?: s.firstOrNull { it.external && it.selected } }
        subBusy = true
        syncJob = lifecycleScope.launch {
            ui.syncProgress.value = null; syncStep(0.05f)
            ui.syncStatus.value = getString(R.string.sync_en_searching)
            val started = System.currentTimeMillis()
            var chosen: Pair<String, List<LongRange>>? = null
            var offs: LongArray? = null
            var cues: List<LongRange> = emptyList()
            var text = ""
            var lost = false
            try {
                text = readSub(m, url) ?: error("subtitle file not found")
                syncStep(0.15f)
                cues = RefSync.cueTimes(text)
                if (cues.size < 20) error("too few line times in the subtitle (${cues.size})")
                // An English image subtitle in the file (PGS/VobSub) is the referee: an English text one is
                // aligned to its line starts, so even another release or cut can be used (17421: Blu-ray)
                val events = imageRef(p)?.let { server.subtitleTimes(p, it) }?.takeIf { it.size >= 100 }
                val match: suspend (List<LongRange>) -> LongArray? = { times -> withContext(Dispatchers.Default) {
                    if (events == null) RefSync.align(cues, times)?.offsets
                    else {
                        val toFile = RefSync.align(RefSync.starts(times), RefSync.starts(events))
                        val toEn = toFile?.let { RefSync.align(cues, times) }
                        if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "en sync via image: to file " +
                            (toFile?.let { "z %.1f score %.2f".format(it.z, it.score) } ?: "none") + ", to English " +
                            (toEn?.let { "z %.1f score %.2f".format(it.z, it.score) } ?: "none"))
                        if (toFile != null && toEn != null) RefSync.compose(cues, toEn.offsets, times, toFile.offsets) else null
                    }
                } }
                syncStep(0.25f)
                // The episode's checked English, kept here: no download, so the user's subtitle stays on the server
                pilot.keptEnglishTimes(m)?.let { c -> match(c.second)?.let { offs = it; chosen = c } }
                // The saved choice only for the check after a download (no downloads there); "Automatic" in
                // the menu chooses again: a hand pick saved earlier was wrong once
                if (offs == null && (check || auto)) loadEnRef(m.id)?.let { c ->
                    offs = match(c.second)
                    syncStep(0.8f)
                    if (offs != null) chosen = c
                }
                if (offs == null && check) error("cached English reference does not match")
                if (offs == null) {
                    val cands = if (pick != null) listOf(pick) else (enResults ?: attempt { server.searchSubtitles(m, "en") }
                        ?.let { RefPick.rank(it, part?.file, SubMatch.names(m, part?.file), pilot.showFamily(m)) }?.also { enResults = it })
                        .orEmpty().take(RefPick.MAX_TRIES)
                    SubTries.note(m, "sync: ${cands.size} English results to check the times by" + cands.joinToString("") { "\n" + SubTries.short(it.name) })
                    if (cands.isEmpty()) error("no English results")
                    val trials = mutableListOf<RefPick.Trial>()
                    val got = mutableListOf<List<LongRange>?>()
                    try {
                        for ((i, c) in cands.withIndex()) {
                            ui.syncStatus.value = getString(R.string.sync_en_running, i + 1, cands.size)
                            syncStep(0.25f + 0.55f * i / cands.size)
                            val t = attempt { server.downloadSubtitle(m, c) }
                            val times = t?.let { server.subtitleUrl(it) }
                                ?.let { u -> withContext(Dispatchers.IO) { SubPilot.readUrl(u) } }
                                ?.let { RefSync.cueTimes(it) }?.takeIf { it.size >= 20 }
                            val o = times?.let { match(it) }
                            if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "en sync try ${i + 1}: ${c.name} perfect=${c.perfectMatch} " +
                                "lines=${times?.size} " + (o?.let { "median ${it.sorted()[it.size / 2]}ms" } ?: "no match"))
                            trials += RefPick.Trial(c.perfectMatch, o, RefPick.release(c.name)); got += times
                            syncStep(0.25f + 0.55f * (i + 1) / cands.size)
                            // Checked against the file itself: the first that passes is right
                            if (o != null && events != null || RefPick.done(trials)) break
                        }
                    } finally {
                        // Put the user's subtitle back on the server, even when cancelled
                        withContext(kotlinx.coroutines.NonCancellable) {
                            ui.syncStatus.value = getString(R.string.sync_en_restoring)
                            syncStep(0.85f)
                            lost = !restoreSub(m, orig)
                        }
                    }
                    RefPick.choose(trials)?.let { i ->
                        chosen = cands[i].name to got[i]!!; offs = trials[i].offsets
                        saveEnRef(m.id, cands[i].name, got[i]!!)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("BingePilot", "English sync failed: $e")
            } finally {
                subBusy = false
            }
            if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "en sync ${chosen?.first} in ${System.currentTimeMillis() - started}ms")
            attempt { server.item(m.id) }?.let { fresh -> if (item?.id == m.id) { item = fresh; part = fresh.version } }
            if (item?.id != m.id || engine !== eng) return@launch
            val o = offs
            if (o != null && !((check || auto) && RefSync.inSync(o))) applySections(eng, cues, o, text, url, keepManual = check || auto)
            if (check && o == null) { clearSyncRing(); return@launch } // nothing cached that fits: quiet
            syncNotice(when {
                lost -> getString(R.string.sync_en_lost)
                o != null && RefSync.inSync(o) -> getString(R.string.sync_en_in_time, chosen?.first ?: "")
                o != null -> getString(R.string.sync_en_done, delayText(ui.subTotalMs()), chosen?.first ?: "")
                else -> getString(R.string.sync_en_none)
            }, failed = o == null || lost)
            if (o != null) checkedSubs += url.substringBefore('?')
            done?.invoke(o != null)
        }
    }

    /** An English image subtitle in the file (PGS/VobSub), not forced; Matroska only ([MediaServer.subtitleTimes]). */
    private fun imageRef(p: MediaVersion): Track? = p.subtitles.firstOrNull {
        !it.external && !it.forced && it.streamIndex != null && it.codec?.lowercase() in setOf("pgs", "vobsub") &&
            TrackMatcher.language(it.languageCode ?: it.language) == "eng"
    }

    /** After English downloads: the user's downloaded subtitle again, or no leftover English. */
    private suspend fun restoreSub(m: Item, orig: Track?): Boolean = pilot.restore(m, orig)

    private var syncNoticeJob: kotlinx.coroutines.Job? = null

    /** Last word of auto sync at the top of the screen, gone after a few seconds. */
    fun syncNotice(text: String, failed: Boolean = false, warn: Boolean = false) {
        ui.syncStatus.value = text; ui.syncFailed.value = failed; ui.syncWarn.value = warn
        ui.syncProgress.value = 1f; ui.syncDone.value = true
        syncNoticeJob?.cancel()
        syncNoticeJob = lifecycleScope.launch {
            // Success: the ring fills, turns green and goes; a failure or a warning stays to be read
            delay(if (failed || warn) 8_000 else 2_000)
            if (ui.syncStatus.value == text) clearSyncRing()
        }
    }

    /** Sync progress for the ring (0..1); stages, not time: a download can take 1-9 s. */
    fun syncStep(f: Float) {
        syncNoticeJob?.cancel()
        ui.syncDone.value = false; ui.syncFailed.value = false
        ui.syncProgress.value = maxOf(f, ui.syncProgress.value ?: 0f)
    }

    /** The purple ring is the model's own work: its share, not the chain's, so it may go back. */
    fun syncSet(f: Float) {
        syncNoticeJob?.cancel()
        ui.syncDone.value = false; ui.syncFailed.value = false
        ui.syncProgress.value = f
    }

    fun clearSyncRing() {
        ui.syncStatus.value = null; ui.syncFailed.value = false; ui.syncProgress.value = null; ui.syncDone.value = false
        ui.syncMt.value = false; ui.syncWarn.value = false
    }

    /** "-3.768s", kept left to right inside Hebrew text. */
    fun delayText(ms: Long) = "\u2066%+.3fs\u2069".format(ms / 1000f)

    /**
     * Offsets per line -> breakpoints for the engine. When the engine cannot draw sections for this track,
     * it gets a copy of the subtitle with the times moved (a plain delay can only hold one offset).
     */
    fun applySections(eng: PlaybackEngine, cues: List<LongRange>, offs: LongArray, text: String, url: String,
                              keepManual: Boolean = false) {
        val breaks = mutableListOf<Pair<Long, Long>>()
        cues.forEachIndexed { i, c -> if (breaks.lastOrNull()?.second != offs[i]) breaks += c.first to offs[i] }
        if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "sync sections " + breaks.filterIndexed { i, b -> i == 0 ||
            kotlin.math.abs(b.second - breaks[i - 1].second) > 300 }.joinToString { "${it.first / 1000}s:${it.second}" } + " (${breaks.size} changes)")
        // The sections carry the whole shift; the slider stays for fine tuning on top
        if (eng.setSubtitleSections(breaks)) {
            ui.syncBreaks.value = breaks
            if (ui.subDelayMs.value != 0L) { ui.subDelayMs.value = 0; eng.setSubtitleDelay(0) }
        } else {
            val ext = when { text.trimStart().startsWith("WEBVTT") -> "vtt"; "[Script Info]" in text || "\nDialogue:" in text -> "ass"; else -> "srt" }
            val dir = java.io.File(cacheDir, "synced").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            // A new name each time: the engine adds every file as another track
            val f = java.io.File(dir, "sync-${System.currentTimeMillis()}.$ext")
            f.writeText(RefSync.shift(text, cues, offs))
            shiftedFrom = shiftedFrom ?: url
            eng.addSubtitle(android.net.Uri.fromFile(f).toString(), select = true)
            ui.syncBreaks.value = breaks
            if (ui.subDelayMs.value != 0L) { ui.subDelayMs.value = 0; eng.setSubtitleDelay(0) }
        }
        // Automatic sync gives the same result as last time: the user's fine tuning on top stays.
        // A sync the user asked for starts clean.
        if (keepManual) restoreManualDelay() else saveManualDelay()
        s.refreshDelay()
    }

    /** The subtitle file [url]: to the one inside the video, else to English; one already in time stays. */
    fun smartSync(url: String, done: ((Boolean) -> Unit)? = null) {
        if (syncRefs().isNotEmpty()) autoSync(check = true, fileUrl = url, done = done)
        else if (server.features.subtitleSearch) syncToEnglish(null, fileUrl = url, auto = true, done = done)
    }
}
