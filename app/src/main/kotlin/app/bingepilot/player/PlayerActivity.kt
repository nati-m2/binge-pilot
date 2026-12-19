package app.bingepilot.player

import app.bingepilot.data.WatchNext
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import android.widget.FrameLayout
import app.bingepilot.BuildConfig
import app.bingepilot.R
import app.bingepilot.ui.muteUiSounds
import app.bingepilot.ui.streamLabel
import app.bingepilot.ui.LocalServer
import app.bingepilot.app
import app.bingepilot.data.Locales
import app.bingepilot.diag.Caps
import app.bingepilot.diag.Mem
import app.bingepilot.core.Crumbs
import app.bingepilot.core.PlaybackIssues
import app.bingepilot.core.AudioPolicy
import app.bingepilot.core.AudioRoute
import app.bingepilot.core.Bitstream
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.ui.Ic
import app.bingepilot.core.MarkerType
import app.bingepilot.core.MediaServer
import app.bingepilot.core.MediaVersion
import app.bingepilot.core.PlayState
import app.bingepilot.core.RefPick
import app.bingepilot.core.RefSync
import app.bingepilot.core.SubMatch
import app.bingepilot.core.SubScore
import app.bingepilot.core.SubText
import app.bingepilot.core.StreamRequest
import app.bingepilot.core.StreamSource
import app.bingepilot.core.PreviewIndex
import app.bingepilot.core.SubtitleResult
import app.bingepilot.core.Track
import app.bingepilot.core.TrackMatcher
import app.bingepilot.data.SubLangs
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Player screen and logic, engine-neutral: the engine (Media3) lives only while an item
 * plays and is released on exit, so browsing memory stays low. The server is reached only
 * through [MediaServer].
 */
class PlayerActivity : ComponentActivity() {
    // Shared with the player's parts (PlayerSession)
    private var engine: PlaybackEngine? get() = session.engine; set(v) { session.engine = v }
    private lateinit var videoHost: FrameLayout
    private var server: MediaServer get() = session.server; set(v) { session.server = v }
    private var item: Item? get() = session.item; set(v) { session.item = v }
    private var part: MediaVersion? get() = session.part; set(v) { session.part = v }
    private var route: AudioRoute get() = session.route; set(v) { session.route = v }
    private var tracksApplied = false
    // Refresh rate already matched for this item (from the server or the stream)
    private var fpsMatched = false
    private var retried = false
    /** The device failed on this item: the server converts it (video and audio) from now on. */
    private var forceConvert = false
    /** What this player told [Crumbs] it plays. */
    private var crumb: String? = null
    /** Debug: fail once after playback starts, to test the fallback. */
    private var failOnce = false
    private var videoConvert = false
    private var prevEp: Item? = null
    private var nextEp: Item? = null
    private var autoSkipped: Long = -1
    // Skip button: the marker it acts on, a running auto-skip countdown, and one the user cancelled
    private var skipMarker: app.bingepilot.core.Marker? = null
    private var countdownFor = -1L
    private var countdownFrom = 0L
    private var cancelledFor = -1L
    private var startOffsetMs = 0L
    /**
     * Where a seek is headed. Engines keep reporting the old position until the jump lands
     * (about a second over the network); until then the bar and the next seek use this.
     */
    private var seekTarget: Long? = null
    // Seek previews: server images when there are any, else frames made here (Prefs.seekPreviews)
    private var previews: PreviewIndex? = null
    private var deviceFrames: DeviceFrames? = null
    private var previewJob: Job? = null
    private var previewKey = -1L
    private var seekAt = 0L
    private val posMs get() = seekTarget ?: (engine?.timeMs ?: 0L)
    private val lenMs get() = if (transcoding) ui.durationMs.value else engine?.lengthMs?.takeIf { it > 0 } ?: ui.durationMs.value
    /** Fixed per device, so a new transcode replaces a leftover one instead of being refused. */
    private val transcodeSession by lazy { "bingepilot-" + app.prefs.clientId }
    private var reporter: Job? = null
    private var hideJob: Job? = null
    private var statsJob: Job? = null

    val ui = PlayerUi()
    private val session = PlayerSession(this, ui)
    private val tracks = PlayerTracks(session)
    private val sync = SubSync(session, tracks)
    private val runner = PilotRunner(session, tracks, sync)
    private val subWin = SubWindow(session, tracks, sync, runner)

    init {
        // SubPilot's page follows each try
        session.onPilotMark = { window.decorView.post { subWin.onPilotMark() } }
        session.closePanel = { closePanel() }
        session.refreshSubs = { subWin.refreshSubPanel() }; session.refreshDelay = { if (ui.panel.value == "subdelay") ui.panelItems.value = delayItems() }
    }

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Locales.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.DEBUG) { failOnce = testFail; testFail = false }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val s = app.server
        if (s == null) { finish(); return }
        server = s
        videoHost = FrameLayout(this)
        setContent {
            androidx.compose.runtime.CompositionLocalProvider(LocalServer provides s) { PlayerScreen(videoHost, ui) }
        }
        muteUiSounds() // no clicks over a movie
        // Subtitles move up while the OSD bar covers the bottom
        lifecycleScope.launch {
            androidx.compose.runtime.snapshotFlow { subLift() }.collect { engine?.liftSubtitles(subLift()) }
        }

        val key = intent.getStringExtra(EXTRA_KEY) ?: return finish()
        val offset = intent.getLongExtra(EXTRA_OFFSET, 0)
        switchJob = lifecycleScope.launch {
            val m = attempt { server.item(key) }
            if (m == null) { ui.error.value = true; return@launch }
            start(m, offset)
        }
    }

    private suspend fun start(m: Item, offsetMs: Long) {
        item = m
        val p = m.version ?: run { ui.error.value = true; return }
        part = p
        crumb = Crumbs.describe(p) +
            (if (forceConvert) " · server fallback" else "")
        Crumbs.set("play", crumb)
        val audio = p.audio.firstOrNull { it.selected } ?: p.audio.firstOrNull()
        val canConvert = server.features.serverConversion
        route = AudioPolicy.route(audio, Caps.bitstreams(this, app.prefs.audioMode),
            // The server copies only H.264 video; anything else it would re-encode (4K HDR -> 1080p SDR), so decode here
            allowServer = canConvert && app.prefs.speakers > 2 && app.prefs.surroundVia == "server" && p.videoCodec == "h264")
        // No AV1 hardware on the Shield: software decoding copes up to 1080p; above that the server converts
        val av1Heavy = Caps.av1TooHeavy(p)
        videoConvert = canConvert && (forceConvert || av1Heavy && app.prefs.av1Convert)
        // Played here anyway (no server conversion, or turned off): say why it will stutter
        if (av1Heavy && !videoConvert && Caps.warnsHeavyAv1) ui.toast(getString(R.string.av1_heavy_warning), 8000)
        // Dolby Vision-only (profile 5) on a display without Dolby Vision plays green and purple: no layer to
        // fall back to, and Plex refuses to convert it ("DoVi (Profile 5) color space is not supported")
        if (p.video?.isDolbyVisionOnly == true && !Caps.displaysDolbyVision(this)) ui.toast(getString(R.string.dv_only_warning), 8000)

        // Server-made AC3 goes out as bitstream too; only DecodePcm decodes on device
        val config = EngineConfig(passthrough = route != AudioRoute.DecodePcm,
            bitstreams = when (val r = route) {
                is AudioRoute.Passthrough -> setOf(r.format)
                AudioRoute.TranscodeAc3 -> setOf(Bitstream.AC3)
                AudioRoute.DecodePcm -> emptySet()
            },
            subScale = app.prefs.subScale, subStyle = SubStyle(
                SubFont.entries.firstOrNull { it.name == app.prefs.subFont } ?: SubFont.Sans,
                SubColor.entries.firstOrNull { it.name == app.prefs.subColor } ?: SubColor.White,
                SubEdge.entries.firstOrNull { it.name == app.prefs.subEdge } ?: SubEdge.Outline),
            verbose = BuildConfig.DEBUG,
            // FFmpeg decodes it: AV1 with no AV1 hardware, or 10-bit the hardware can't do (AV1, H.264 Hi10P)
            softwareVideo = !videoConvert && ((p.videoCodec == "av1" && !Caps.hasHwDecoder("video/av01")) ||
                ((p.video?.bitDepth ?: 8) > 8 && !Caps.decodes10Bit(p.videoCodec))))
        lateinit var eng: PlaybackEngine
        // Android's decoders, then FFmpeg; a file neither can play falls back to the server (fallbackToServer)
        eng = Engines.create(this, videoHost, config) { e -> if (engine === eng) onEvent(e) }
        engine = eng
        eng.liftSubtitles(subLift())
        eng.setNightMode(nightOn())

        startOffsetMs = offsetMs
        // Clear a transcode left running by a killed/crashed earlier run (same session id)
        if (transcoding) attempt { server.stopStream(transcodeSession) }
        if (isFinishing || isDestroyed || engine !== eng) return
        val src = openStream(eng, m, p, offsetMs) ?: run { if (engine === eng) ui.error.value = true; return }

        loadPreviews(eng, p, src)
        // External subtitle chosen on the server
        p.subtitles.firstOrNull { it.selected && it.external }?.let { s ->
            src.subtitleUrls[s.id]?.let { eng.addSubtitle(it, select = true, codec = s.codec) }
        }

        ui.title.value = if (m.type == ItemType.Episode)
            listOfNotNull(m.showTitle, m.title, getString(R.string.season_episode, m.parentIndex ?: 0, m.index ?: 0), m.year?.toString()).joinToString(" · ")
            else listOfNotNull(m.title, m.year?.toString()).joinToString(" · ")
        ui.isEpisode.value = m.type == ItemType.Episode
        ui.chapterMarks.value = m.chapters.drop(1).map { it.startMs }
        ui.chapters.value = if (m.chapters.size > 1) m.chapters.map { ChapterMark(it.startMs, it.endMs, chapterTitle(it), it.thumb) } else emptyList()
        ui.buttons.value = buildList {
            // Balanced around Play: episodes list on the left, subtitles on the right
            if (m.type == ItemType.Episode) add(Btn.Episodes)
            add(Btn.Tracks); if (m.type == ItemType.Episode) add(Btn.Prev)
            add(Btn.Play); add(Btn.Stop)
            if (m.type == ItemType.Episode) add(Btn.Next)
            add(Btn.Subs)
        }
        ui.currentKey.value = m.id
        if (m.type == ItemType.Episode) lifecycleScope.launch {
            attempt { server.adjacentEpisodes(m) }?.let { (p0, n0) ->
                if (item?.id == m.id) { prevEp = p0; nextEp = n0 }
            }
        }
        ui.durationMs.value = m.durationMs ?: p.durationMs ?: 0L
        ui.routeLabel.value = when (val r = route) {
            is AudioRoute.Passthrough -> "Passthrough ${r.format}"
            AudioRoute.DecodePcm -> "PCM (decoded)"
            AudioRoute.TranscodeAc3 -> "Server → AC3 5.1"
        } + (if (videoConvert) " · video converted by server" else "")
        ui.videoLabel.value = listOfNotNull(p.videoResolution, p.videoCodec?.uppercase(),
            p.video?.let { if (it.dolbyVision) "DV" else if (it.isHdr10) "HDR10" else null }).joinToString(" ")

        showOverlay()
        if (app.prefs.statsOverlay) startStats()
        // The engine's surface is attached already, so it follows the HDMI mode switch
        DisplayMode.match(this, p.video?.frameRate)
        fpsMatched = p.video?.frameRate != null
        if (isFinishing || isDestroyed || engine !== eng) return
        eng.play()
    }

    /** Server preview images, or the device fallback (direct files up to 1080p, no AV1). */
    private fun loadPreviews(eng: PlaybackEngine, p: MediaVersion, src: StreamSource) {
        dropPreviews()
        val mode = app.prefs.seekPreviews
        if (mode == "off") return
        lifecycleScope.launch {
            val idx = if (p.hasPreviews) attempt { server.previews(p) } else null
            if (engine !== eng) return@launch
            previews = idx
            if (idx == null && mode == "all" && !src.converted && (p.height ?: 0) <= 1080 && p.videoCodec != "av1")
                deviceFrames = DeviceFrames(src.url, src.headers)
        }
    }

    private val hasPreviews get() = previews != null || deviceFrames != null

    /** Shows the preview for the scrub point [t]; server images at once, device frames one at a time. */
    private fun requestPreview(t: Long) {
        previews?.let { idx ->
            val key = idx.keyAt(t).toLong()
            if (key == previewKey) return
            previewKey = key
            previewJob?.cancel()
            previewJob = lifecycleScope.launch {
                val img = withContext(Dispatchers.Default) {
                    idx.frameAt(t)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
                }
                if (ui.scrubMs.value != null && img != null) ui.preview.value = img
            }
            return
        }
        val dev = deviceFrames ?: return
        val bucket = t / DEVICE_STEP_MS
        if (bucket == previewKey) return
        previewKey = bucket
        if (previewJob?.isActive == true) return // the running loop picks up the newest point
        previewJob = lifecycleScope.launch {
            while (true) {
                val want = ui.scrubMs.value ?: break
                val img = dev.frame(want)
                if (ui.scrubMs.value == null) break
                if (img != null) ui.preview.value = img
                if ((ui.scrubMs.value ?: break) / DEVICE_STEP_MS == want / DEVICE_STEP_MS) break
            }
        }
    }

    private fun clearPreview() {
        previewJob?.cancel(); previewJob = null
        previewKey = -1
        ui.preview.value = null
    }

    private fun dropPreviews() {
        clearPreview()
        previews = null
        deviceFrames?.release(); deviceFrames = null
    }

    /** Asks the server where to read from, then hands that to the engine. Null when the server failed. */
    private suspend fun openStream(eng: PlaybackEngine, m: Item, p: MediaVersion, offsetMs: Long): StreamSource? {
        val src = attempt {
            server.stream(m, StreamRequest(p, offsetMs, convertAudio = route == AudioRoute.TranscodeAc3,
                convertVideo = videoConvert, session = transcodeSession))
        } ?: return null
        if (engine !== eng) return null
        if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "play route=$route")
        eng.open(src, offsetMs, p.durationMs ?: 0)
        return src
    }

    /**
     * The device could not play the file (decoder or format error): the server converts video and audio,
     * from where we were; once per item.
     */
    private fun fallbackToServer(): Boolean {
        val m = item ?: return false
        if (forceConvert || transcoding || !server.features.serverConversion) return false
        forceConvert = true
        val at = posMs.takeIf { it > 0 } ?: startOffsetMs
        android.util.Log.w("BingePilot", "device playback failed at ${at}ms: server converts it")
        issue("device failed, server converts")
        dropPreviews(); releasePlayer()
        tracksApplied = false; fpsMatched = false
        ui.buffering.value = true
        ui.toast(getString(R.string.fallback_server), 6000)
        switchJob?.cancel()
        switchJob = lifecycleScope.launch { start(m, at) }
        return true
    }

    /** A failed server stream gets one retry: stop the session, open again where we were. */
    private fun retryTranscode(): Boolean {
        val eng = engine; val m = item; val p = part
        if (retried || !transcoding || eng == null || m == null || p == null) return false
        retried = true
        lifecycleScope.launch {
            attempt { server.stopStream(transcodeSession) }
            delay(500)
            if (engine !== eng) return@launch
            val at = posMs.takeIf { it > 0 } ?: startOffsetMs
            if (openStream(eng, m, p, at) != null) eng.play() else if (engine === eng) ui.error.value = true
        }
        return true
    }

    private fun onEvent(e: EngineEvent) {
        when (e) {
            is EngineEvent.Time -> {
                val t = e.ms
                val target = seekTarget
                if (target != null) {
                    // Stale times from before the jump: keep showing the target
                    if (kotlin.math.abs(t - target) > SEEK_LANDED_MS &&
                        android.os.SystemClock.uptimeMillis() - seekAt < SEEK_TIMEOUT_MS) return
                    seekTarget = null
                }
                ui.timeMs.value = t
                checkMarkers(t)
                runner.prefetchNext(t, nextEp, lenMs)
            }
            is EngineEvent.Length -> if (e.ms > 0 && !transcoding) ui.durationMs.value = e.ms
            is EngineEvent.Buffering -> ui.buffering.value = e.on
            EngineEvent.Playing -> {
                retried = false // playing again: a later failure (e.g. session expired in a long pause) may retry too
                if (failOnce) { failOnce = false; window.decorView.postDelayed({ engine?.let { onEvent(EngineEvent.Error) } }, 3000) }
                ui.buffering.value = false
                ui.playing.value = true
                if (!tracksApplied) applyServerTracks()
                tracks.refresh()
                if (!fpsMatched) matchStreamFps()
                report(PlayState.Playing); startReporter()
            }
            is EngineEvent.SubtitleGone -> runner.reloadServerSubtitle()
            EngineEvent.Paused -> { ui.playing.value = false; report(PlayState.Paused); showOverlay(sticky = true) }
            EngineEvent.Ended -> {
                report(PlayState.Stopped, ui.durationMs.value)
                val n = nextEp
                if (n != null && app.prefs.autoNext && sleepMinutes != SLEEP_END) switchTo(n) else leave()
            }
            EngineEvent.Error -> {
                ui.buffering.value = false
                // At the very end (Media3's "stuck playing without ending" timeout among others) the episode is
                // over: converting from there on the server only failed again ("cannot play") instead of moving on
                val len = lenMs
                if (len > 0 && posMs >= len - END_ERROR_MS) {
                    android.util.Log.w("BingePilot", "error at the end (${posMs} of ${len}ms): counts as ended")
                    onEvent(EngineEvent.Ended); return
                }
                if (!retryTranscode() && !fallbackToServer()) { issue(if (transcoding) "could not play (server conversion)" else "could not play"); ui.error.value = true }
            }
        }
    }

    /** A playback problem, kept for the next report ([PlaybackIssues]): grouped there by format. */
    private fun issue(what: String) {
        if (item == null) return; val p = part ?: return
        PlaybackIssues.record(what, p, engine?.lastError)
    }

    /** Select the server's chosen tracks in the engine. */
    private fun applyServerTracks() {
        val eng = engine ?: return
        val p = part ?: return
        tracksApplied = true
        val audio = tracks.pairs(tracks.serverAudio(p), eng.audioTracks)
        audio.firstOrNull { it.first.selected }?.let { eng.selectAudio(it.second.id) }
        val subs = tracks.serverSubs(p)
        val chosen = subs.firstOrNull { it.selected }
        // Subtitles off for this show or season (its menu): none, and nothing automatic; the server is left alone
        if (item?.let { runner.subsMuted(it) } == true) { eng.selectSubtitle(PlaybackEngine.NONE); tracks.refresh(); return }
        when {
            chosen == null -> eng.selectSubtitle(PlaybackEngine.NONE)
            chosen.external -> {} // added and selected by addSubtitle
            else -> tracks.subPairs().firstOrNull { it.first.id == chosen.id }?.let { eng.selectSubtitle(it.second.id) }
        }
        runner.autoDownloadSub(p)
        runner.smartSyncStart()
    }

    /**
     * The episode's subtitles as before any download: what is kept on the device, and
     * the downloads on the server. Files next to the video and tracks inside it stay.
     */
    private fun resetEpisode(m: Item) {
        pilot.forget(m)
        lifecycleScope.launch {
            val fresh = attempt { server.item(m.id) }
            val gone = fresh?.version?.subtitles.orEmpty().filter { it.external && it.temporary }
            val urls = gone.mapNotNull { server.subtitleUrl(it) }.toSet()
            gone.forEach { attempt { server.removeSubtitle(m, it) } }
            if (item?.id == m.id) {
                if (gone.isNotEmpty()) attempt { server.item(m.id) }?.let { item = it; part = it.version }
                // A removed download on screen goes off here; "off" is not saved (it would override the server's default)
                engine?.takeIf { it.selectedSubtitleUrl in urls }?.let { eng ->
                    sync.stopSync(); eng.selectSubtitle(PlaybackEngine.NONE); ui.subId.value = PlaybackEngine.NONE
                }
            }
            ui.toast(getString(R.string.sub_forget_done))
            if (ui.panel.value == "tracks") buildTracksPanel()
        }
    }

    /** Moves the shown delay (auto sync's offset here plus the manual part) by [deltaMs], within ±3 min. */
    private fun subDelay(deltaMs: Long) {
        val eng = engine ?: return
        val base = ui.subTotalMs() - ui.subDelayMs.value
        ui.subDelayMs.value = (ui.subDelayMs.value + deltaMs).coerceIn(-MAX_SUB_DELAY_MS - base, MAX_SUB_DELAY_MS - base)
        eng.setSubtitleDelay(ui.subDelayMs.value)
        sync.saveManualDelay()
    }

    /** Back to the file's own timing: drops auto sync's sections and the manual delay. */
    private fun resetSubDelay() {
        val eng = engine ?: return
        sync.stopSync()
        ui.syncBreaks.value = null; eng.setSubtitleSections(null)
        shiftedFrom?.let { eng.addSubtitle(it, select = true) }; shiftedFrom = null
        ui.subDelayMs.value = 0; eng.setSubtitleDelay(0)
        sync.saveManualDelay()
        ui.panelItems.value = delayItems()
    }

    // ---- Side panels: rows built here, highlight index moved by the remote ----

    /** "Reset all subtitle data" was pressed once: the next press does it. */
    private var resetArmed = false

    /** The options window (↑ or the Tracks button): audio, subtitles and their local data, then one row per option. */
    private fun buildTracksPanel() {
        tracks.refresh()
        ui.panelTitle.value = getString(R.string.audio_and_options)
        ui.panelItems.value = buildList {
            add(PanelItem.Header(getString(R.string.audio)))
            ui.audioTracks.value.forEach { (id, name) ->
                add(PanelItem.Choice(name, ui.audioId.value == id) { tracks.selectAudio(id); buildTracksPanel() })
            }
            if (ui.routeLabel.value.isNotEmpty()) add(PanelItem.Note(ui.routeLabel.value))
            add(PanelItem.Header(getString(R.string.subtitles)))
            if (engine?.canDelaySubtitles == true) add(PanelItem.Choice(getString(R.string.sub_delay), false,
                sync.delayText(ui.subTotalMs())) { openDelay() })
            item?.let { m ->
                // Downloads on the server too: a download replaces what was there, and can't be undone otherwise
                val downloads = part?.subtitles.orEmpty().filter { it.external && it.temporary }
                val has = pilot.hasLocal(m) || downloads.isNotEmpty()
                add(PanelItem.Choice(getString(R.string.sub_forget), false, when {
                    downloads.isNotEmpty() -> getString(R.string.sub_forget_server, downloads.joinToString { it.title ?: it.label ?: "" })
                    has -> getString(R.string.sub_forget_has)
                    else -> getString(R.string.sub_forget_none)
                }) {
                    if (has) resetEpisode(m) else buildTracksPanel()
                })
            }
            // Everything, every episode: a second press within a few seconds confirms
            add(PanelItem.Choice(getString(R.string.sub_reset), false,
                getString(if (resetArmed) R.string.sub_reset_confirm else R.string.sub_reset_detail)) {
                if (!resetArmed) {
                    resetArmed = true
                    lifecycleScope.launch { delay(5000); if (resetArmed) { resetArmed = false; if (ui.panel.value == "tracks") buildTracksPanel() } }
                } else {
                    resetArmed = false
                    pilot.forgetAll(); checkedSubs.clear()
                    // Files the engine still has stay: a missing side file turns all subtitles off at its next reload
                    val inUse = engine?.let { e -> e.subtitleTracks.mapNotNull { e.subtitleUrl(it.id) } }.orEmpty()
                        .plus(listOfNotNull(mtUrl)).mapNotNull { android.net.Uri.parse(it).path }.toSet()
                    listOf("mt", "synced").forEach { java.io.File(cacheDir, it).listFiles()?.filter { f -> f.path !in inUse }?.forEach { f -> f.delete() } }
                    ui.toast(getString(R.string.sub_reset_done))
                }
                buildTracksPanel()
            })
            add(PanelItem.Header(getString(R.string.player_options)))
            // Sleep timer and night mode only when turned on in Settings > Player
            if (app.prefs.sleepTimerOption) {
                val value = when (sleepMinutes) {
                    0 -> getString(R.string.off)
                    SLEEP_END -> getString(R.string.sleep_end_item)
                    else -> getString(R.string.minutes_n, sleepMinutes) + " · " +
                        getString(R.string.sleep_left, ((sleepAt - System.currentTimeMillis()) / 60_000 + 1).toInt())
                }
                add(PanelItem.Choice(getString(R.string.sleep_timer), false, value) {
                    val steps = listOf(0, 15, 30, 60, 90, SLEEP_END)
                    setSleep(steps[(steps.indexOf(sleepMinutes) + 1) % steps.size]); buildTracksPanel()
                })
            }
            if (app.prefs.nightOption) {
                val works = route == AudioRoute.DecodePcm
                add(PanelItem.Choice(getString(R.string.night_mode), false,
                    if (!works) getString(R.string.night_mode_short) else getString(if (app.prefs.nightMode) R.string.on else R.string.off)) {
                    if (works) { app.prefs.nightMode = !app.prefs.nightMode; engine?.setNightMode(nightOn()); buildTracksPanel() }
                })
            }
            // Stats on screen all the time (file, decoders, CPU, memory): for files that play oddly
            add(PanelItem.Choice(getString(R.string.stats_overlay), false, getString(if (app.prefs.statsOverlay) R.string.on else R.string.off)) {
                app.prefs.statsOverlay = !app.prefs.statsOverlay
                if (app.prefs.statsOverlay) startStats() else stopStats()
                buildTracksPanel()
            })
        }
    }

    private fun nightOn() = app.prefs.nightOption && app.prefs.nightMode && route == AudioRoute.DecodePcm

    // ---- Sleep timer: kept across episodes while the player is open ----

    private var sleepMinutes = 0
    private var sleepAt = 0L
    private var sleepJob: Job? = null

    private fun setSleep(min: Int) {
        sleepJob?.cancel(); sleepJob = null
        sleepMinutes = min
        if (min <= 0) { if (min == SLEEP_END) ui.toast(getString(R.string.sleep_end_item)); return }
        sleepAt = System.currentTimeMillis() + min * 60_000L
        ui.toast(getString(R.string.sleep_set, min))
        sleepJob = lifecycleScope.launch {
            delay(min * 60_000L)
            engine?.pause()
            leave()
        }
    }

    // ---- Subtitles: the window is SubWindow, SubPilot's runs PilotRunner, timing SubSync. Delay and local data are in the options (↑) ----

    private fun openSubs() { hideJob?.cancel(); subWin.open() }
    /** ‹ › between the window's pages (the desktop's mouse uses it too). */
    private fun stepSubLang(d: Int) = subWin.stepSubLang(d)

    private val pilot get() = session.pilot
    private var subBusy: Boolean get() = session.sub.busy; set(v) { session.sub.busy = v }
    private var shiftedFrom: String? get() = session.sub.shiftedFrom; set(v) { session.sub.shiftedFrom = v }
    private val mtUrl get() = session.sub.mtUrl
    /** Files whose timing was checked against the film (auto sync, English sync, a checked human one). */
    private val checkedSubs get() = session.sub.checked

    /** Delay bar at the top; the video keeps playing under it. */
    private fun openDelay() {
        ui.panelTitle.value = getString(R.string.sub_delay)
        ui.panelItems.value = delayItems()
        ui.panelIndex.value = 0
        ui.panel.value = "subdelay"
    }

    /** The delay slider, and under it Reset (auto sync has its own entry in the subtitles menu). */
    private fun delayItems() = listOf(PanelItem.Delay(ui.subTotalMs()),
        PanelItem.Choice(getString(R.string.sub_delay_reset), false) { resetSubDelay() })

    private fun openPanel(panel: String) {
        hideJob?.cancel()
        if (panel == "tracks") {
            buildTracksPanel()
            ui.panelIndex.value = ui.panelItems.value.indexOfFirst { it is PanelItem.Choice && it.selected }
                .takeIf { it >= 0 } ?: ui.firstSelectable()
            ui.panel.value = panel
            return
        }
        val m = item ?: return
        val season = m.parentId ?: return
        lifecycleScope.launch {
            val eps = attempt { server.children(season) }.orEmpty()
            if (eps.isEmpty()) return@launch
            ui.panelTitle.value = "${m.showTitle.orEmpty()} · ${getString(R.string.season_n, m.parentIndex ?: 0)}"
            ui.panelItems.value = eps.map { PanelItem.Episode(it, it.id == m.id) }
            ui.panelIndex.value = eps.indexOfFirst { it.id == m.id }.coerceAtLeast(0)
            ui.panel.value = panel
        }
    }

    private fun movePanel(d: Int) {
        ui.panelAlt.value = false
        val items = ui.panelItems.value
        val from = items.getOrNull(ui.panelIndex.value)
        // The row of action buttons is one line: up or down leaves it, and coming back returns to the last button used
        if (from.isAction()) {
            ui.lastChip = ui.panelIndex.value
            val at = ui.panelIndex.value
            ui.panelIndex.value = (if (d > 0) items.indices.firstOrNull { it > at && ui.selectable(it) && !items[it].isAction() }
                else items.indices.lastOrNull { it < at && ui.selectable(it) && !items[it].isAction() }) ?: return
            return
        }
        var i = ui.panelIndex.value + d
        while (i in items.indices && !ui.selectable(i)) i += d
        if (i !in items.indices) return
        ui.panelIndex.value = if (items[i].isAction()) ui.lastChip.takeIf { items.getOrNull(it).isAction() } ?: items.indexOfFirst { it.isAction() } else i
    }

    /** ←/→ between a row and its second button, in screen order; false past them. */
    private fun moveAlt(code: Int): Boolean {
        val rtl = resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        val fwd = (code == KeyEvent.KEYCODE_DPAD_RIGHT) != rtl
        if (fwd == ui.panelAlt.value) return false
        ui.panelAlt.value = fwd
        return true
    }

    /** ←/→ along the action buttons, in screen order; false at the row's end. */
    private fun moveChip(code: Int): Boolean {
        val items = ui.panelItems.value
        val rtl = resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        val fwd = (code == KeyEvent.KEYCODE_DPAD_RIGHT) != rtl
        val i = ui.panelIndex.value + if (fwd) 1 else -1
        if (!items.getOrNull(i).isAction()) return false
        ui.panelIndex.value = i; ui.lastChip = i
        return true
    }

    private fun activatePanel() {
        when (val it = ui.panelItems.value.getOrNull(ui.panelIndex.value)) {
            is PanelItem.Choice -> if (ui.panelAlt.value && it.altRun != null) it.altRun.invoke() else it.run()
            is PanelItem.Episode -> if (!it.current) { ui.panel.value = null; switchTo(it.m) }
            else -> {}
        }
    }

    private fun closePanel() {
        // No panel open (a sync started by itself): leave focus and the controls alone
        val was = ui.panel.value ?: return
        ui.panel.value = null
        ui.focus.value = Focus.Button(when (was) {
            "episodes" -> Btn.Episodes
            "subsearch" -> Btn.Subs
            else -> Btn.Tracks
        })
        showOverlay(keepFocus = true)
    }

    private fun chapterTitle(c: app.bingepilot.core.Chapter) = c.title ?: getString(R.string.chapter_n, c.index)

    private fun previous() {
        if (engine == null) return
        val p0 = prevEp
        if (posMs > 15_000 || p0 == null) seekTo(0) else switchTo(p0)
    }

    private fun next() { nextEp?.let { switchTo(it) } }

    private fun press(b: Btn) = when (b) {
        Btn.Tracks -> openPanel("tracks")
        Btn.Prev -> previous()
        Btn.Play -> togglePause()
        Btn.Stop -> leave()
        Btn.Next -> next()
        Btn.Episodes -> openPanel("episodes")
        Btn.Subs -> openSubs()
    }

    /**
     * Intro/credits markers, per settings: a skip button, or ("auto") the same button counting down
     * [Prefs.skipCountdown] seconds of playback before skipping (0: at once); pressing it cancels the auto skip.
     * [Prefs.skipEarlySec] brings the button up that many seconds before the marker; the countdown still starts at the marker.
     */
    private fun checkMarkers(t: Long) {
        val m = item ?: return
        val lead = app.prefs.skipEarlySec * 1000L
        fun active(type: MarkerType) = m.markers.firstOrNull { it.type == type && t >= it.startMs - lead && t < it.endMs - 1000 }
        val intro = active(MarkerType.Intro)?.takeIf { app.prefs.skipIntro != "off" }
        val credits = active(MarkerType.Credits)?.takeIf { app.prefs.skipCredits != "off" }
        val mk = intro ?: credits
        val mode = if (intro != null) app.prefs.skipIntro else app.prefs.skipCredits
        skipMarker = mk
        if (mk == null || autoSkipped == mk.startMs) {
            countdownFor = -1
            ui.skip.value = null; ui.skipLeft.value = null
            return
        }
        val label = if (intro != null) R.string.skip_intro else if (nextEp != null) R.string.next_episode else R.string.skip_credits
        // A button that appears takes the remote's focus: OK presses it, also with
        // the controls on screen, where focus sat on Play or the bar and OK paused instead
        if (ui.skip.value != label) ui.focus.value = Focus.Skip
        ui.skip.value = label
        if (mode != "auto" || cancelledFor == mk.startMs) { ui.skipLeft.value = null; return }
        // The countdown starts at the marker itself, so an early button doesn't eat into it
        if (countdownFor != mk.startMs) { countdownFor = mk.startMs; countdownFrom = maxOf(t, mk.startMs) }
        val total = app.prefs.skipCountdown * 1000L
        val left = (total - (t - countdownFrom)).coerceAtMost(total)
        if (left <= 0 && t >= countdownFrom) {
            autoSkipped = mk.startMs; countdownFor = -1
            ui.skip.value = null; ui.skipLeft.value = null
            skipPast(mk)
            return
        }
        if (total == 0L) { ui.skipLeft.value = null; return } // "at once": a plain button until the marker
        ui.skipLeft.value = left.toFloat() / total
        ui.skipSecs.value = ((left + 999) / 1000).toInt()
    }

    /** OK on the skip button: cancels a running countdown, else skips now. */
    private fun skip() {
        if (engine == null) return
        if (ui.skipLeft.value != null) {
            cancelledFor = countdownFor; countdownFor = -1
            ui.skipLeft.value = null // stays as a plain skip button
            return
        }
        val mk = skipMarker ?: return
        autoSkipped = mk.startMs
        ui.skip.value = null
        skipPast(mk)
    }

    /** Intro: jump to its end. Credits: next episode when there is one, else the credits' end. */
    private fun skipPast(mk: app.bingepilot.core.Marker) {
        if (mk.type == MarkerType.Credits) nextEp?.let { switchTo(it); return }
        seekTo(mk.endMs)
    }

    private fun seekTo(ms: Long) {
        val eng = engine ?: return
        val t = ms.coerceIn(0, maxOf(0, lenMs - 1000))
        ui.timeMs.value = t
        seekTarget = t; seekAt = android.os.SystemClock.uptimeMillis()
        // Server HLS covers the whole item: the server converts from whichever segment is asked for
        eng.seek(t)
    }

    /** Next/previous episode in place: release this player, start the other item. */
    private var switchJob: Job? = null

    private fun switchTo(target: Item) {
        if (engine != null) report(PlayState.Stopped, posMs)
        // Same session id is reused: stop must finish before the next start, so it is awaited below
        val stopOld = transcoding && item != null
        switchJob?.cancel() // a quick second pick must not start two players
        scrubJob?.cancel(); ui.scrubMs.value = null
        dropPreviews()
        ui.buffering.value = true
        releasePlayer()
        tracksApplied = false; fpsMatched = false; retried = false; forceConvert = false; autoSkipped = -1
        countdownFor = -1; cancelledFor = -1; skipMarker = null; ui.skipLeft.value = null
        prevEp = null; nextEp = null
        ui.skip.value = null; ui.panel.value = null; ui.error.value = false
        ui.timeMs.value = 0; ui.subDelayMs.value = 0; ui.syncBreaks.value = null; shiftedFrom = null; ui.playing.value = false
        sync.syncJob?.cancel(); sync.clearSyncRing()
        seekTarget = null
        switchJob = lifecycleScope.launch {
            if (stopOld) attempt { server.stopStream(transcodeSession) }
            val full = attempt { server.item(target.id) }
            if (full == null) { ui.error.value = true; return@launch }
            start(full, 0)
        }
    }

    private var scrubJob: Job? = null

    /** Seek with a short settle: quick presses move a preview, the player seeks once. */
    private fun scrub(ms: Long) {
        if (engine == null) return
        val t = ((ui.scrubMs.value ?: posMs) + ms).coerceIn(0, maxOf(0, lenMs - 1000))
        ui.scrubMs.value = t
        showOverlay(keepFocus = true)
        requestPreview(t)
        scrubJob?.cancel()
        scrubJob = lifecycleScope.launch {
            // With previews, give time to look at the picture before seeking
            delay(if (hasPreviews) PREVIEW_SETTLE_MS else SETTLE_MS)
            commitScrub()
        }
    }

    /** Ends a scrub: seek to the previewed point and play from there (also when paused before). */
    private fun commitScrub() {
        val t = ui.scrubMs.value ?: return
        scrubJob?.cancel()
        ui.scrubMs.value = null
        clearPreview()
        seekTo(t)
        val eng = engine ?: return
        if (!eng.isPlaying) { eng.play(); showOverlay(keepFocus = true) }
    }

    /** ←/→: a tap moves 10s; held, it speeds up (10s, 30s, 60s steps). Chapters only via the Chapters panel. */
    private fun arrowScrub(d: Int, e: KeyEvent) = scrub(d * step(e))

    /** Holding a direction speeds up: 10s, then 30s, then 60s steps. */
    private fun step(e: KeyEvent) = when { e.repeatCount > 12 -> 60_000L; e.repeatCount > 4 -> 30_000L; else -> 10_000L }

    private fun togglePause() {
        val eng = engine ?: return
        if (eng.isPlaying) eng.pause() else { eng.play(); showOverlay(keepFocus = true) }
    }

    /** Controls up; the hide timer restarts on every key and never runs while paused. */
    private fun showOverlay(sticky: Boolean = false, keepFocus: Boolean = false) {
        // Controls appearing: focus on Play, or on a skip/next button that is up
        if (!ui.overlay.value && !keepFocus) ui.focus.value = if (ui.skip.value != null) Focus.Skip else Focus.Button(Btn.Play)
        ui.overlay.value = true
        hideJob?.cancel()
        if (!sticky) hideJob = lifecycleScope.launch {
            delay(5000)
            if (engine?.isPlaying == true && ui.panel.value == null && ui.scrubMs.value == null) ui.overlay.value = false
        }
    }

    /** Menu/Info: the stats panel on or off for now; the player options' toggle keeps it on (Prefs). */
    private fun toggleStats() = if (statsJob != null) stopStats() else startStats()

    private fun stopStats() { statsJob?.cancel(); statsJob = null; ui.stats.value = null }

    private fun startStats() {
        if (statsJob != null) return
        statsJob = lifecycleScope.launch {
            var cpuAt = android.os.Process.getElapsedCpuTime(); var wallAt = android.os.SystemClock.elapsedRealtime()
            val cores = Runtime.getRuntime().availableProcessors()
            while (true) {
                delay(1000)
                val st = engine?.stats()
                val p = part
                // This app's share of all cores over the last second
                val cpu = android.os.Process.getElapsedCpuTime(); val wall = android.os.SystemClock.elapsedRealtime()
                val cpuPct = if (wall > wallAt) 100f * (cpu - cpuAt) / ((wall - wallAt) * cores) else 0f
                cpuAt = cpu; wallAt = wall
                ui.stats.value = withContext(Dispatchers.IO) { buildList {
                    p?.let { v ->
                        add("File: " + listOfNotNull(v.file?.substringAfterLast('/')?.substringAfterLast('\\'), v.container?.uppercase(),
                            v.sizeBytes?.let { "%.2f GB".format(it / 1e9) }).joinToString(" · "))
                        v.video?.let { t -> add("Video track: " + listOfNotNull(t.codec?.uppercase(), t.profile, v.width?.let { "${it}x${v.height}" },
                            t.bitDepth?.let { "$it-bit" }, t.frameRate?.let { "%.3f fps".format(it) },
                            if (t.dolbyVision) "DV p${t.dolbyVisionProfile ?: "?"}" else null, t.colorTransfer).joinToString(" · ")) }
                        v.audio.firstOrNull { it.selected }?.let { t -> add("Audio track: " + listOfNotNull(t.language, t.codec?.uppercase(),
                            t.channels?.let { "${it}ch" }, t.profile).joinToString(" · ")) }
                    }
                    add("Playback: " + when { videoConvert -> "server converts video" ; transcoding -> "server converts audio"; else -> "direct play" } +
                        " · ${ui.routeLabel.value}")
                    if (st != null) {
                        st.video?.let { add("Video decoder: $it") }
                        st.videoFormat?.let { add("Video format: $it") }
                        add("Audio decoder: " + (st.audioDecoder ?: "none (passthrough)") + (st.audio?.let { " · $it" } ?: ""))
                        val fileMbps = p?.bitrate?.takeIf { it > 0 }?.let { it / 1000f }
                        when {
                            st.bitrateMbps > 0f -> add("Bitrate: %.1f Mb/s".format(st.bitrateMbps))
                            fileMbps != null -> add("Bitrate: %.1f Mb/s (file)".format(fileMbps))
                        }
                        add("Frames: shown ${st.shownFrames} · dropped ${st.droppedFrames} · buffered %.1f s".format(st.bufferMs / 1000f))
                    }
                    add("Subtitle: " + (ui.subTracks.value.firstOrNull { it.first == ui.subId.value }?.second ?: "-") +
                        (if (ui.subTotalMs() != 0L) " · delay ${sync.delayText(ui.subTotalMs())}" else "") +
                        (if (ui.syncBreaks.value != null) " · synced in sections" else ""))
                    add("Display: ${displayLine()}")
                    add("CPU: %.0f%% of %d cores (this app)".format(cpuPct, cores) + (cpuInfo()?.let { " · $it" } ?: ""))
                    addAll(Mem.report(this@PlayerActivity).take(3).map { "Memory: $it" })
                } }
            }
        }
    }

    /** Core clock and temperature when the system lets us read them. */
    private fun cpuInfo(): String? {
        val mhz = runCatching { java.io.File("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq").readText().trim().toLong() / 1000 }.getOrNull()
        val temp = runCatching { java.io.File("/sys/class/thermal/thermal_zone0/temp").readText().trim().toFloat()
            .let { if (it > 1000) it / 1000 else it } }.getOrNull()
        return listOfNotNull(mhz?.let { "$it MHz" }, temp?.let { "%.0f°C".format(it) }).joinToString(" · ").ifEmpty { null }
    }

    private fun startReporter() {
        if (reporter?.isActive == true) return
        reporter = lifecycleScope.launch { while (true) { delay(10_000); if (engine?.isPlaying == true) report(PlayState.Playing) } }
    }

    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    private fun report(state: PlayState, time: Long = posMs) {
        val m = item ?: return
        val dur = ui.durationMs.value
        // Fire and forget; app scope so "stopped" survives finish()
        val s = server // not the Activity: it may be gone before the request ends
        kotlinx.coroutines.GlobalScope.launch { runCatching { s.report(m, state, time, dur) } }
    }

    private val navKeys = setOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_NEXT,
        KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO,
    )

    /** Every remote key is handled here (down and up); nothing reaches Compose focus. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code !in navKeys) return super.dispatchKeyEvent(event) // volume etc.
        if (event.action != KeyEvent.ACTION_DOWN) return true
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> togglePause()
            KeyEvent.KEYCODE_MEDIA_REWIND -> scrub(-30_000)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> scrub(60_000)
            KeyEvent.KEYCODE_MEDIA_NEXT -> next()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> previous()
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> toggleStats()
            else -> onNavKey(event)
        }
        return true
    }

    private fun onNavKey(e: KeyEvent) {
        val code = e.keyCode
        val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (ui.error.value) { if (code == KeyEvent.KEYCODE_BACK) leave(); return }

        // Side panel
        if (ui.panel.value != null) {
            val cur = ui.panelItems.value.getOrNull(ui.panelIndex.value)
            when {
                code == KeyEvent.KEYCODE_DPAD_UP -> movePanel(-1)
                code == KeyEvent.KEYCODE_DPAD_DOWN -> movePanel(1)
                ok -> if (ui.panel.value == "subdelay" && cur is PanelItem.Delay) closePanel() else activatePanel()
                // Delay: 0.1s a press, 0.5s while held
                cur is PanelItem.Delay && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) -> {
                    val step = when { e.repeatCount > 40 -> 5_000L; e.repeatCount > 8 -> 500L; else -> 100L }
                    subDelay(if (code == KeyEvent.KEYCODE_DPAD_LEFT) -step else step)
                    ui.panelItems.value = delayItems()
                }
                ui.panel.value == "subdelay" && code == KeyEvent.KEYCODE_BACK -> closePanel()
                // On the action buttons ←/→ move along them; past the row's end, the next language as elsewhere
                cur.isAction() && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) && moveChip(code) -> {}
                // A row with a second button: → reaches it, ← returns; past it, the next page
                cur is PanelItem.Choice && cur.alt != null && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) && moveAlt(code) -> {}
                ui.panel.value == "subsearch" && !subBusy && code == KeyEvent.KEYCODE_DPAD_LEFT -> stepSubLang(-1)
                ui.panel.value == "subsearch" && !subBusy && code == KeyEvent.KEYCODE_DPAD_RIGHT -> stepSubLang(1)
                cur is PanelItem.Stepper && code == KeyEvent.KEYCODE_DPAD_LEFT -> cur.step(-1)
                cur is PanelItem.Stepper && code == KeyEvent.KEYCODE_DPAD_RIGHT -> cur.step(1)
                // Back from choosing the English to translate from: the page it was opened from
                code == KeyEvent.KEYCODE_BACK -> when {
                    ui.panel.value == "subsearch" && !subBusy && subWin.pickBaseFor != null -> subWin.pickBaseFor?.let { subWin.pickBaseFor = null; subWin.openSubSearch(it) }
                    else -> closePanel()
                }
            }
            return
        }

        // Nothing on screen: direct shortcuts
        if (!ui.overlay.value) {
            when {
                ok -> if (ui.scrubMs.value != null) commitScrub() else if (seekTarget != null) {} else if (ui.skip.value != null) skip() else {
                    // First OK only shows the controls (time, end time); the next one, on Play, pauses
                    ui.focus.value = Focus.Button(Btn.Play); showOverlay(keepFocus = true)
                }
                code == KeyEvent.KEYCODE_DPAD_LEFT -> { ui.focus.value = Focus.Seek; arrowScrub(-1, e) }
                code == KeyEvent.KEYCODE_DPAD_RIGHT -> { ui.focus.value = Focus.Seek; arrowScrub(1, e) }
                code == KeyEvent.KEYCODE_DPAD_UP -> openPanel("tracks")
                code == KeyEvent.KEYCODE_DPAD_DOWN -> showOverlay()
                code == KeyEvent.KEYCODE_BACK -> leave()
            }
            return
        }

        // Controls on screen
        showOverlay(keepFocus = true)
        val skipShown = ui.skip.value != null
        val chaps = ui.chapters.value
        val f = ui.focus.value.let { if ((it == Focus.Skip && !skipShown) || (it == Focus.Chapters && chaps.isEmpty())) Focus.Seek else it }
        val btns = ui.buttons.value
        when (code) {
            KeyEvent.KEYCODE_BACK -> { hideJob?.cancel(); ui.overlay.value = false }
            // Up: buttons -> seek bar -> chapter strip (only shown from the bar) -> skip button
            KeyEvent.KEYCODE_DPAD_UP -> ui.focus.value = when (f) {
                is Focus.Button -> Focus.Seek
                Focus.Seek -> if (chaps.isNotEmpty() && ui.scrubMs.value == null) {
                    val t = ui.timeMs.value
                    ui.chapterSel.value = chaps.indexOfLast { it.startMs <= t + 500 }.coerceAtLeast(0)
                    Focus.Chapters
                } else if (skipShown) Focus.Skip else Focus.Seek
                Focus.Chapters -> if (skipShown) Focus.Skip else Focus.Chapters
                Focus.Skip -> Focus.Skip
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> ui.focus.value = when (f) {
                Focus.Skip -> Focus.Seek
                Focus.Chapters -> Focus.Seek
                Focus.Seek -> Focus.Button(Btn.Play)
                is Focus.Button -> f
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val d = if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                when (f) {
                    Focus.Seek -> arrowScrub(d, e)
                    is Focus.Button -> {
                        val i = (btns.indexOf(f.btn) + d).coerceIn(0, btns.lastIndex)
                        ui.focus.value = Focus.Button(btns[i])
                    }
                    Focus.Chapters -> ui.chapterSel.value = (ui.chapterSel.value + d).coerceIn(0, chaps.lastIndex)
                    Focus.Skip -> {}
                }
            }
            else -> if (ok) when (f) {
                // OK right after moving the bar confirms the seek; it doesn't pause
                Focus.Seek -> when {
                    ui.scrubMs.value != null -> commitScrub()
                    seekTarget != null -> {} // seek still landing: this OK confirms it too
                    else -> togglePause()
                }
                Focus.Skip -> skip()
                // OK jumps to the highlighted chapter and returns to the bar
                Focus.Chapters -> { chaps.getOrNull(ui.chapterSel.value)?.let { seekTo(it.startMs) }; ui.focus.value = Focus.Seek }
                is Focus.Button -> press(f.btn)
            }
        }
    }

    // Home button ends playback (keeps memory low). Not onStop: an HDMI mode switch also stops us.
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        leave()
    }

    private var leaving = false

    /**
     * Ends playback before the window goes: stop the engine (sound and picture end now), then give the
     * display back its own rate while the player is still on top, so the home screen opens in it.
     * With finish() alone the HDMI mode changed three times (60 for home, back to 23.976 while the
     * player window closed, 60 again), about 1s of black each, and the player ran on for 2s.
     */
    private fun leave() {
        if (leaving) return
        leaving = true
        stopTranscodeAsync()
        engine?.let { report(PlayState.Stopped, posMs) }
        releasePlayer()
        DisplayMode.reset(this)
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    private val transcoding get() = route == AudioRoute.TranscodeAc3 || videoConvert

    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    private fun stopTranscodeAsync() {
        if (!transcoding || item == null) return
        val session = transcodeSession
        val s = server
        kotlinx.coroutines.GlobalScope.launch { runCatching { s.stopStream(session) } }
    }

    private fun releasePlayer() {
        val eng = engine
        engine = null
        reporter?.cancel(); reporter = null
        eng?.release()
    }

    override fun onDestroy() {
        if (!leaving) stopTranscodeAsync()
        engine?.let { report(PlayState.Stopped, posMs) }
        // The TV's Play Next row follows what was just watched (after the server has the position)
        if (isFinishing) window.decorView.postDelayed({ WatchNext.refresh(app, applicationContext) }, 0)
        dropPreviews()
        releasePlayer()
        DisplayMode.reset(this)
        // A new player may already be playing: only this one's line goes
        Crumbs.clear("play", crumb)
        super.onDestroy()
    }

    /** The server gave no frame rate: use the engine's, once, pausing over the HDMI re-sync. */
    private fun matchStreamFps() {
        val eng = engine ?: return
        val fps = eng.videoFrameRate ?: return
        fpsMatched = true
        if (DisplayMode.target(this, fps) == null) return
        lifecycleScope.launch {
            eng.pause()
            DisplayMode.match(this@PlayerActivity, fps)
            if (engine === eng && !isFinishing) eng.play()
        }
    }

    /** Current HDMI mode and the HDR types the display reports. */
    private fun displayLine(): String {
        val d = display ?: return "?"
        val m = d.mode
        val hdr = (d.hdrCapabilities?.supportedHdrTypes ?: IntArray(0)).map {
            when (it) {
                android.view.Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "DV"
                android.view.Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
                android.view.Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
                android.view.Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
                else -> "?"
            }
        }
        return "${m.physicalWidth}x${m.physicalHeight} @ %.3f Hz".format(m.refreshRate) +
            (if (hdr.isNotEmpty()) " · ${hdr.joinToString("/")}" else " · SDR only")
    }

    // The bar is up with the controls, and under the subtitles menu
    private fun subLift() = if (ui.overlay.value && ui.panel.value == null) OSD_SUB_LIFT else 0f

    companion object {
        /** An error this close to the end ends the item instead of a retry or a server conversion. */
        private const val END_ERROR_MS = 5_000L
        /** Debug: the next player fails once after it starts (MainActivity's --ez test_fail true). */
        var testFail = false
        /** Sleep timer value: stop when this item ends. */
        const val SLEEP_END = -1
        /** Bottom OSD (gradient ~170dp of 540dp) as a fraction of the height. */
        const val OSD_SUB_LIFT = 0.24f
        /** Subtitle delay limit, each way. */
        const val MAX_SUB_DELAY_MS = 180_000L
        private const val EXTRA_KEY = "key"
        private const val EXTRA_OFFSET = "offset"
        /** A reported time this close to the target means the seek landed. */
        private const val SEEK_LANDED_MS = 3_000L
        /** Give up waiting (seek refused or landed far off) and trust the engine again. */
        private const val SEEK_TIMEOUT_MS = 6_000L
        private const val SETTLE_MS = 450L
        private const val PREVIEW_SETTLE_MS = 900L
        private const val DEVICE_STEP_MS = 5_000L

        fun start(ctx: Context, itemId: String, offsetMs: Long) =
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java)
                .putExtra(EXTRA_KEY, itemId).putExtra(EXTRA_OFFSET, offsetMs))
    }
}

/** Observable state the Compose overlay draws. */
class PlayerUi {
    /** Auto-sync progress or result, shown in the delay bar. */
    val syncStatus = mutableStateOf<String?>(null)
    /** The status is a failure: the one sync message that should catch the eye. */
    val syncFailed = mutableStateOf(false)
    /** Sync ring in the corner: progress 0..1 while running, 1 with [syncDone] at the end; null: hidden. */
    val syncProgress = mutableStateOf<Float?>(null)
    val syncDone = mutableStateOf(false)
    /** The ring shows machine translation (violet). */
    val syncMt = mutableStateOf(false)
    /** Done, but nothing could confirm it (yellow): machine translation of unchecked English. */
    val syncWarn = mutableStateOf(false)
    val title = mutableStateOf("")
    val timeMs = mutableStateOf(0L)
    val durationMs = mutableStateOf(0L)
    val playing = mutableStateOf(false)
    val overlay = mutableStateOf(true)
    val error = mutableStateOf(false)
    val routeLabel = mutableStateOf("")
    val videoLabel = mutableStateOf("")
    val stats = mutableStateOf<List<String>?>(null)
    val isEpisode = mutableStateOf(false)
    val currentKey = mutableStateOf("")
    /** String res of the skip button label, or null when hidden. */
    val skip = mutableStateOf<Int?>(null)
    /** Auto-skip countdown: share of time left (1..0), null when not counting. */
    val skipLeft = mutableStateOf<Float?>(null)
    val skipSecs = mutableStateOf(0)
    /** "tracks" | "episodes" | null */
    val panel = mutableStateOf<String?>(null)
    val audioTracks = mutableStateOf<List<Pair<Int, String>>>(emptyList())
    val subTracks = mutableStateOf<List<Pair<Int, String>>>(emptyList())
    val audioId = mutableStateOf(-1)
    val subId = mutableStateOf(-1)
    val subDelayMs = mutableStateOf(0L)
    /** Auto sync's sections (line start -> offset), drawn by the engine; null when none. */
    val syncBreaks = mutableStateOf<List<Pair<Long, Long>>?>(null)
    /** The delay the viewer sees: auto sync's offset at the current time plus the manual part. */
    fun subTotalMs(): Long =
        (syncBreaks.value?.let { b -> (b.lastOrNull { it.first <= timeMs.value } ?: b.first()).second } ?: 0L) + subDelayMs.value
    val focus = mutableStateOf<Focus>(Focus.Button(Btn.Play))
    val buttons = mutableStateOf(listOf(Btn.Tracks, Btn.Play, Btn.Stop))
    /** Chapter starts after the first, drawn as cuts on the bar. */
    val chapterMarks = mutableStateOf<List<Long>>(emptyList())
    /** Chapters for the strip above the bar (empty: one chapter or none) and the highlighted one. */
    val chapters = mutableStateOf<List<ChapterMark>>(emptyList())
    val chapterSel = mutableStateOf(0)
    /** Chapter just jumped to, shown briefly above the bar. */
    val panelTitle = mutableStateOf("")
    val panelItems = mutableStateOf<List<PanelItem>>(emptyList())
    val panelIndex = mutableStateOf(0)
    /** The focused row's second button ([PanelItem.Choice.alt]) has the focus. */
    val panelAlt = mutableStateOf(false)
    /** Seek preview while the remote is moving; null when not scrubbing. */
    val scrubMs = mutableStateOf<Long?>(null)
    /** Preview image for [scrubMs], when there is one. */
    val preview = mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
    /** Loading or seeking: the screen shows a spinner (after a short delay). */
    val buffering = mutableStateOf(true)
    val osd = mutableStateOf<String?>(null)
    private var osdSeq = 0
    val osdSeqState = mutableStateOf(0)
    var osdMs = 2500L

    /** Side panel rows the remote can land on. */
    fun selectable(i: Int) = panelItems.value.getOrNull(i).let {
        it is PanelItem.Choice || it is PanelItem.Delay || it is PanelItem.Episode || it is PanelItem.Stepper
    }
    fun firstSelectable() = panelItems.value.indices.firstOrNull { selectable(it) } ?: 0
    /** The last action button used in the panel's button row (up/down returns to it). */
    var lastChip = -1

    fun toast(text: String, ms: Long = 2500) { osd.value = text; osdMs = ms; osdSeqState.value = ++osdSeq }
}

/** A button in the panel's bottom row of actions. */
internal fun PanelItem?.isAction() = this is PanelItem.Choice && action
