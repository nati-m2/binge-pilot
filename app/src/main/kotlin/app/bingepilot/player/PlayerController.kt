package app.bingepilot.player

import app.bingepilot.data.WatchNext
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import android.widget.FrameLayout
import app.bingepilot.BuildConfig
import app.bingepilot.R
import app.bingepilot.app
import app.bingepilot.diag.Caps
import app.bingepilot.diag.Mem
import app.bingepilot.core.Crumbs
import app.bingepilot.core.PlaybackIssues
import app.bingepilot.core.AudioPolicy
import app.bingepilot.core.AudioRoute
import app.bingepilot.core.Bitstream
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.MarkerType
import app.bingepilot.core.MediaServer
import app.bingepilot.core.MediaVersion
import app.bingepilot.core.PlayState
import app.bingepilot.core.StreamRequest
import app.bingepilot.core.StreamSource
import app.bingepilot.core.PreviewIndex
import app.bingepilot.core.ServerError
import app.bingepilot.core.isAway
import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Playback, without a screen or keys: starts, switches and ends items, talks to the engine and the server, and keeps
 * [ui] up to date. Engine-neutral: the engine (Media3) lives only while an item plays and is released on exit, so
 * browsing memory stays low. The server is reached only through [MediaServer].
 *
 * Each device puts its own window and controls on top: the TV's [PlayerActivity] with the remote ([RemoteKeys]), the
 * PC the same with a mouse, the phone its own activity with touch.
 *
 * [subLiftBy]: how far subtitles move up while the controls are on screen, as a fraction of the height.
 */
class PlayerController(private val activity: ComponentActivity, subLiftBy: Float) {
    var subLiftBy by mutableFloatStateOf(subLiftBy)
    // The window's own things, under the names an Activity gives them
    private val app get() = activity.app
    private val lifecycleScope get() = activity.lifecycleScope
    private val isFinishing get() = activity.isFinishing
    private val isDestroyed get() = activity.isDestroyed
    private fun getString(id: Int) = activity.getString(id)
    private fun getString(id: Int, vararg args: Any) = activity.getString(id, *args)

    val ctx: Context get() = activity
    /** A seek is on its way: the engine still reports the old position. */
    val seeking get() = seekTarget != null

    // Shared with the player's parts (PlayerSession)
    private var engine: PlaybackEngine? get() = session.engine; set(v) { session.engine = v }
    private lateinit var videoHost: FrameLayout
    private var server: MediaServer get() = session.server; set(v) { session.server = v }
    var item: Item? get() = session.item; private set(v) { session.item = v }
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
    var failOnce = false
    private var videoConvert = false
    var prevEp by mutableStateOf<Item?>(null); private set
    var nextEp by mutableStateOf<Item?>(null); private set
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
    private val session = PlayerSession(activity, ui)
    private val tracks = PlayerTracks(session)
    private val sync = SubSync(session, tracks)
    private val runner = PilotRunner(session, tracks, sync)
    val subWin = SubWindow(session, tracks, sync, runner)

    init {
        // SubPilot's page follows each try
        session.onPilotMark = { activity.window.decorView.post { subWin.onPilotMark() } }
        session.closePanel = { if (stayInSubs && ui.panel.value == "subsearch") subWin.refreshSubPanel() else closePanel() }
        session.refreshSubs = { subWin.refreshSubPanel() }; session.refreshDelay = { if (ui.panel.value == "subdelay") ui.panelItems.value = delayItems() }
    }

    /** The subtitles window stays open after a choice in it (the phone: the picture is beside it, not under it). */
    var stayInSubs = false

    /** Out of sight (the phone): what is still opening waits there, paused. */
    var away = false

    /** The item asked for last, and from where; [ui] tells of the one before it until this one opens. */
    var wanted: Pair<String, Long>? = null; private set

    /** Before the screen is drawn: where the video goes, and the server it comes from. */
    fun attach(server: MediaServer, videoHost: FrameLayout) { this.server = server; this.videoHost = videoHost }

    /** Plays item [key] from [offset]; the screen is up. */
    fun open(key: String, offset: Long) {
        wanted = key to offset
        // Subtitles move up while the OSD bar covers the bottom
        lifecycleScope.launch {
            androidx.compose.runtime.snapshotFlow { subLift() }.collect { engine?.liftSubtitles(subLift()) }
        }
        switchJob = lifecycleScope.launch {
            val m = reached { server.item(key) }
            if (m == null) { ui.error.value = true; return@launch }
            start(m, offset)
        }
    }

    private suspend fun start(m: Item, offsetMs: Long) {
        item = m
        ui.offline.value = false
        val p = m.version ?: run { ui.error.value = true; return }
        part = p
        crumb = Crumbs.describe(p) +
            (if (forceConvert) " · server fallback" else "")
        Crumbs.set("play", crumb)
        val audio = p.audio.firstOrNull { it.selected } ?: p.audio.firstOrNull()
        val canConvert = server.features.serverConversion
        route = AudioPolicy.route(audio, Caps.bitstreams(activity, app.prefs.audioMode),
            // The server copies only H.264 video; anything else it would re-encode (4K HDR -> 1080p SDR), so decode here
            allowServer = canConvert && app.prefs.speakers > 2 && app.prefs.surroundVia == "server" && p.videoCodec == "h264")
        // No AV1 hardware on the Shield: software decoding copes up to 1080p; above that the server converts
        val av1Heavy = Caps.av1TooHeavy(p)
        videoConvert = canConvert && (forceConvert || av1Heavy && app.prefs.av1Convert)
        // Played here anyway (no server conversion, or turned off): say why it will stutter
        if (av1Heavy && !videoConvert && Caps.warnsHeavyAv1) ui.toast(getString(R.string.av1_heavy_warning), 8000)
        // Dolby Vision-only (profile 5) on a display without Dolby Vision plays green and purple: no layer to
        // fall back to, and Plex refuses to convert it ("DoVi (Profile 5) color space is not supported")
        if (p.video?.isDolbyVisionOnly == true && !Caps.displaysDolbyVision(activity)) ui.toast(getString(R.string.dv_only_warning), 8000)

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
        eng = Engines.create(activity, videoHost, config) { e -> if (engine === eng) onEvent(e) }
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
        DisplayMode.match(activity, p.video?.frameRate)
        fpsMatched = p.video?.frameRate != null
        if (isFinishing || isDestroyed || engine !== eng) return
        if (away || held) showOverlay(sticky = true) else eng.play()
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
        val src = reached(refusals = LOST_TRIES) { server.stream(m, request(p, offsetMs)) } ?: return null
        if (engine !== eng) return null
        if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "play route=$route")
        eng.open(src, offsetMs, p.durationMs ?: 0)
        return src
    }

    private fun request(p: MediaVersion, offsetMs: Long) = StreamRequest(p, offsetMs,
        convertAudio = route == AudioRoute.TranscodeAc3, convertVideo = videoConvert, session = transcodeSession)

    // ---- The connection to the server: a film waits for it; converting would need it as much ----

    private var waitJob: Job? = null
    /** Paused by the user: what is opened again meanwhile (after a break, or converted by the server) stays paused. */
    private var held = false
    /** Where the connection broke last, and how many times in a row it broke right there while the server answered. */
    private var lostAt = -1L
    private var lostTimes = 0

    /**
     * What [ask] gives, waiting while the server can't be reached. Null: it answered with an error, or has nothing.
     * [refusals]: how many answers of "not now" are taken for a server that is away; past them it is this it won't give.
     */
    private suspend fun <T> reached(refusals: Int = Int.MAX_VALUE, ask: suspend () -> T?): T? {
        var told = false; var refused = 0
        while (true) {
            try { return ask() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                if (!told) android.util.Log.w("BingePilot", "player call failed: $e")
                told = true
                if (!e.isAway || e is ServerError && ++refused > refusals) return null
            }
            ui.offline.value = true
            delay(LOST_WAIT_MS)
        }
    }

    /**
     * The connection broke while playing: once the server answers, the same file goes on from the same place.
     * A file that breaks off at one place each time, with the server there, is a file that does not play ([failed]).
     */
    private fun waitForServer() {
        val eng = engine ?: return; val m = item ?: return; val p = part ?: return
        val at = posMs
        if (kotlin.math.abs(at - lostAt) > SAME_PLACE_MS) lostTimes = 0
        lostAt = at
        if (lostTimes >= LOST_TRIES) { lostTimes = 0; failed(); return }
        android.util.Log.w("BingePilot", "connection lost at ${at}ms (${lostTimes + 1}): waiting for the server")
        // Said when the server doesn't answer, or this did not help: a short break is only a moment's loading
        if (lostTimes > 0) ui.offline.value = true
        ui.buffering.value = true
        waitJob?.cancel()
        waitJob = lifecycleScope.launch {
            if (lostTimes > 0) delay(LOST_WAIT_MS)
            reached { server.item(m.id) }
            // The phone may have found the server at another address
            val src = if (transcoding) null else attempt { server.stream(m, request(p, 0)) }
            if (engine !== eng) return@launch
            lostTimes++
            android.util.Log.i("BingePilot", "the server answers: going on from ${posMs}ms")
            eng.reopen(src)
        }
    }

    /** The engine gave up on the file. Without the server that may be the connection after all, and nobody could convert. */
    private fun checkFailure() {
        val eng = engine ?: return; val m = item ?: return
        ui.buffering.value = true
        waitJob?.cancel()
        waitJob = lifecycleScope.launch {
            val away = try { server.item(m.id); false }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { e.isAway }
            if (engine === eng) if (away) waitForServer() else failed()
        }
    }

    private fun failed() {
        ui.offline.value = false; ui.buffering.value = false
        if (!retryTranscode() && !fallbackToServer()) { issue(if (transcoding) "could not play (server conversion)" else "could not play"); ui.error.value = true }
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
            if (openStream(eng, m, p, at) != null) { if (!away && !held) eng.play() } else if (engine === eng) ui.error.value = true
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
            is EngineEvent.Buffering -> { ui.buffering.value = e.on; if (!e.on) ui.offline.value = false }
            EngineEvent.Playing -> {
                retried = false // playing again: a later failure (e.g. session expired in a long pause) may retry too
                if (failOnce) { failOnce = false; activity.window.decorView.postDelayed({ engine?.let { onEvent(EngineEvent.Error) } }, 3000) }
                ui.buffering.value = false; ui.offline.value = false; held = false
                ui.playing.value = true
                // The hide timer ran out while it was loading, or waiting for the server
                if (ui.overlay.value && hideJob?.isActive != true) showOverlay(keepFocus = true)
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
            EngineEvent.Lost, EngineEvent.Error -> {
                ui.buffering.value = false
                // At the very end (Media3's "stuck playing without ending" timeout among others) the episode is
                // over: converting from there on the server only failed again ("cannot play") instead of moving on
                val len = lenMs
                if (len > 0 && posMs >= len - END_ERROR_MS) {
                    android.util.Log.w("BingePilot", "error at the end (${posMs} of ${len}ms): counts as ended")
                    onEvent(EngineEvent.Ended); return
                }
                if (e == EngineEvent.Lost) waitForServer() else checkFailure()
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
        // Off the screen first, and nothing left running that would put one back (a translation being made)
        if (item?.id == m.id) subsOff()
        pilot.forget(m)
        lifecycleScope.launch {
            val fresh = attempt { server.item(m.id) }
            val gone = fresh?.version?.subtitles.orEmpty().filter { SubPilot.added(it) }
            gone.forEach { attempt { server.removeSubtitle(m, it) } }
            if (item?.id == m.id && gone.isNotEmpty()) attempt { server.item(m.id) }?.let { item = it; part = it.version }
            ui.toast(getString(R.string.sub_forget_done))
            if (ui.panel.value in OPTION_PANELS) buildTracksPanel()
        }
    }

    /**
     * No subtitle on screen, whatever it was (a download, a translation, the file's own), and its timing back to
     * the file's. "Off" is not saved on the server (it would override the server's default).
     */
    private fun subsOff() {
        runner.stopAll()
        val eng = engine ?: return
        eng.setSubtitleSections(null)
        ui.subDelayMs.value = 0; eng.setSubtitleDelay(0)
        eng.selectSubtitle(PlaybackEngine.NONE); ui.subId.value = PlaybackEngine.NONE
        checkedSubs.clear()
        tracks.refresh()
    }

    /** Moves the shown delay (auto sync's offset here plus the manual part) by [deltaMs], within ±3 min. */
    fun subDelay(deltaMs: Long) {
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
                val downloads = part?.subtitles.orEmpty().filter { SubPilot.added(it) }
                val has = pilot.hasLocal(m) || downloads.isNotEmpty()
                add(PanelItem.Choice(getString(R.string.sub_forget), false, when {
                    downloads.isNotEmpty() -> getString(R.string.sub_forget_server, downloads.joinToString { it.title ?: it.label ?: "" })
                    has -> getString(R.string.sub_forget_has)
                    else -> getString(R.string.sub_forget_none)
                }) {
                    if (has) resetEpisode(m) else buildTracksPanel()
                })
            }
            add(PanelItem.Header(getString(R.string.player_options)))
            // Sleep timer and night mode only when turned on in Settings > Playback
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

    /** 0: off; [SLEEP_END]: when this item ends. */
    var sleepMinutes by mutableIntStateOf(0); private set
    private var sleepAt = 0L
    private var sleepJob: Job? = null

    fun setSleep(min: Int) {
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

    fun openSubs() { hideJob?.cancel(); subWin.open() }
    /** ‹ › between the window's pages (the desktop's mouse uses it too). */
    fun stepSubLang(d: Int) = subWin.stepSubLang(d)

    private val pilot get() = session.pilot
    var subBusy: Boolean get() = session.sub.busy; set(v) { session.sub.busy = v }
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
    fun delayItems() = listOf(PanelItem.Delay(ui.subTotalMs()),
        PanelItem.Choice(getString(R.string.sub_delay_reset), false) { resetSubDelay() })

    fun openPanel(panel: String) {
        hideJob?.cancel()
        if (panel in OPTION_PANELS) {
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

    fun closePanel() {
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

    fun previous() {
        if (engine == null) return
        val p0 = prevEp
        if (posMs > 15_000 || p0 == null) seekTo(0) else switchTo(p0)
    }

    fun next() { nextEp?.let { switchTo(it) } }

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
    fun skip() {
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

    fun seekTo(ms: Long) {
        val eng = engine ?: return
        val t = ms.coerceIn(0, maxOf(0, lenMs - 1000))
        ui.timeMs.value = t
        seekTarget = t; seekAt = android.os.SystemClock.uptimeMillis()
        // Server HLS covers the whole item: the server converts from whichever segment is asked for
        eng.seek(t)
    }

    /** Next/previous episode in place: release this player, start the other item. */
    private var switchJob: Job? = null

    fun switchTo(target: Item, at: Long = 0) {
        wanted = target.id to at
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
        ui.skip.value = null; ui.panel.value = null; ui.error.value = false; ui.offline.value = false; held = false
        ui.timeMs.value = 0; ui.subDelayMs.value = 0; ui.syncBreaks.value = null; shiftedFrom = null; ui.playing.value = false
        sync.syncJob?.cancel(); sync.clearSyncRing()
        seekTarget = null
        switchJob = lifecycleScope.launch {
            if (stopOld) attempt { server.stopStream(transcodeSession) }
            val full = reached { server.item(target.id) }
            if (full == null) { ui.error.value = true; return@launch }
            start(full, at)
        }
    }

    private var scrubJob: Job? = null

    /** Seek with a short settle: quick presses move a preview, the player seeks once. */
    fun scrub(ms: Long) {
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

    /** A finger on the bar: the preview follows it to [ms]; [commitScrub] when it lifts, or [dropScrub]. */
    fun dragTo(ms: Long) {
        if (engine == null) return
        scrubJob?.cancel()
        val t = ms.coerceIn(0, maxOf(0, lenMs - 1000))
        ui.scrubMs.value = t
        requestPreview(t)
    }

    fun dropScrub() { scrubJob?.cancel(); ui.scrubMs.value = null; clearPreview() }

    /** Ends a scrub: seek to the previewed point and, with [play], play from there (also when paused before). */
    fun commitScrub(play: Boolean = true) {
        val t = ui.scrubMs.value ?: return
        scrubJob?.cancel()
        ui.scrubMs.value = null
        clearPreview()
        seekTo(t)
        val eng = engine ?: return
        if (play && !eng.isPlaying) { held = false; eng.play(); showOverlay(keepFocus = true) }
    }

    fun pause() { engine?.pause() }

    fun togglePause() {
        val eng = engine ?: return
        // Waiting for the server nothing plays: the button goes by whether it will
        val waiting = ui.offline.value || waitJob?.isActive == true
        val on = if (waiting) ui.playing.value else eng.isPlaying
        if (on) eng.pause() else { eng.play(); showOverlay(keepFocus = true) }
        held = on
        if (waiting) ui.playing.value = !on
    }

    /** Controls up; the hide timer restarts on every key and never runs while paused. */
    fun showOverlay(sticky: Boolean = false, keepFocus: Boolean = false) {
        // Controls appearing: focus on Play, or on a skip/next button that is up
        if (!ui.overlay.value && !keepFocus) ui.focus.value = if (ui.skip.value != null) Focus.Skip else Focus.Button(Btn.Play)
        ui.overlay.value = true
        hideJob?.cancel()
        if (!sticky) hideJob = lifecycleScope.launch {
            delay(5000)
            if (engine?.isPlaying == true && ui.panel.value == null && ui.scrubMs.value == null) ui.overlay.value = false
        }
    }

    /** Controls away now. */
    fun hideOverlay() { hideJob?.cancel(); ui.overlay.value = false }

    /** Menu/Info: the stats panel on or off for now; the player options' toggle keeps it on (Prefs). */
    fun toggleStats() = if (statsJob != null) stopStats() else startStats()

    private var framesAt = 0 to 0
    /** Debug builds: frames shown and dropped since the last time, to hold against what else ran then (BP-TAG, "translate"). */
    private fun logFrames() {
        val st = engine?.stats() ?: return
        val (s0, d0) = framesAt.let { if (it.first > st.shownFrames) 0 to 0 else it }
        framesAt = st.shownFrames to st.droppedFrames
        android.util.Log.d("BingePilot", "frames 10s: shown ${st.shownFrames - s0} dropped ${st.droppedFrames - d0} buffered ${st.bufferMs / 1000}s playing ${engine?.isPlaying} ${st.video}")
    }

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
                    addAll(Mem.report(activity).take(3).map { "Memory: $it" })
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
        reporter = lifecycleScope.launch { while (true) { delay(10_000); if (engine?.isPlaying == true) report(PlayState.Playing); if (BuildConfig.DEBUG) logFrames() } }
    }

    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    private fun report(state: PlayState, time: Long = posMs) {
        val m = item ?: return
        val dur = ui.durationMs.value
        // Fire and forget; app scope so "stopped" survives finish()
        val s = server // not the Activity: it may be gone before the request ends
        kotlinx.coroutines.GlobalScope.launch { runCatching { s.report(m, state, time, dur) } }
    }

    private var leaving = false

    /**
     * Ends playback before the window goes: stop the engine (sound and picture end now), then give the
     * display back its own rate while the player is still on top, so the home screen opens in it.
     * With finish() alone the HDMI mode changed three times (60 for home, back to 23.976 while the
     * player window closed, 60 again), about 1s of black each, and the player ran on for 2s.
     */
    fun leave() {
        if (leaving) return
        leaving = true
        stopTranscodeAsync()
        engine?.let { report(PlayState.Stopped, posMs) }
        releasePlayer()
        DisplayMode.reset(activity)
        activity.finish()
        @Suppress("DEPRECATION") activity.overridePendingTransition(0, 0)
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
        waitJob?.cancel(); lostTimes = 0
        eng?.release()
    }

    /** The window is going, however it went (the activity's onDestroy). */
    fun destroy() {
        if (!leaving) stopTranscodeAsync()
        engine?.let { report(PlayState.Stopped, posMs) }
        // The TV's Play Next row follows what was just watched (after the server has the position)
        if (isFinishing) activity.window.decorView.postDelayed({ WatchNext.refresh(app, activity.applicationContext) }, 0)
        dropPreviews()
        releasePlayer()
        DisplayMode.reset(activity)
        // A new player may already be playing: only this one's line goes
        Crumbs.clear("play", crumb)
    }

    /** The server gave no frame rate: use the engine's, once, pausing over the HDMI re-sync. */
    private fun matchStreamFps() {
        val eng = engine ?: return
        val fps = eng.videoFrameRate ?: return
        fpsMatched = true
        if (DisplayMode.target(activity, fps) == null) return
        lifecycleScope.launch {
            eng.pause()
            DisplayMode.match(activity, fps)
            if (engine === eng && !isFinishing) eng.play()
        }
    }

    /** Current HDMI mode and the HDR types the display reports. */
    private fun displayLine(): String {
        val d = activity.display ?: return "?"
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
    private fun subLift() = if (ui.overlay.value && ui.panel.value == null) subLiftBy else 0f

    companion object {
        /** An error this close to the end ends the item instead of a retry or a server conversion. */
        private const val END_ERROR_MS = 5_000L
        /** Between two looks for a server that can't be reached. */
        private const val LOST_WAIT_MS = 2_000L
        /** This close to the last break it is the same place, and after this many there the file is to blame. */
        private const val SAME_PLACE_MS = 1_000L
        private const val LOST_TRIES = 5
        /** Sleep timer value: stop when this item ends. */
        const val SLEEP_END = -1
        /** Bottom OSD (gradient ~170dp of 540dp) as a fraction of the height. */
        const val OSD_SUB_LIFT = 0.24f
        /** Subtitle delay limit, each way. */
        const val MAX_SUB_DELAY_MS = 180_000L
        /** A reported time this close to the target means the seek landed. */
        private const val SEEK_LANDED_MS = 3_000L
        /** Give up waiting (seek refused or landed far off) and trust the engine again. */
        private const val SEEK_TIMEOUT_MS = 6_000L
        private const val SETTLE_MS = 450L
        private const val PREVIEW_SETTLE_MS = 900L
        private const val DEVICE_STEP_MS = 5_000L
        /** The options window; on the phone its audio part and the rest are apart. */
        private val OPTION_PANELS = setOf("tracks", "audio", "options")
    }
}
