package app.playlon.player

import app.playlon.data.WatchNext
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
import app.playlon.BuildConfig
import app.playlon.R
import app.playlon.ui.muteUiSounds
import app.playlon.ui.streamLabel
import app.playlon.ui.LocalServer
import app.playlon.app
import app.playlon.data.Locales
import app.playlon.diag.Caps
import app.playlon.diag.Mem
import app.playlon.core.AudioPolicy
import app.playlon.core.AudioRoute
import app.playlon.core.Bitstream
import app.playlon.core.Item
import app.playlon.core.ItemType
import app.playlon.core.MarkerType
import app.playlon.core.MediaServer
import app.playlon.core.MediaVersion
import app.playlon.core.PlayState
import app.playlon.core.SpeechSync
import app.playlon.core.StreamRequest
import app.playlon.core.StreamSource
import app.playlon.core.PreviewIndex
import app.playlon.core.SubtitleResult
import app.playlon.core.Track
import app.playlon.core.TrackMatcher
import app.playlon.data.SubLangs
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Player screen and logic, engine-neutral: the engine (VLC or Media3) lives only while an item
 * plays and is released on exit, so browsing memory stays low. The server is reached only
 * through [MediaServer].
 */
class PlayerActivity : ComponentActivity() {
    private var engine: PlaybackEngine? = null
    private var engineKind = EngineKind.Vlc
    private lateinit var videoHost: FrameLayout
    private lateinit var server: MediaServer
    private var item: Item? = null
    private var part: MediaVersion? = null
    private var route: AudioRoute = AudioRoute.DecodePcm
    private var tracksApplied = false
    // Refresh rate already matched for this item (from the server or the stream)
    private var fpsMatched = false
    private var retried = false
    private var videoConvert = false
    private var prevEp: Item? = null
    private var nextEp: Item? = null
    /** Shuffle: the play order (ids); previous/next follow it instead of the season. */
    private var queue: List<String> = emptyList()
    private var autoSkipped: Long = -1
    // Skip button: the marker it acts on, a running auto-skip countdown, and one the user cancelled
    private var skipMarker: app.playlon.core.Marker? = null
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
    private val transcodeSession by lazy { "playlon-" + app.prefs.clientId }
    private var reporter: Job? = null
    private var hideJob: Job? = null
    private var statsJob: Job? = null

    val ui = PlayerUi()

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Locales.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        queue = intent.getStringArrayListExtra(EXTRA_QUEUE).orEmpty()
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
        // No AV1 hardware on the Shield: software dav1d copes up to 1080p, above that the server converts
        videoConvert = canConvert && p.videoCodec == "av1" && app.prefs.av1Convert &&
            (p.height ?: 0) > 1080 && !Caps.hasHwDecoder("video/av01")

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
            verbose = BuildConfig.DEBUG)
        lateinit var eng: PlaybackEngine
        // Media3 decodes with Android's decoders, then FFmpeg; only if neither can (unexpected) the item plays in VLC
        var kind = EngineKind.of(app.prefs.engine)
        if (kind == EngineKind.Media3 && route == AudioRoute.DecodePcm && !Media3Engine.canDecodeAudio(audio?.codec)) kind = EngineKind.Vlc
        engineKind = kind
        eng = Engines.create(kind, this, videoHost, config) { e -> if (engine === eng) onEvent(e) }
        engine = eng
        eng.liftSubtitles(subLift())
        eng.setNightMode(app.prefs.nightMode && route == AudioRoute.DecodePcm)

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
        val qi = queue.indexOf(m.id)
        val stepping = m.type == ItemType.Episode || qi >= 0
        ui.buttons.value = buildList {
            // Balanced around Play: episodes list on the left, subtitles on the right
            if (m.type == ItemType.Episode) add(Btn.Episodes)
            add(Btn.Tracks); if (m.chapters.size > 1) add(Btn.Chapters); if (stepping) add(Btn.Prev)
            add(Btn.Play); add(Btn.Stop)
            if (stepping) add(Btn.Next)
            add(Btn.Subs)
        }
        ui.currentKey.value = m.id
        if (qi >= 0) lifecycleScope.launch {
            val p0 = queue.getOrNull(qi - 1)?.let { attempt { server.item(it) } }
            val n0 = queue.getOrNull(qi + 1)?.let { attempt { server.item(it) } }
            if (item?.id == m.id) { prevEp = p0; nextEp = n0 }
        } else if (m.type == ItemType.Episode) lifecycleScope.launch {
            attempt { server.adjacentEpisodes(m) }?.let { (p0, n0) ->
                if (item?.id == m.id) { prevEp = p0; nextEp = n0 }
            }
        }
        ui.durationMs.value = m.durationMs ?: p.durationMs ?: 0L
        ui.routeLabel.value = when (val r = route) {
            is AudioRoute.Passthrough -> "Passthrough ${r.format}"
            AudioRoute.DecodePcm -> "PCM (decoded)"
            AudioRoute.TranscodeAc3 -> "Server → AC3 5.1"
        } + (if (videoConvert) " · video converted by server" else "") +
            (if (engineKind != EngineKind.of(app.prefs.engine)) " · VLC (${audio?.codec?.uppercase()} not decodable by Media3)" else "")
        ui.videoLabel.value = listOfNotNull(p.videoResolution, p.videoCodec?.uppercase(),
            p.video?.let { if (it.dolbyVision) "DV" else if (it.isHdr10) "HDR10" else null }).joinToString(" ")

        showOverlay()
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
        if (BuildConfig.DEBUG) android.util.Log.d("Playlon", "play route=$route")
        eng.open(src, offsetMs, p.durationMs ?: 0)
        return src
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
            }
            is EngineEvent.Length -> if (e.ms > 0 && !transcoding) ui.durationMs.value = e.ms
            is EngineEvent.Buffering -> ui.buffering.value = e.on
            EngineEvent.Playing -> {
                retried = false // playing again: a later failure (e.g. session expired in a long pause) may retry too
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
                if (n != null && app.prefs.autoNext && sleepMinutes != SLEEP_END) switchTo(n) else finish()
            }
            EngineEvent.Error -> { ui.buffering.value = false; if (!retryTranscode()) ui.error.value = true }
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
    }

    private var autoSubTried: String? = null

    /** Setting: no subtitle in the chosen language -> download the best match in it; none found, nothing. */
    private fun autoDownloadSub(p: MediaVersion) {
        val m = item ?: return
        if (!app.prefs.autoDownloadSub || !server.features.subtitleSearch || autoSubTried == m.id) return
        autoSubTried = m.id
        val lang = app.prefs.subLang
        val want = TrackMatcher.language(lang)
        if (p.subtitles.any { TrackMatcher.language(it.languageCode ?: it.language) == want }) return
        lifecycleScope.launch {
            // Nobody checks an automatic pick: the provider's best score can be another title's release
            // (seen: "tell.me.you.love.me.s01e04" for an anime episode), so its name must share a title word
            val best = attempt { server.searchSubtitles(m, lang) }?.firstOrNull { sameTitle(m, it.name) } ?: return@launch
            if (item?.id == m.id) downloadSub(best, quiet = true)
        }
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
        // Side-loaded files reach Media3 as "x-media3-cues" with no language: the rest pair up in order
        // (both lists are embedded first, then the server's files)
        val freeServer = p?.let { serverSubs(it) }.orEmpty().filter { s -> matched.none { it.first.id == s.id } }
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
        ui.syncBreaks.value = null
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
    }

    /** Back to the file's own timing: drops auto sync's sections and the manual delay. */
    private fun resetSubDelay() {
        val eng = engine ?: return
        stopSync()
        ui.syncBreaks.value = null; eng.setSubtitleSections(null)
        ui.subDelayMs.value = 0; eng.setSubtitleDelay(0)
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
            add(PanelItem.Header(getString(R.string.night_mode)))
            val canNight = route == AudioRoute.DecodePcm && engine?.setNightMode(app.prefs.nightMode && route == AudioRoute.DecodePcm) == true
            listOf(true to R.string.on, false to R.string.off).forEach { (on, label) ->
                add(PanelItem.Choice(getString(label), app.prefs.nightMode == on) {
                    app.prefs.nightMode = on
                    engine?.setNightMode(on && route == AudioRoute.DecodePcm)
                    buildTracksPanel()
                })
            }
            if (!canNight) add(PanelItem.Note(getString(R.string.night_mode_passthrough)))
        }
    }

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
            finish()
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
                add(PanelItem.Choice(getString(R.string.sync_auto), false) { autoSync() })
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

    // ---- Auto sync: subtitle lines aligned to the speech in the audio (core/SpeechSync) ----

    private var syncJob: kotlinx.coroutines.Job? = null

    private fun stopSync() {
        if (syncJob?.isActive != true) return
        syncJob?.cancel(); ui.syncStatus.value = null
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
            val keep = subs.mapNotNull { server.subtitleUrl(it) }.toSet()
            val cur = subs.firstOrNull { it.selected } ?: subs.lastOrNull() ?: return@launch
            server.subtitleUrl(cur)?.let { eng.addSubtitle(it, select = true, codec = cur.codec, keep = keep) }
        }
    }

    /**
     * [check]: started by itself after a download; a file already in time ([SpeechSync.inSync])
     * is left as it is. [fileUrl]: the file just added, before the engine reports it.
     */
    private fun autoSync(check: Boolean = false, fileUrl: String? = null) {
        if (syncJob?.isActive == true) return
        val m = item ?: return; val p = part ?: return; val eng = engine ?: return
        if (ui.panel.value == "submenu") closePanel()
        // Needs the subtitle as a file from the server (downloaded or side file), not one inside the video
        // The engine knows its side file; otherwise match server and engine tracks
        val url = fileUrl ?: eng.selectedSubtitleUrl ?: pairs(serverSubs(p), eng.subtitleTracks)
            .firstOrNull { it.second.id == ui.subId.value }?.first?.takeIf { it.external }?.let { server.subtitleUrl(it) }
        if (url == null) { syncNotice(getString(R.string.sync_need_external), failed = true); return }
        val dur = p.durationMs ?: 0L
        if (dur < 4 * 60_000) { syncNotice(getString(R.string.sync_failed), failed = true); return }
        syncJob = lifecycleScope.launch {
            val running = if (check) R.string.sync_checking else R.string.sync_running
            ui.syncStatus.value = getString(running, 0); ui.syncFailed.value = false
            var last: LongArray? = null
            val started = System.currentTimeMillis()
            var applied = false
            try {
                                // The server keeps one downloaded subtitle per item: if this one was replaced
                // meanwhile, take the one it has selected now
                val text = withContext(Dispatchers.IO) { runCatching { java.net.URL(url).readText() }.getOrNull() }
                    ?: attempt { server.item(m.id) }?.version?.subtitles?.firstOrNull { it.external && it.selected }
                        ?.let { server.subtitleUrl(it) }
                        ?.let { u -> withContext(Dispatchers.IO) { runCatching { java.net.URL(u).readText() }.getOrNull() } }
                    ?: error("subtitle file not found")
                val cues = SpeechSync.cueTimes(text)
                if (cues.size < 20) error("too few line times in the subtitle (${cues.size})")
                val sync = SpeechSync.Sections(cues)
                // Start a little before the viewer, so their part is fixed first
                val from = (eng.timeMs - 2 * 60_000).coerceAtLeast(0)
                SubSync.listen(this@PlayerActivity, server, m, dur, from) { map, heard, final ->
                    val offs = withContext(Dispatchers.Default) { sync.update(map, final) }
                    withContext(Dispatchers.Main) {
                        if (item?.id != m.id || engine !== eng) return@withContext
                        val pct = (heard * 100 / dur).toInt().coerceIn(0, 100)
                        if (offs != null) { applySections(eng, cues, offs); applied = true; last = offs }
                        ui.syncStatus.value = if (applied) getString(R.string.sync_progress, pct, delayText(ui.subTotalMs()))
                            else getString(running, pct)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Playlon", "auto sync failed: $e")
            }
            if (BuildConfig.DEBUG) android.util.Log.d("Playlon", "auto sync applied=$applied in ${System.currentTimeMillis() - started}ms")
            if (item?.id != m.id || engine !== eng) return@launch
            val inSync = check && last?.let { SpeechSync.inSync(it) } == true
            if (inSync) { ui.syncBreaks.value = null; eng.setSubtitleSections(null) } // keep the file's own timing
            syncNotice(when {
                inSync -> getString(R.string.sync_in_time)
                applied -> getString(R.string.sync_done, delayText(ui.subTotalMs()))
                else -> getString(R.string.sync_failed)
            }, failed = !applied && !inSync)
            if (ui.panel.value == "subdelay") ui.panelItems.value = delayItems()
        }
    }

    private var syncNoticeJob: kotlinx.coroutines.Job? = null

    /** Last word of auto sync at the top of the screen, gone after a few seconds. */
    private fun syncNotice(text: String, failed: Boolean = false) {
        ui.syncStatus.value = text; ui.syncFailed.value = failed
        syncNoticeJob?.cancel()
        syncNoticeJob = lifecycleScope.launch {
            delay(if (failed) 10_000 else 4_000)
            if (ui.syncStatus.value == text) { ui.syncStatus.value = null; ui.syncFailed.value = false }
        }
    }

    /** "-3.768s", kept left to right inside Hebrew text. */
    private fun delayText(ms: Long) = "\u2066%+.3fs\u2069".format(ms / 1000f)

    /** Offsets per line -> breakpoints for the engine; an engine that cannot do sections gets the offset here. */
    private fun applySections(eng: PlaybackEngine, cues: List<LongRange>, offs: LongArray) {
        val breaks = mutableListOf<Pair<Long, Long>>()
        cues.forEachIndexed { i, c -> if (breaks.lastOrNull()?.second != offs[i]) breaks += c.first to offs[i] }
        if (BuildConfig.DEBUG) android.util.Log.d("Playlon", "sync sections " + breaks.filterIndexed { i, b -> i == 0 ||
            kotlin.math.abs(b.second - breaks[i - 1].second) > 300 }.joinToString { "${it.first / 1000}s:${it.second}" } + " (${breaks.size} changes)")
        // The sections carry the whole shift; the slider stays for fine tuning on top
        if (eng.setSubtitleSections(breaks)) {
            ui.syncBreaks.value = breaks
            if (ui.subDelayMs.value != 0L) { ui.subDelayMs.value = 0; eng.setSubtitleDelay(0) }
        } else {
            ui.syncBreaks.value = null
            val pos = eng.timeMs
            val near = cues.indices.minByOrNull { kotlin.math.abs(cues[it].first + offs[it] - pos) } ?: return
            ui.subDelayMs.value = offs[near]; eng.setSubtitleDelay(offs[near])
        }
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
            subStatus = if (r.isEmpty()) getString(R.string.sub_none_found) else null
            buildSubPanel()
            ui.panelIndex.value = firstSelectable()
        }
    }

    private fun buildSubPanel() {
        // Language in the title; ‹ › anywhere in the dialog changes it
        ui.panelTitle.value = getString(R.string.subs_download_title, SubLangs.name(subLang))
        ui.panelItems.value = buildList {
            subStatus?.let { add(PanelItem.Note(it)) }
            subResults?.forEach { r ->
                val head = listOfNotNull(getString(R.string.sub_score, r.provider ?: "", r.score),
                    if (r.hearingImpaired) "SDH" else null).joinToString(" · ")
                add(PanelItem.Choice(r.name, false, head) { downloadSub(r) })
            }
        }
    }

    private fun stepSubLang(d: Int) {
        val all = SubLangs.ordered(app.prefs.subLang)
        val i = all.indexOf(subLang).coerceAtLeast(0)
        openSubSearch(all[(i + d + all.size) % all.size])
    }

    /** Saves the subtitle on the server, adds it to the engine and selects it. */
    /** [quiet]: the automatic download; no dialog to update. */
    private fun downloadSub(r: SubtitleResult, quiet: Boolean = false) {
        val m = item ?: return
        if (subBusy) return
        subBusy = true
        stopSync(); ui.syncBreaks.value = null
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
            // Setting: check the new file against the speech; it is synced only if it is off
            if (url != null && app.prefs.syncAfterDownload && eng.canDelaySubtitles) autoSync(check = true, fileUrl = url)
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
        if (panel == "chapters") {
            val cur = currentChapter()
            ui.panelTitle.value = getString(R.string.chapters)
            ui.panelItems.value = m.chapters.map { PanelItem.Chapter(it, chapterTitle(it), it == cur) }
            ui.panelIndex.value = m.chapters.indexOf(cur).coerceAtLeast(0)
            ui.panel.value = panel
            return
        }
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
        it is PanelItem.Choice || it is PanelItem.Delay || it is PanelItem.Episode || it is PanelItem.Stepper || it is PanelItem.Chapter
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
            is PanelItem.Chapter -> { closePanel(); seekTo(it.c.startMs) }
            else -> {}
        }
    }

    private fun closePanel() {
        val was = ui.panel.value
        ui.panel.value = null
        ui.focus.value = Focus.Button(when (was) {
            "episodes" -> Btn.Episodes; "chapters" -> Btn.Chapters
            "submenu", "subsearch", "subdelay" -> Btn.Subs
            else -> Btn.Tracks
        })
        showOverlay(keepFocus = true)
    }

    private var mediaHeld = -1
    private var toastJob: Job? = null

    private fun currentChapter(t: Long = posMs) = item?.chapters?.lastOrNull { it.startMs <= t + 500 }

    private fun chapterTitle(c: app.playlon.core.Chapter) = c.title ?: getString(R.string.chapter_n, c.index)

    /** Long press on ⏪/⏩: start of this chapter (or the one before, near its start), or the next one. */
    private fun jumpChapter(d: Int): Boolean {
        val cs = item?.chapters?.takeIf { it.size > 1 } ?: return false
        val t = ui.scrubMs.value ?: posMs
        val target = if (d > 0) cs.firstOrNull { it.startMs > t + 1000 }
            else cs.lastOrNull { it.startMs < t - 3000 } ?: cs.first()
        target ?: return true
        scrubJob?.cancel(); ui.scrubMs.value = null; clearPreview()
        seekTo(target.startMs)
        ui.chapterToast.value = chapterTitle(target)
        toastJob?.cancel()
        toastJob = lifecycleScope.launch { delay(2500); ui.chapterToast.value = null }
        showOverlay(keepFocus = true)
        return true
    }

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
        Btn.Stop -> finish()
        Btn.Next -> next()
        Btn.Episodes -> openPanel("episodes")
        Btn.Chapters -> openPanel("chapters")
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
        ui.skip.value = if (intro != null) R.string.skip_intro else if (nextEp != null) R.string.next_episode else R.string.skip_credits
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
    private fun skipPast(mk: app.playlon.core.Marker) {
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
        tracksApplied = false; fpsMatched = false; retried = false; autoSkipped = -1
        countdownFor = -1; cancelledFor = -1; skipMarker = null; ui.skipLeft.value = null
        prevEp = null; nextEp = null
        ui.skip.value = null; ui.panel.value = null; ui.error.value = false
        ui.timeMs.value = 0; ui.subDelayMs.value = 0; ui.syncBreaks.value = null; ui.playing.value = false
        syncJob?.cancel(); ui.syncStatus.value = null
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

    /**
     * ←/→: a tap moves 10s. Held, it speeds up (10s, 30s, 60s steps), or with chapters
     * moves the scrub point chapter by chapter (the Shield remote has no ⏪/⏩ to hold).
     */
    private fun arrowScrub(d: Int, e: KeyEvent) {
        val cs = item?.chapters?.takeIf { it.size > 1 }
        if (cs == null || e.repeatCount == 0) { scrub(d * step(e)); return }
        if (e.repeatCount % CHAPTER_REPEAT != 1) return // first repeat, then one chapter every few repeats
        val t = ui.scrubMs.value ?: posMs
        val target = if (d > 0) cs.firstOrNull { it.startMs > t + 1000 } else cs.lastOrNull { it.startMs < t - 1000 }
        target ?: return
        scrub(target.startMs - t)
        ui.chapterToast.value = chapterTitle(target)
        toastJob?.cancel()
        toastJob = lifecycleScope.launch { delay(2500); ui.chapterToast.value = null }
    }

    /** Holding a direction speeds up: 10s, then 30s, then 60s steps. */
    private fun step(e: KeyEvent) = when { e.repeatCount > 12 -> 60_000L; e.repeatCount > 4 -> 30_000L; else -> 10_000L }

    private fun togglePause() {
        val eng = engine ?: return
        if (eng.isPlaying) eng.pause() else { eng.play(); showOverlay(keepFocus = true) }
    }

    /** Controls up; the hide timer restarts on every key and never runs while paused. */
    private fun showOverlay(sticky: Boolean = false, keepFocus: Boolean = false) {
        if (!ui.overlay.value && !keepFocus) ui.focus.value = Focus.Button(Btn.Play)
        ui.overlay.value = true
        hideJob?.cancel()
        if (!sticky) hideJob = lifecycleScope.launch {
            delay(5000)
            if (engine?.isPlaying == true && ui.panel.value == null && ui.scrubMs.value == null) ui.overlay.value = false
        }
    }

    private fun toggleStats() {
        if (statsJob != null) { statsJob?.cancel(); statsJob = null; ui.stats.value = null; return }
        statsJob = lifecycleScope.launch {
            while (true) {
                val st = engine?.stats()
                ui.stats.value = buildList {
                    add("Video: ${ui.videoLabel.value}")
                    add("Audio: ${ui.routeLabel.value}")
                    if (st != null) {
                        st.video?.let { add("Decoder: $it") }
                        // Media3 gets none from Matroska: then the file's own, from the server
                        val fileMbps = part?.bitrate?.takeIf { it > 0 }?.let { it / 1000f }
                        when {
                            st.bitrateMbps > 0f -> add("Bitrate: %.1f Mb/s".format(st.bitrateMbps))
                            fileMbps != null -> add("Bitrate: %.1f Mb/s (file)".format(fileMbps))
                        }
                        add("Frames: shown ${st.shownFrames} · dropped ${st.droppedFrames}")
                    }
                    add("Display: ${displayLine()}")
                    add("Memory (PSS): ${Mem.pssMb()} MB")
                }
                delay(1000)
            }
        }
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
        // ⏪/⏩ with chapters: a tap scrubs (on release), holding jumps a chapter
        if ((code == KeyEvent.KEYCODE_MEDIA_REWIND || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) &&
            (item?.chapters?.size ?: 0) > 1 && ui.panel.value == null && !ui.error.value) {
            val back = code == KeyEvent.KEYCODE_MEDIA_REWIND
            when {
                event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 -> mediaHeld = code
                event.action == KeyEvent.ACTION_DOWN && event.repeatCount == LONG_REPEAT && mediaHeld == code -> {
                    mediaHeld = -1; jumpChapter(if (back) -1 else 1)
                }
                event.action == KeyEvent.ACTION_UP && mediaHeld == code -> {
                    mediaHeld = -1; scrub(if (back) -30_000 else 60_000)
                }
            }
            return true
        }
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
        if (ui.error.value) { if (code == KeyEvent.KEYCODE_BACK) finish(); return }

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
                code == KeyEvent.KEYCODE_BACK -> if (ui.panel.value == "subsearch" && !subBusy) openSubMenu() else closePanel()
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
                code == KeyEvent.KEYCODE_BACK -> finish()
            }
            return
        }

        // Controls on screen
        showOverlay(keepFocus = true)
        val skipShown = ui.skip.value != null
        val f = ui.focus.value.let { if (it == Focus.Skip && !skipShown) Focus.Seek else it }
        val btns = ui.buttons.value
        when (code) {
            KeyEvent.KEYCODE_BACK -> { hideJob?.cancel(); ui.overlay.value = false }
            KeyEvent.KEYCODE_DPAD_UP -> ui.focus.value = when (f) {
                is Focus.Button -> Focus.Seek
                else -> if (skipShown) Focus.Skip else Focus.Seek
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> ui.focus.value = when (f) {
                Focus.Skip -> Focus.Seek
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
                is Focus.Button -> press(f.btn)
            }
        }
    }

    // Home button ends playback (keeps memory low). Not onStop: an HDMI mode switch also stops us.
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        finish()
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
        stopTranscodeAsync()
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
     * it went on to start a second LibVLC that was never released.
     */
    private inline fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.w("Playlon", "player call failed: $e")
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
        /** Sleep timer value: stop when this item ends. */
        const val SLEEP_END = -1
        /** Bottom OSD (gradient ~170dp of 540dp) as a fraction of the height. */
        const val OSD_SUB_LIFT = 0.24f
        /** First key repeat (after ~0.5s): a held ⏪/⏩ is a long press. */
        const val LONG_REPEAT = 1
        /** Subtitle delay limit, each way. */
        const val MAX_SUB_DELAY_MS = 180_000L
        /** Held ←/→ with chapters: one chapter per this many key repeats (~0.3s). */
        const val CHAPTER_REPEAT = 6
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

        private const val EXTRA_QUEUE = "queue"

        fun start(ctx: Context, itemId: String, offsetMs: Long) =
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java)
                .putExtra(EXTRA_KEY, itemId).putExtra(EXTRA_OFFSET, offsetMs))

        /** Plays [ids] in this order from the first, each from the start. */
        fun shuffle(ctx: Context, ids: List<String>) {
            if (ids.isEmpty()) return
            // Intent extras share a 1MB binder buffer: a few hundred ids is plenty for one evening
            val q = ArrayList(ids.take(MAX_QUEUE))
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java)
                .putExtra(EXTRA_KEY, q[0]).putExtra(EXTRA_OFFSET, 0L).putStringArrayListExtra(EXTRA_QUEUE, q))
        }
        private const val MAX_QUEUE = 300
    }
}

/** Observable state the Compose overlay draws. */
class PlayerUi {
    /** Auto-sync progress or result, shown in the delay bar. */
    val syncStatus = mutableStateOf<String?>(null)
    /** The status is a failure: the one sync message that should catch the eye. */
    val syncFailed = mutableStateOf(false)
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
    /** Chapter just jumped to, shown briefly above the bar. */
    val chapterToast = mutableStateOf<String?>(null)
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

    fun toast(text: String) { osd.value = text; osdSeqState.value = ++osdSeq }
}
