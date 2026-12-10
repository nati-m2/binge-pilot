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
import app.bingepilot.core.AudioPolicy
import app.bingepilot.core.AudioRoute
import app.bingepilot.core.Bitstream
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.MarkerType
import app.bingepilot.core.MediaServer
import app.bingepilot.core.MediaVersion
import app.bingepilot.core.PlayState
import app.bingepilot.core.RefPick
import app.bingepilot.core.RefSync
import app.bingepilot.core.SubMatch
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
    private var engine: PlaybackEngine? = null
    private lateinit var videoHost: FrameLayout
    private lateinit var server: MediaServer
    private var item: Item? = null
    private var part: MediaVersion? = null
    private var route: AudioRoute = AudioRoute.DecodePcm
    private var tracksApplied = false
    // Refresh rate already matched for this item (from the server or the stream)
    private var fpsMatched = false
    private var retried = false
    /** The device failed on this item: the server converts it (video and audio) from now on. */
    private var forceConvert = false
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
        val audio = p.audio.firstOrNull { it.selected } ?: p.audio.firstOrNull()
        val canConvert = server.features.serverConversion
        route = AudioPolicy.route(audio, Caps.bitstreams(this, app.prefs.audioMode),
            // The server copies only H.264 video; anything else it would re-encode (4K HDR -> 1080p SDR), so decode here
            allowServer = canConvert && app.prefs.speakers > 2 && app.prefs.surroundVia == "server" && p.videoCodec == "h264")
        // No AV1 hardware on the Shield: software decoding copes up to 1080p; above that the server converts
        videoConvert = canConvert && (forceConvert || p.videoCodec == "av1" && app.prefs.av1Convert &&
            (p.height ?: 0) > 1080 && !Caps.hasHwDecoder("video/av01"))
        // Dolby Vision-only (profile 5) on a display without Dolby Vision plays green and purple: no layer to
        // fall back to, and Plex refuses to convert it ("DoVi (Profile 5) color space is not supported", 2026-12-09)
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
                prefetchNext(t)
            }
            is EngineEvent.Length -> if (e.ms > 0 && !transcoding) ui.durationMs.value = e.ms
            is EngineEvent.Buffering -> ui.buffering.value = e.on
            EngineEvent.Playing -> {
                retried = false // playing again: a later failure (e.g. session expired in a long pause) may retry too
                if (failOnce) { failOnce = false; window.decorView.postDelayed({ engine?.let { onEvent(EngineEvent.Error) } }, 3000) }
                ui.buffering.value = false
                ui.playing.value = true
                if (!tracksApplied) applyServerTracks()
                refreshTracks()
                if (!fpsMatched) matchStreamFps()
                report(PlayState.Playing); startReporter()
            }
            is EngineEvent.SubtitleGone -> reloadServerSubtitle()
            EngineEvent.Paused -> { ui.playing.value = false; report(PlayState.Paused); showOverlay(sticky = true) }
            EngineEvent.Ended -> {
                report(PlayState.Stopped, ui.durationMs.value)
                val n = nextEp
                if (n != null && app.prefs.autoNext && sleepMinutes != SLEEP_END) switchTo(n) else leave()
            }
            EngineEvent.Error -> { ui.buffering.value = false; if (!retryTranscode() && !fallbackToServer()) ui.error.value = true }
        }
    }

    // Server tracks in the order engines list them: embedded first, then side-loaded files
    private fun serverSubs(p: MediaVersion) = p.subtitles.filter { !it.external } + p.subtitles.filter { it.external }
    private fun serverAudio(p: MediaVersion) = if (route == AudioRoute.TranscodeAc3) emptyList() else p.audio

    /** server track -> engine track, matched by language, codec and channels ([TrackMatcher]). */
    private fun pairs(server: List<Track>, engine: List<EngineTrack>): List<Pair<Track, EngineTrack>> =
        TrackMatcher.match(server, engine.map { it.info }).map { (s, e) -> server[s] to engine[e] }

    /** Select the server's chosen tracks in the engine. */
    private fun applyServerTracks() {
        val eng = engine ?: return
        val p = part ?: return
        tracksApplied = true
        val audio = pairs(serverAudio(p), eng.audioTracks)
        audio.firstOrNull { it.first.selected }?.let { eng.selectAudio(it.second.id) }
        val subs = serverSubs(p)
        val chosen = subs.firstOrNull { it.selected }
        when {
            chosen == null -> eng.selectSubtitle(PlaybackEngine.NONE)
            chosen.external -> {} // added and selected by addSubtitle
            else -> pairs(subs, eng.subtitleTracks).firstOrNull { it.first === chosen }?.let { eng.selectSubtitle(it.second.id) }
        }
        autoDownloadSub(p)
        smartSyncStart()
    }

    private var autoEnTried: String? = null

    /**
     * Smart sync ([app.bingepilot.data.Prefs.smartSync]) at the start: a subtitle file on screen is synced to
     * the text subtitle inside the video, else to the recommended English one (user's call, 2026-12-10).
     * Nothing is saved on the server; the English choice is kept on the device, so next time costs no download.
     */
    private fun smartSyncStart() {
        val m = item ?: return
        if (autoEnTried == m.id) return
        autoEnTried = m.id
        lifecycleScope.launch {
            delay(3000) // the engine loads its subtitle file first
            // A download running (automatic download) syncs when it ends
            if (item?.id != m.id || subBusy || engine?.canDelaySubtitles != true) return@launch
            val url = currentSubUrl() ?: return@launch
            restoreManualDelay() // last time's fine tuning for this subtitle file
            // A machine translation has its English's times: checked already, or nothing to check it by
            if (url == mtUrl) return@launch
            if (app.prefs.smartSync) smartSync(url)
        }
    }

    /** The subtitle file [url]: to the one inside the video, else to English; one already in time stays. */
    private fun smartSync(url: String) {
        if (syncRefs().isNotEmpty()) autoSync(check = true, fileUrl = url)
        else if (server.features.subtitleSearch) syncToEnglish(null, fileUrl = url, auto = true)
    }

    private var autoSubTried: String? = null

    /**
     * Setting "automatic subtitles": no subtitle in the subtitle language -> the autopilot (a human one that
     * fits the film, else a translation). One prepared ahead (next episode) shows at once; an older
     * translation first looks for a human subtitle again (upgrade).
     */
    private fun autoDownloadSub(p: MediaVersion) {
        val m = item ?: return
        if (!app.prefs.autoDownloadSub || !server.features.subtitleSearch || autoSubTried == m.id) return
        autoSubTried = m.id
        val lang = app.prefs.subLang
        val want = TrackMatcher.language(lang)
        if (p.subtitles.any { TrackMatcher.language(it.languageCode ?: it.language) == want }) return
        val saved = pilot.savedMachine(m, lang)
        if (saved != null && System.currentTimeMillis() - saved.at < 6 * 3_600_000L) { showMachine(saved.outcome(), lang); return }
        runPilot(lang, human = true, quiet = true)
    }

    /** Whether a release name mentions the movie or show (a word of 3+ letters, or digits, from its title). */
    private fun sameTitle(m: Item, release: String): Boolean {
        val title = (if (m.type == ItemType.Episode) m.showTitle else m.title) ?: return true
        fun words(t: String) = t.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 || it.any(Char::isDigit) }
        val want = words(title).filter { it !in setOf("the", "and", "you", "are", "me") }.ifEmpty { words(title) }
        if (want.isEmpty()) return true
        val have = words(release).toSet()
        return want.any { it in have }
    }

    /** Track lists for the side panel: server names when they line up with the engine's tracks. */
    private fun refreshTracks() {
        val eng = engine ?: return
        val p = part
        val engAudio = eng.audioTracks
        val audioNames = p?.let { pairs(serverAudio(it), engAudio) }.orEmpty().associate { (s, e) -> e.id to streamLabel(s) }
        ui.audioTracks.value = engAudio.map { t -> t.id to (audioNames[t.id] ?: t.name) }
        ui.audioId.value = eng.audioTrack
        val real = eng.subtitleTracks
        val matched = p?.let { pairs(serverSubs(it), real) }.orEmpty()
        val subNames = matched.associate { (s, e) -> e.id to streamLabel(s) }.toMutableMap()
        // Our translated file has no server track: name it before the rest pair up
        if (mtUrl != null && eng.selectedSubtitleUrl == mtUrl) subNames[eng.subtitleTrack] = getString(R.string.mt_track, SubLangs.name(mtLang))
        // Side-loaded files reach Media3 as "x-media3-cues" with no language: the rest pair up in order
        // (both lists are embedded first, then the server's files)
        // The selected side file is known by its URL: name it from that server file, not by order
        // (Leverage S1E3: a downloaded Hebrew file was named "English (SRT)" after an embedded track Media3 does not list)
        val selUrl = eng.selectedSubtitleUrl?.substringBefore('?')
        val bySel = p?.subtitles?.firstOrNull { it.external && server.subtitleUrl(it)?.substringBefore('?') == selUrl && selUrl != null }
        if (bySel != null && eng.subtitleTrack !in subNames) subNames[eng.subtitleTrack] = streamLabel(bySel)
        val freeServer = p?.let { serverSubs(it) }.orEmpty().filter { s -> matched.none { it.first.id == s.id } && s.id != bySel?.id }
        real.filter { it.id !in subNames }.zip(freeServer).forEach { (e, s) -> subNames[e.id] = streamLabel(s) }
        ui.subTracks.value = listOf(PlaybackEngine.NONE to getString(R.string.player_subs_off)) + real.map { t ->
            t.id to (subNames[t.id] ?: t.name)
        }
        ui.subId.value = eng.subtitleTrack
    }

    private fun selectAudio(id: Int) {
        val eng = engine ?: return
        eng.selectAudio(id)
        ui.audioId.value = id
        val p = part ?: return
        if (!server.features.rememberTracks) return
        // Remember on the server only a track that was matched to one of its own
        pairs(serverAudio(p), eng.audioTracks).firstOrNull { it.second.id == id }?.first
            ?.let { s -> lifecycleScope.launch { attempt { server.rememberAudio(p, s) } } }
    }

    private fun selectSub(id: Int) {
        val eng = engine ?: return
        stopSync() // its offsets belong to the subtitle on screen now
        ui.syncBreaks.value = null; shiftedFrom = null
        eng.selectSubtitle(id)
        ui.subId.value = id
        val p = part ?: return
        if (!server.features.rememberTracks) return
        // Saving another choice would make the server delete a downloaded subtitle: it stays the remembered one
        if (p.subtitles.any { it.selected && it.temporary }) return
        val s = if (id == PlaybackEngine.NONE) null
            else pairs(serverSubs(p), eng.subtitleTracks).firstOrNull { it.second.id == id }?.first ?: return
        lifecycleScope.launch { attempt { server.rememberSubtitle(p, s) } }
    }

    /** Moves the shown delay (auto sync's offset here plus the manual part) by [deltaMs], within ±3 min. */
    private fun subDelay(deltaMs: Long) {
        val eng = engine ?: return
        val base = ui.subTotalMs() - ui.subDelayMs.value
        ui.subDelayMs.value = (ui.subDelayMs.value + deltaMs).coerceIn(-MAX_SUB_DELAY_MS - base, MAX_SUB_DELAY_MS - base)
        eng.setSubtitleDelay(ui.subDelayMs.value)
        saveManualDelay()
    }

    /** Back to the file's own timing: drops auto sync's sections and the manual delay. */
    private fun resetSubDelay() {
        val eng = engine ?: return
        stopSync()
        ui.syncBreaks.value = null; eng.setSubtitleSections(null)
        shiftedFrom?.let { eng.addSubtitle(it, select = true) }; shiftedFrom = null
        ui.subDelayMs.value = 0; eng.setSubtitleDelay(0)
        saveManualDelay()
        ui.panelItems.value = delayItems()
    }

    // ---- Side panels: rows built here, highlight index moved by the remote ----

    private fun buildTracksPanel() {
        refreshTracks()
        ui.panelTitle.value = getString(R.string.audio_and_subs)
        ui.panelItems.value = buildList {
            add(PanelItem.Header(getString(R.string.audio)))
            ui.audioTracks.value.forEach { (id, name) ->
                add(PanelItem.Choice(name, ui.audioId.value == id) { selectAudio(id); buildTracksPanel() })
            }
            if (ui.routeLabel.value.isNotEmpty()) add(PanelItem.Note(ui.routeLabel.value))
            add(PanelItem.Header(getString(R.string.subtitles)))
            ui.subTracks.value.forEach { (id, name) ->
                add(PanelItem.Choice(name, ui.subId.value == id) { selectSub(id); buildTracksPanel() })
            }
            // Sleep timer and night mode only when turned on in Settings > Player
            if (app.prefs.sleepTimerOption) {
                add(PanelItem.Header(getString(R.string.sleep_timer)))
                listOf(0, 15, 30, 60, 90, SLEEP_END).forEach { min ->
                    val label = when (min) {
                        0 -> getString(R.string.off)
                        SLEEP_END -> getString(R.string.sleep_end_item)
                        else -> getString(R.string.minutes_n, min)
                    }
                    val left = if (min == sleepMinutes && min > 0) getString(R.string.sleep_left, ((sleepAt - System.currentTimeMillis()) / 60_000 + 1).toInt()) else null
                    add(PanelItem.Choice(label, min == sleepMinutes, left) { setSleep(min); buildTracksPanel() })
                }
            }
            if (app.prefs.nightOption) {
                add(PanelItem.Header(getString(R.string.night_mode)))
                listOf(true to R.string.on, false to R.string.off).forEach { (on, label) ->
                    add(PanelItem.Choice(getString(label), app.prefs.nightMode == on) {
                        app.prefs.nightMode = on
                        engine?.setNightMode(nightOn())
                        buildTracksPanel()
                    })
                }
                if (route != AudioRoute.DecodePcm || engine?.setNightMode(nightOn()) != true)
                    add(PanelItem.Note(getString(R.string.night_mode_passthrough)))
            }
            // Stats on screen all the time (file, decoders, CPU, memory): for files that play oddly
            add(PanelItem.Header(getString(R.string.stats_overlay)))
            for (on in listOf(true, false)) add(PanelItem.Choice(getString(if (on) R.string.on else R.string.off), app.prefs.statsOverlay == on) {
                app.prefs.statsOverlay = on
                if (on) startStats() else stopStats()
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

    // ---- Subtitles button (PM4K style): a small menu above the button ----

    private fun openSubMenu() {
        hideJob?.cancel()
        refreshTracks()
        ui.panelTitle.value = ""
        ui.panelItems.value = buildList {
            if (server.features.subtitleSearch) add(PanelItem.Choice(getString(R.string.subs_download), false) { openSubSearch(app.prefs.subLang) })
            if (engine?.canDelaySubtitles == true) {
                add(PanelItem.Choice(getString(R.string.sub_delay), false) { openDelay() })
                // Only with a subtitle inside the file to sync against (user's call, 2026-12-09)
                if (syncRefs().isNotEmpty()) add(PanelItem.Choice(getString(R.string.sync_auto), false) { autoSync() })
                // None inside the file: time it by a downloaded English subtitle
                else if (server.features.subtitleSearch) add(PanelItem.Choice(getString(R.string.sync_en), false) { openEnSync() })
            }
            add(PanelItem.Choice(getString(R.string.subs_prev), false) { cycleSub(-1) })
            add(PanelItem.Choice(getString(R.string.subs_next), false) { cycleSub(1) })
            add(PanelItem.Choice(getString(R.string.subs_disable), false) { selectSub(PlaybackEngine.NONE); ui.toast(getString(R.string.subs_off_toast)) })
        }
        if (ui.panel.value != "submenu") ui.panelIndex.value = 0
        ui.panel.value = "submenu"
    }

    /** Previous / next subtitle track (wraps around), with its name as a notice; the menu stays open. */
    private fun cycleSub(d: Int) {
        refreshTracks()
        val list = ui.subTracks.value.filter { it.first != PlaybackEngine.NONE }
        if (list.isEmpty()) { ui.toast(getString(R.string.subs_none)); return }
        val i = list.indexOfFirst { it.first == ui.subId.value }
        val next = if (i < 0) (if (d > 0) list.first() else list.last()) else list[(i + d + list.size) % list.size]
        selectSub(next.first)
        ui.toast(next.second)
    }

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

    // ---- Auto sync: subtitle lines aligned to a subtitle inside the file (core/RefSync) ----

    private var syncJob: kotlinx.coroutines.Job? = null

    private fun stopSync() {
        if (syncJob?.isActive != true) return
        syncJob?.cancel(); clearSyncRing()
    }

    /** The engine's subtitle file was deleted on the server: put back the one the server has selected now. */
    private fun reloadServerSubtitle() {
        val m = item ?: return
        stopSync()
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

    /** Subtitles inside the file to sync against (none: no auto sync). */
    private fun syncRefs(): List<Track> {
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
    private fun autoSync(check: Boolean = false, fileUrl: String? = null) {
        if (syncJob?.isActive == true) return
        val m = item ?: return; val p = part ?: return; val eng = engine ?: return
        if (ui.panel.value == "submenu") closePanel()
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
            if (ui.panel.value == "subdelay") ui.panelItems.value = delayItems()
        }
    }

    /** The selected subtitle's file on the server (downloaded or side file); null: one inside the video. */
    private fun currentSubUrl(): String? {
        val p = part ?: return null; val eng = engine ?: return null
        // The engine knows its side file; otherwise match server and engine tracks
        return eng.selectedSubtitleUrl ?: pairs(serverSubs(p), eng.subtitleTracks)
            .firstOrNull { it.second.id == ui.subId.value }?.first?.takeIf { it.external }?.let { server.subtitleUrl(it) }
    }

    /** A subtitle file's text. The server keeps one downloaded subtitle per item: if this one was replaced
     *  meanwhile, the one it has selected now. */
    private suspend fun readSub(m: Item, url: String): String? =
        withContext(Dispatchers.IO) { runCatching { java.net.URL(url).readText() }.getOrNull() }
            ?: attempt { server.item(m.id) }?.version?.subtitles?.firstOrNull { it.external && it.selected }
                ?.let { server.subtitleUrl(it) }
                ?.let { u -> withContext(Dispatchers.IO) { runCatching { java.net.URL(u).readText() }.getOrNull() } }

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

    private fun saveManualDelay() {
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
    private fun restoreManualDelay() {
        val eng = engine ?: return
        val d = savedManualDelay()
        if (d != 0L && ui.subDelayMs.value != d) { ui.subDelayMs.value = d; eng.setSubtitleDelay(d) }
    }

    /** "Sync to English": automatic first, then every English result to pick by hand. */
    private fun openEnSync() {
        val m = item ?: return
        if (currentSubUrl() == null) { closePanel(); syncNotice(getString(R.string.sync_need_external), failed = true); return }
        ui.panelTitle.value = getString(R.string.sync_en)
        ui.panelItems.value = listOf(PanelItem.Note(getString(R.string.sub_searching)))
        ui.panelIndex.value = 0
        ui.panel.value = "enref"
        lifecycleScope.launch {
            val r = enResults ?: attempt { server.searchSubtitles(m, "en") }?.let {
                RefPick.rank(it, part?.file, m.parentIndex, m.index) }.also { enResults = it }
            if (item?.id != m.id || ui.panel.value != "enref") return@launch
            val used = loadEnRef(m.id)?.first
            ui.panelItems.value = buildList {
                add(PanelItem.Choice(used?.let { getString(R.string.sync_en_now, it) } ?: "", false,
                    getString(R.string.sync_en_auto)) { syncToEnglish(null) })
                if (r.isNullOrEmpty()) add(PanelItem.Note(getString(R.string.sub_none_found)))
                r.orEmpty().forEach { s ->
                    val head = listOfNotNull(if (s.perfectMatch) getString(R.string.sync_en_hash) else null,
                        getString(R.string.sub_score, s.provider ?: "", s.score), if (s.name == used) "✓" else null).joinToString(" · ")
                    add(PanelItem.Choice(s.name, s.name == used, head) { syncToEnglish(s) })
                }
            }
            ui.panelIndex.value = firstSelectable()
        }
    }

    /**
     * Times the selected subtitle by an English one downloaded for the purpose ([pick], or automatic:
     * up to [RefPick.MAX_TRIES] results; [check]: only the choice saved for this item; [auto]: that choice,
     * else a new one). A subtitle already in time is left as it is by [check] and [auto]. The server keeps one downloaded subtitle
     * per item, so each English download replaces the user's; it is downloaded again at the end
     * (same [SubtitleResult.sourceKey]). The engine keeps showing the text it already has.
     */
    private fun syncToEnglish(pick: SubtitleResult?, check: Boolean = false, fileUrl: String? = null, auto: Boolean = false) {
        if (syncJob?.isActive == true || subBusy) return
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
                // The saved choice only for the check after a download (no downloads there); "Automatic" in
                // the menu chooses again: a hand pick saved earlier was wrong once (10834, 2026-12-10)
                syncStep(0.25f)
                if (check || auto) loadEnRef(m.id)?.let { c ->
                    offs = match(c.second)
                    syncStep(0.8f)
                    if (offs != null) chosen = c
                }
                if (offs == null && check) error("cached English reference does not match")
                if (offs == null) {
                    val cands = if (pick != null) listOf(pick) else (enResults ?: attempt { server.searchSubtitles(m, "en") }
                        ?.let { RefPick.rank(it, part?.file, m.parentIndex, m.index) }?.also { enResults = it })
                        .orEmpty().take(RefPick.MAX_TRIES)
                    if (cands.isEmpty()) error("no English results")
                    val trials = mutableListOf<RefPick.Trial>()
                    val got = mutableListOf<List<LongRange>?>()
                    try {
                        for ((i, c) in cands.withIndex()) {
                            ui.syncStatus.value = getString(R.string.sync_en_running, i + 1, cands.size)
                            syncStep(0.25f + 0.55f * i / cands.size)
                            val t = attempt { server.downloadSubtitle(m, c) }
                            val times = t?.let { server.subtitleUrl(it) }
                                ?.let { u -> withContext(Dispatchers.IO) { runCatching { java.net.URL(u).readText() }.getOrNull() } }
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
    private fun syncNotice(text: String, failed: Boolean = false, warn: Boolean = false) {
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
    private fun syncStep(f: Float) {
        syncNoticeJob?.cancel()
        ui.syncDone.value = false; ui.syncFailed.value = false
        ui.syncProgress.value = maxOf(f, ui.syncProgress.value ?: 0f)
    }

    private fun clearSyncRing() {
        ui.syncStatus.value = null; ui.syncFailed.value = false; ui.syncProgress.value = null; ui.syncDone.value = false
        ui.syncBlue.value = false; ui.syncWarn.value = false
    }

    /** "-3.768s", kept left to right inside Hebrew text. */
    private fun delayText(ms: Long) = "\u2066%+.3fs\u2069".format(ms / 1000f)

    /** The subtitle's own file while a shifted copy of it is shown (engines without sections). */
    private var shiftedFrom: String? = null

    /**
     * Offsets per line -> breakpoints for the engine. When the engine cannot draw sections for this track,
     * it gets a copy of the subtitle with the times moved (a plain delay can only hold one offset).
     */
    private fun applySections(eng: PlaybackEngine, cues: List<LongRange>, offs: LongArray, text: String, url: String,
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
        if (ui.panel.value == "subdelay") ui.panelItems.value = delayItems()
    }

    // ---- Online subtitle search, in the side panel ----

    private var subLang = ""
    private var subResults: List<SubtitleResult>? = null
    private var subStatus: String? = null
    private var subJob: Job? = null
    private var subBusy = false

    private fun openSubSearch(lang: String) {
        val m = item ?: return
        if (subBusy) return
        subLang = lang; subResults = null; subStatus = getString(R.string.sub_searching)
        ui.panel.value = "subsearch"
        buildSubPanel()
        subJob?.cancel()
        subJob = lifecycleScope.launch {
            val r = attempt { server.searchSubtitles(m, lang) }.orEmpty()
            if (subLang != lang || ui.panel.value != "subsearch") return@launch
            subResults = r
            val shown = SubMatch.arrange(m, r, app.prefs.otherSubs)
            subStatus = when {
                r.isEmpty() -> getString(R.string.sub_none_found)
                shown.isEmpty() -> getString(R.string.sub_only_other, r.size)
                else -> null
            }
            buildSubPanel()
            ui.panelIndex.value = firstSelectable()
        }
    }

    private fun buildSubPanel() {
        // Language in the title; ‹ › anywhere in the dialog changes it
        ui.panelTitle.value = getString(R.string.subs_download_title, SubLangs.name(subLang))
        ui.panelItems.value = buildList {
            val m = item
            // Hebrew: machine translation of an English subtitle, on the device
            if (m != null && app.translator.supports(subLang)) add(PanelItem.Choice(getString(
                if (pilot.savedMachine(m, subLang) != null) R.string.mt_option_saved else R.string.mt_option_detail), false,
                getString(R.string.mt_option)) { machineTranslate() })
            subStatus?.let { add(PanelItem.Note(it)) }
            subResults?.let { rs -> if (m == null) rs.map { it to false } else SubMatch.arrange(m, rs, app.prefs.otherSubs) }
                ?.forEach { (r, other) ->
                    val head = listOfNotNull(getString(R.string.sub_score, r.provider ?: "", r.score),
                        if (r.hearingImpaired) "SDH" else null, if (other) getString(R.string.sub_other_title) else null).joinToString(" · ")
                    add(PanelItem.Choice(r.name, false, head, dim = other) { downloadSub(r) })
                }
        }
    }

    // ---- Subtitle autopilot and machine translation (SubPilot) ----

    private val pilot by lazy { SubPilot(server, app.store, app.translator) }

    /** The translated file in the engine, and its language, to name its track. */
    private var mtUrl: String? = null
    private var mtLang = ""

    /** The ring for the autopilot's stages; blue from the translation on. */
    private fun pilotStep(lang: String) = SubPilot.Step { s, f, i, n ->
        runOnUiThread {
            if (s == SubPilot.Stage.Model || s == SubPilot.Stage.Translate) ui.syncBlue.value = true
            ui.syncStatus.value = when (s) {
                SubPilot.Stage.Reference -> getString(R.string.pilot_ref)
                SubPilot.Stage.English -> getString(R.string.pilot_english, i, n)
                SubPilot.Stage.Human -> getString(R.string.pilot_human, SubLangs.name(lang), i, n)
                SubPilot.Stage.Model -> getString(R.string.mt_model_get)
                SubPilot.Stage.Translate -> getString(R.string.mt_running, (f * 100).toInt())
                SubPilot.Stage.Restore -> getString(R.string.sync_en_restoring)
            }
            syncStep(when (s) {
                SubPilot.Stage.Reference -> 0.05f
                SubPilot.Stage.English -> 0.1f + 0.15f * f
                SubPilot.Stage.Human -> 0.3f + 0.2f * f
                SubPilot.Stage.Model -> 0.5f
                SubPilot.Stage.Translate -> 0.5f + 0.45f * f
                SubPilot.Stage.Restore -> 0.97f
            })
        }
    }

    /** The autopilot on the playing item in [lang]; [human] false: translation only (the menu's choice). */
    private fun runPilot(lang: String, human: Boolean, quiet: Boolean) {
        val m = item ?: return; val p = part ?: return
        if (subBusy || syncJob?.isActive == true) return
        subBusy = true
        stopSync()
        syncJob = lifecycleScope.launch {
            clearSyncRing(); syncStep(0.02f)
            val started = System.currentTimeMillis()
            val out = try {
                pilot.run(m, p, lang, pilotStep(lang), human = human)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("BingePilot", "subtitle autopilot failed: $e"); null
            } finally {
                subBusy = false
            }
            if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "autopilot $lang: ${out?.javaClass?.simpleName} in ${System.currentTimeMillis() - started}ms")
            attempt { server.item(m.id) }?.let { fresh -> if (item?.id == m.id) { item = fresh; part = fresh.version } }
            if (item?.id != m.id || engine == null) return@launch
            applyOutcome(lang, out, quiet)
        }
    }

    private fun applyOutcome(lang: String, out: SubPilot.Outcome?, quiet: Boolean) {
        val eng = engine ?: return
        when (out) {
            is SubPilot.Outcome.Human -> {
                ui.syncBlue.value = false
                val url = server.subtitleUrl(out.track) ?: return
                // Only files the server still has (the tries replaced each other)
                val keep = part?.subtitles.orEmpty().filter { it.external }.mapNotNull { server.subtitleUrl(it) }.toSet()
                mtUrl = null; shiftedFrom = null; ui.syncBreaks.value = null
                eng.addSubtitle(url, select = true, codec = out.track.codec, keep = keep + url)
                refreshTracks()
                val offs = out.offsets
                if (offs != null && !RefSync.inSync(offs)) applySections(eng, out.cues, offs, out.text, url)
                syncNotice(getString(R.string.pilot_human_ok, out.name))
                // Nothing to check it against here: smart sync tries English, after this job
                if (offs == null && app.prefs.smartSync && eng.canDelaySubtitles) window.decorView.post { smartSync(url) }
            }
            is SubPilot.Outcome.Machine -> showMachine(out, lang)
            SubPilot.Outcome.NoHuman -> if (quiet) clearSyncRing() else syncNotice(getString(R.string.pilot_none), failed = true)
            SubPilot.Outcome.NoEnglish -> syncNotice(getString(R.string.mt_no_source), failed = true)
            null -> syncNotice(getString(R.string.mt_error), failed = true)
        }
    }

    /** A translated subtitle into the engine, selected; nothing on the server. */
    private fun showMachine(out: SubPilot.Outcome.Machine, lang: String) {
        val srt = out.srt
        val eng = engine ?: return
        val dir = java.io.File(cacheDir, "mt").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val f = java.io.File(dir, "mt-${System.currentTimeMillis()}.srt").apply { writeText(srt) }
        val url = android.net.Uri.fromFile(f).toString()
        mtUrl = url; mtLang = lang; shiftedFrom = null; ui.syncBreaks.value = null
        // Only files the server still has (an English download replaced the user's file meanwhile)
        val keep = part?.subtitles.orEmpty().filter { it.external }.mapNotNull { server.subtitleUrl(it) }.toSet()
        eng.addSubtitle(url, select = true, codec = "srt", keep = keep + url)
        refreshTracks()
        ui.syncBlue.value = true
        if (out.checked) syncNotice(getString(R.string.mt_done, out.from))
        else syncNotice(getString(R.string.mt_unchecked, out.from), warn = true)
    }

    /** The menu's "Machine translation from English" in the open list's language. */
    private fun machineTranslate() {
        closePanel()
        runPilot(subLang, human = false, quiet = false)
    }

    private var prefetched: String? = null

    /** Autopilot: 4 minutes before the end, the next episode's subtitle is prepared (no player needed). */
    private fun prefetchNext(t: Long) {
        val n = nextEp ?: return
        val len = lenMs
        if (!app.prefs.autoDownloadSub || !server.features.subtitleSearch || prefetched == n.id || len <= 0 ||
            t < len - 240_000 || t < 60_000) return
        prefetched = n.id
        val lang = app.prefs.subLang
        lifecycleScope.launch {
            val fresh = attempt { server.item(n.id) } ?: return@launch
            val v = fresh.version ?: return@launch
            if (v.subtitles.any { TrackMatcher.language(it.languageCode ?: it.language) == TrackMatcher.language(lang) }) return@launch
            val started = System.currentTimeMillis()
            val out = runCatching { pilot.run(fresh, v, lang, { _, _, _, _ -> }) }.getOrNull()
            if (BuildConfig.DEBUG) android.util.Log.d("BingePilot", "next episode ${n.id} prepared: ${out?.javaClass?.simpleName} in ${System.currentTimeMillis() - started}ms")
        }
    }

    private fun stepSubLang(d: Int) {
        val all = app.prefs.subLangs
        val i = all.indexOf(subLang).coerceAtLeast(0)
        openSubSearch(all[(i + d + all.size) % all.size])
    }

    /** Saves the subtitle on the server, adds it to the engine and selects it. */
    /** [quiet]: the automatic download; no dialog to update. */
    private fun downloadSub(r: SubtitleResult, quiet: Boolean = false) {
        val m = item ?: return
        if (subBusy) return
        subBusy = true
        stopSync(); ui.syncBreaks.value = null; shiftedFrom = null
        if (!quiet) { subStatus = getString(R.string.sub_downloading); buildSubPanel() }
        lifecycleScope.launch {
            val t = attempt { server.downloadSubtitle(m, r) }
            subBusy = false
            val eng = engine
            if (t == null || eng == null || item?.id != m.id) {
                if (!quiet && ui.panel.value == "subsearch") { subStatus = getString(R.string.sub_failed); buildSubPanel() }
                return@launch
            }
            // Fresh tracks, so the panel's names line up with the engine again
            attempt { server.item(m.id) }?.let { fresh -> if (item?.id == m.id) { item = fresh; part = fresh.version } }
            // The server deletes the subtitle this one replaces: keep only files it still has
            val keep = part?.subtitles.orEmpty().filter { it.external }.mapNotNull { server.subtitleUrl(it) }.toSet()
            val url = server.subtitleUrl(t)
            url?.let { eng.addSubtitle(it, select = true, codec = t.codec, keep = keep + it) }
            if (!quiet && ui.panel.value == "subsearch") closePanel()
            refreshTracks()
            // Setting: check the new file against the built-in subtitle; it is synced only if it is off
            // Smart sync: the new file is checked and synced if it is off
            if (url != null && app.prefs.smartSync && eng.canDelaySubtitles) smartSync(url)
        }
    }

    private fun openPanel(panel: String) {
        hideJob?.cancel()
        if (panel == "tracks") {
            buildTracksPanel()
            ui.panelIndex.value = ui.panelItems.value.indexOfFirst { it is PanelItem.Choice && it.selected }
                .takeIf { it >= 0 } ?: firstSelectable()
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

    private fun selectable(i: Int) = ui.panelItems.value.getOrNull(i).let {
        it is PanelItem.Choice || it is PanelItem.Delay || it is PanelItem.Episode || it is PanelItem.Stepper
    }
    private fun firstSelectable() = ui.panelItems.value.indices.firstOrNull { selectable(it) } ?: 0

    private fun movePanel(d: Int) {
        var i = ui.panelIndex.value + d
        while (i in ui.panelItems.value.indices && !selectable(i)) i += d
        if (i in ui.panelItems.value.indices) ui.panelIndex.value = i
    }

    private fun activatePanel() {
        when (val it = ui.panelItems.value.getOrNull(ui.panelIndex.value)) {
            is PanelItem.Choice -> it.run()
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
            "submenu", "subsearch", "subdelay", "enref" -> Btn.Subs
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
        Btn.Subs -> openSubMenu()
    }

    /**
     * Intro/credits markers, per settings: a skip button, or ("auto") the same button counting down
     * [Prefs.skipCountdown] seconds of playback before skipping; pressing it cancels the auto skip.
     * [Prefs.skipEarly] brings the button up 2s before the marker.
     */
    private fun checkMarkers(t: Long) {
        val m = item ?: return
        val lead = if (app.prefs.skipEarly) EARLY_MS else 0L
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
        // A button that appears takes the remote's focus (user's call, 2026-12-10): OK presses it, also with
        // the controls on screen, where focus sat on Play or the bar and OK paused instead
        if (ui.skip.value != label) ui.focus.value = Focus.Skip
        ui.skip.value = label
        if (mode != "auto" || cancelledFor == mk.startMs) { ui.skipLeft.value = null; return }
        if (countdownFor != mk.startMs) { countdownFor = mk.startMs; countdownFrom = t }
        val total = app.prefs.skipCountdown * 1000L
        val left = (total - (t - countdownFrom)).coerceAtMost(total)
        if (left <= 0) {
            autoSkipped = mk.startMs; countdownFor = -1
            ui.skip.value = null; ui.skipLeft.value = null
            skipPast(mk)
            return
        }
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
        syncJob?.cancel(); clearSyncRing()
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
                        (if (ui.subTotalMs() != 0L) " · delay ${delayText(ui.subTotalMs())}" else "") +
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
                ui.panel.value == "subsearch" && !subBusy && code == KeyEvent.KEYCODE_DPAD_LEFT -> stepSubLang(-1)
                ui.panel.value == "subsearch" && !subBusy && code == KeyEvent.KEYCODE_DPAD_RIGHT -> stepSubLang(1)
                cur is PanelItem.Stepper && code == KeyEvent.KEYCODE_DPAD_LEFT -> cur.step(-1)
                cur is PanelItem.Stepper && code == KeyEvent.KEYCODE_DPAD_RIGHT -> cur.step(1)
                code == KeyEvent.KEYCODE_BACK -> if (ui.panel.value in setOf("subsearch", "enref") && !subBusy) openSubMenu() else closePanel()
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
     * player window closed, 60 again), about 1s of black each, and the player ran on for 2s (2026-12-09).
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
        super.onDestroy()
    }

    /**
     * runCatching that lets cancellation through. A cancelled switch or restart that swallowed
     * it went on to start a second player that was never released.
     */
    private inline fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.w("BingePilot", "player call failed: $e")
        null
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
    private fun subLift() = if (ui.overlay.value && (ui.panel.value == null || ui.panel.value == "submenu")) OSD_SUB_LIFT else 0f

    companion object {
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
        private const val EARLY_MS = 2_000L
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
    /** The ring shows machine translation (blue). */
    val syncBlue = mutableStateOf(false)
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

    fun toast(text: String, ms: Long = 2500) { osd.value = text; osdMs = ms; osdSeqState.value = ++osdSeq }
}
