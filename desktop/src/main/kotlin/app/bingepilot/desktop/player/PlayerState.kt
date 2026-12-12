package app.bingepilot.desktop.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.Marker
import app.bingepilot.core.MarkerType
import app.bingepilot.core.MediaServer
import app.bingepilot.core.MediaVersion
import app.bingepilot.core.PlayState
import app.bingepilot.core.StreamRequest
import app.bingepilot.core.StreamSource
import app.bingepilot.core.Track
import app.bingepilot.core.TrackMatcher
import app.bingepilot.desktop.Container
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeoutOrNull

enum class Btn { Audio, Prev, Play, Next, Full, Subs }

sealed interface Focus {
    data object Skip : Focus
    data object Chapters : Focus
    data object Seek : Focus
    data class Button(val btn: Btn) : Focus
}

enum class Panel { Audio, Subtitles }

/** A line in a panel: a track (or "Off"), or the subtitle delay, changed with left/right. */
class PanelItem(val label: String, val selected: Boolean = false, val step: ((Int) -> Unit)? = null, val run: () -> Unit = {})

/**
 * One playing session, the desktop's PlayerActivity: server reporting, episodes, markers, tracks and the keys.
 * All on the UI thread. [onLeave] closes the player screen.
 */
class PlayerState(private val app: Container, private val server: MediaServer, private val firstId: String,
                  private val firstOffset: Long, private val onFullscreen: () -> Unit, private val onLeave: () -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
    private val session = "bingepilot-" + app.config.clientId
    private var engine: MpvEngine? = null
    private var version by mutableStateOf<MediaVersion?>(null)
    private var source: StreamSource? = null
    private var mpvTracks: List<MpvTrack> = emptyList()
    private var skipLogic = SkipLogic(emptyList(), SkipPrefs())
    private var loaded = false
    private var openedAt = 0L
    private var switchJob: Job? = null
    private var hideJob: Job? = null
    private var scrubJob: Job? = null
    private var toastJob: Job? = null
    private var seekTarget: Long? = null
    private var seekAt = 0L
    private var volume = 100
    private var left = false

    var item by mutableStateOf<Item?>(null); private set
    var timeMs by mutableLongStateOf(0L); private set
    var durationMs by mutableLongStateOf(0L); private set
    /** Where the seek bar stands while scrubbing; the player seeks once it settles. */
    var scrubMs by mutableStateOf<Long?>(null); private set
    var playing by mutableStateOf(false); private set
    var buffering by mutableStateOf(true); private set
    var error by mutableStateOf<String?>(null); private set
    var overlay by mutableStateOf(true); private set
    var focus by mutableStateOf<Focus>(Focus.Button(Btn.Play)); private set
    var skip by mutableStateOf<SkipButton?>(null); private set
    var panel by mutableStateOf<Panel?>(null); private set
    var panelIndex by mutableIntStateOf(0); private set
    var chapterSel by mutableIntStateOf(0); private set
    var nextEp by mutableStateOf<Item?>(null); private set
    private var prevEp: Item? = null
    var toast by mutableStateOf<String?>(null); private set
    private var subDelayMs by mutableLongStateOf(0L)

    val buttons: List<Btn> get() = Btn.entries.filter { it != Btn.Next || nextEp != null }

    /** The video window exists: start playing into it. */
    fun attach(hwnd: Long) {
        if (engine != null || left) return
        engine = try { MpvEngine(hwnd, ::onEvent) } catch (e: Throwable) { error = e.message ?: e.toString(); return }
        load(firstId, firstOffset)
        scope.launch { while (true) { delay(10_000); if (playing) report(PlayState.Playing) } }
    }

    private fun load(id: String, offset: Long) {
        val oldConverted = source?.converted == true
        source = null; loaded = false
        switchJob?.cancel()
        switchJob = scope.launch {
            // The session id is reused: the old conversion must end before a new one starts
            if (oldConverted) attempt { server.stopStream(session) }
            val m = attempt { server.item(id) }
            if (m == null) { fail("Could not load the item"); return@launch }
            item = m; version = m.version
            durationMs = m.version?.durationMs ?: m.durationMs ?: 0
            val c = app.config
            skipLogic = SkipLogic(m.markers, SkipPrefs(c["skipIntro"] ?: "button", c["skipCredits"] ?: "button",
                c["skipCountdown"]?.toIntOrNull() ?: 5, c["skipEarly"] == "true"))
            openStream(offset, convert = false)
            if (m.type == ItemType.Episode) attempt { server.adjacentEpisodes(m) }?.let { (p, n) -> prevEp = p; nextEp = n }
        }
    }

    private suspend fun openStream(offset: Long, convert: Boolean) {
        val m = item ?: return
        val v = version ?: return fail("No file to play")
        loaded = false; openedAt = offset; timeMs = offset
        // The PC decodes everything itself; the server converts only a file mpv can't play
        val src = attempt { server.stream(m, StreamRequest(v, offset, convert, convert, session)) }
            ?: return fail("The server did not answer")
        source = src
        engine?.open(src, offset, listOfNotNull(m.showTitle, m.title).joinToString(" · "))
        showOverlay()
    }

    private fun fail(text: String) { buffering = false; playing = false; error = text }

    private fun onEvent(e: MpvEvent) {
        when (e) {
            is MpvEvent.Time -> if (loaded) {
                // Stale times from before a jump: keep showing the target
                seekTarget?.let { if (kotlin.math.abs(e.ms - it) > 2000 && now() - seekAt < 5000) return; seekTarget = null }
                timeMs = e.ms
                val due = skipLogic.update(e.ms)
                showSkip(skipLogic.button)
                due?.let(::skipPast)
            }
            is MpvEvent.Length -> if (e.ms > 0 && source?.converted == false) durationMs = e.ms
            is MpvEvent.Buffering -> if (loaded) buffering = e.on
            is MpvEvent.Paused -> if (loaded && playing == e.on) {
                playing = !e.on
                report(if (e.on) PlayState.Paused else PlayState.Playing)
                showOverlay()
            }
            is MpvEvent.Tracks -> mpvTracks = e.list
            MpvEvent.Loaded -> {
                loaded = true; buffering = false; playing = true
                applyServerTracks()
                report(PlayState.Playing); showOverlay()
            }
            MpvEvent.Ended -> {
                // A dropped connection also ends the file: don't mark it watched
                if (durationMs > 0 && timeMs < durationMs * 9 / 10) { playbackFailed("The stream ended early"); return }
                report(PlayState.Stopped, durationMs)
                val n = nextEp
                if (n != null && app.config["autoNext"] != "false") switchTo(n, reported = true) else leave(reported = true)
            }
            is MpvEvent.Failed -> playbackFailed(e.reason)
        }
    }

    /** mpv could not play the file: once per item, the server converts it from where we were. */
    private fun playbackFailed(reason: String) {
        if (source?.converted != false || !server.features.serverConversion) return fail(reason)
        val at = timeMs.takeIf { it > 0 } ?: openedAt
        playing = false; buffering = true
        say("Can't play this file here: the server converts it")
        scope.launch { openStream(at, convert = true) }
    }

    // Tracks

    /** mpv's own track for each of the server's tracks inside the file, by the server's track id. */
    private fun inFile(tracks: List<Track>, type: String): Map<String, MpvTrack> {
        val mine = tracks.filter { !it.external }
        val theirs = mpvTracks.filter { it.type == type && it.url == null }
        return TrackMatcher.match(mine, theirs.map { it.info }).entries.associate { (s, e) -> mine[s].id to theirs[e] }
    }

    private fun applyServerTracks() {
        val v = version ?: return
        if (source?.converted == true) return // the server already picked them
        v.audio.firstOrNull { it.selected }?.let(::useAudio)
        v.subtitles.firstOrNull { it.selected }?.let(::useSubtitle)
    }

    private fun useAudio(t: Track) { version?.let { v -> inFile(v.audio, "audio")[t.id]?.let { engine?.audio(it.id) } } }

    private fun useSubtitle(t: Track?) {
        val eng = engine ?: return
        val v = version ?: return
        when {
            t == null -> eng.subtitle(null)
            t.external -> {
                val url = source?.subtitleUrls?.get(t.id) ?: server.subtitleUrl(t) ?: return
                val have = mpvTracks.firstOrNull { it.url == url }
                if (have != null) eng.subtitle(have.id) else eng.addSubtitle(url)
            }
            else -> inFile(v.subtitles, "sub")[t.id]?.let { eng.subtitle(it.id) } ?: say("This subtitle can't be shown")
        }
    }

    private fun pickAudio(v: MediaVersion, t: Track) {
        useAudio(t); markSelected(v.audio, t.id)
        scope.launch { attempt { server.rememberAudio(v, t) } }
    }

    private fun pickSubtitle(v: MediaVersion, t: Track?) {
        useSubtitle(t); markSelected(v.subtitles, t?.id)
        scope.launch { attempt { server.rememberSubtitle(v, t) } }
    }

    /** Keeps the panel's check mark on the user's choice. */
    private fun markSelected(tracks: List<Track>, id: String?) {
        val ids = tracks.map { it.id }.toSet()
        version = version?.let { v -> v.copy(tracks = v.tracks.map { if (it.id in ids) it.copy(selected = it.id == id) else it }) }
    }

    val panelItems: List<PanelItem> get() {
        val v = version ?: return emptyList()
        return when (panel) {
            null -> emptyList()
            Panel.Audio -> v.audio.map { t -> PanelItem(t.displayName, t.selected) { pickAudio(v, t) } }
            Panel.Subtitles -> listOf(PanelItem("Off", v.subtitles.none { it.selected }) { pickSubtitle(v, null) }) +
                v.subtitles.map { t -> PanelItem(t.displayName, t.selected) { pickSubtitle(v, t) } } +
                PanelItem("Delay  ‹ ${"%+.1f".format(java.util.Locale.ROOT, subDelayMs / 1000.0)}s ›", step = { d ->
                    subDelayMs += d * 100; engine?.subtitleDelay(subDelayMs)
                })
        }
    }

    private fun openPanel(p: Panel) {
        hideJob?.cancel()
        panel = p; overlay = true
        panelIndex = panelItems.indexOfFirst { it.selected }.coerceAtLeast(0)
    }

    private fun closePanel() {
        focus = Focus.Button(if (panel == Panel.Subtitles) Btn.Subs else Btn.Audio)
        panel = null; showOverlay()
    }

    fun clickPanel(i: Int) { panelIndex = i; panelItems.getOrNull(i)?.run?.invoke() }

    /** A click on the picture. */
    fun clickVideo() { if (panel != null) closePanel() else if (error == null) togglePause() }

    // Markers and episodes

    private fun showSkip(b: SkipButton?) {
        // A button that appears takes the focus: OK presses it
        if (b != null && skip?.marker != b.marker) focus = Focus.Skip
        else if (b == null && focus == Focus.Skip) focus = Focus.Button(Btn.Play)
        skip = b
    }

    fun skipLabel(b: SkipButton) = when {
        b.marker.type == MarkerType.Intro -> "Skip intro"
        nextEp != null -> "Next episode"
        else -> "Skip credits"
    }

    fun pressSkip() { val mk = skipLogic.press(); showSkip(skipLogic.button); mk?.let(::skipPast) }

    /** Intro: jump to its end. Credits: the next episode when there is one, else the credits' end. */
    private fun skipPast(mk: Marker) {
        val n = nextEp
        if (mk.type == MarkerType.Credits && n != null) switchTo(n) else seekTo(mk.endMs)
    }

    private fun switchTo(target: Item, reported: Boolean = false) {
        if (!reported) report(PlayState.Stopped)
        scrubJob?.cancel(); scrubMs = null; seekTarget = null
        prevEp = null; nextEp = null; skip = null; panel = null; error = null
        focus = Focus.Button(Btn.Play)
        timeMs = 0; subDelayMs = 0; playing = false; buffering = true
        load(target.id, 0)
        engine?.pause(true)
    }

    private fun previous() { val p = prevEp; if (timeMs > 15_000 || p == null) seekTo(0) else switchTo(p) }
    private fun next() { nextEp?.let { switchTo(it) } }

    // Transport

    private fun togglePause() { if (loaded) engine?.pause(playing) }

    fun seekTo(ms: Long) {
        scrubJob?.cancel(); scrubMs = null
        if (!loaded) return
        val t = ms.coerceIn(0, maxOf(0, durationMs - 1000))
        timeMs = t; seekTarget = t; seekAt = now()
        engine?.seek(t)
        showOverlay()
    }

    /** Quick presses move the bar; the player seeks once, when they settle. */
    private fun scrub(delta: Long) {
        scrubMs = ((scrubMs ?: timeMs) + delta).coerceIn(0, maxOf(0, durationMs - 1000))
        showOverlay()
        scrubJob?.cancel()
        scrubJob = scope.launch { delay(500); scrubMs?.let(::seekTo) }
    }

    fun press(b: Btn) {
        when (b) {
            Btn.Audio -> openPanel(Panel.Audio)
            Btn.Subs -> openPanel(Panel.Subtitles)
            Btn.Prev -> previous()
            Btn.Play -> togglePause()
            Btn.Next -> next()
            Btn.Full -> onFullscreen()
        }
    }

    fun changeVolume(delta: Int) {
        volume = (volume + delta).coerceIn(0, 100)
        engine?.volume(volume)
        say("Volume $volume%")
    }

    /** Controls on screen; they go away after a while, only while playing with no panel open. */
    fun showOverlay() {
        overlay = true
        hideJob?.cancel()
        hideJob = scope.launch { delay(4000); if (playing && panel == null && scrubMs == null && error == null) overlay = false }
    }

    private fun say(text: String) {
        toast = text
        toastJob?.cancel()
        toastJob = scope.launch { delay(3000); toast = null }
    }

    /** The TV remote's keys, plus the usual PC ones (Space, F, N, P, I, +/-). */
    fun onKey(e: KeyEvent): Boolean {
        if (e.type != KeyEventType.KeyDown) return false
        val back = e.key == Key.Escape || e.key == Key.Backspace
        if (error != null) { if (back || e.key == Key.Enter) leave(); return true }
        when (e.key) {
            Key.Spacebar, Key.MediaPlayPause -> togglePause()
            Key.F, Key.F11 -> onFullscreen()
            Key.N, Key.MediaNext -> next()
            Key.P, Key.MediaPrevious -> previous()
            Key.I -> engine?.toggleStats()
            Key.Plus, Key.Equals, Key.NumPadAdd -> changeVolume(5)
            Key.Minus, Key.NumPadSubtract -> changeVolume(-5)
            else -> return remote(e, back)
        }
        return true
    }

    private fun remote(e: KeyEvent, back: Boolean): Boolean {
        val ok = e.key == Key.Enter || e.key == Key.NumPadEnter || e.key == Key.DirectionCenter
        val dx = when (e.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> 0 }
        val up = e.key == Key.DirectionUp
        val down = e.key == Key.DirectionDown
        if (!ok && !back && !up && !down && dx == 0) return false
        if (panel != null) {
            val items = panelItems
            when {
                back -> closePanel()
                up -> panelIndex = (panelIndex - 1).coerceAtLeast(0)
                down -> panelIndex = (panelIndex + 1).coerceIn(0, maxOf(0, items.lastIndex))
                dx != 0 -> items.getOrNull(panelIndex)?.step?.invoke(dx)
                ok -> clickPanel(panelIndex)
            }
            return true
        }
        // Shift: the remote's rewind/forward keys
        val step = if (!e.isShiftPressed) dx * 10_000L else if (dx < 0) -30_000L else 60_000L
        if (!overlay) {
            when {
                back -> leave()
                ok -> if (skip != null) pressSkip() else { focus = Focus.Button(Btn.Play); showOverlay() }
                dx != 0 -> { focus = Focus.Seek; scrub(step) }
                up -> openPanel(Panel.Audio)
                down -> { focus = if (skip != null) Focus.Skip else Focus.Button(Btn.Play); showOverlay() }
            }
            return true
        }
        // Paused, the controls stay: Back leaves
        if (back) { hideJob?.cancel(); if (playing) overlay = false else leave(); return true }
        showOverlay()
        val chapters = item?.chapters.orEmpty()
        val f = focus
        when {
            up -> focus = when (f) {
                is Focus.Button -> Focus.Seek
                Focus.Seek -> if (chapters.isNotEmpty() && scrubMs == null) {
                    chapterSel = chapters.indexOfLast { it.startMs <= timeMs + 500 }.coerceAtLeast(0)
                    Focus.Chapters
                } else if (skip != null) Focus.Skip else Focus.Seek
                else -> if (skip != null) Focus.Skip else f
            }
            down -> focus = when (f) { Focus.Skip, Focus.Chapters -> Focus.Seek; Focus.Seek -> Focus.Button(Btn.Play); else -> f }
            dx != 0 -> when (f) {
                Focus.Seek -> scrub(step)
                Focus.Chapters -> chapterSel = (chapterSel + dx).coerceIn(0, chapters.lastIndex)
                is Focus.Button -> focus = Focus.Button(buttons[(buttons.indexOf(f.btn) + dx).coerceIn(0, buttons.lastIndex)])
                Focus.Skip -> {}
            }
            ok -> when (f) {
                // OK right after moving the bar confirms the seek; it doesn't pause
                Focus.Seek -> { val s = scrubMs; if (s != null) seekTo(s) else if (seekTarget == null) togglePause() }
                Focus.Chapters -> { chapters.getOrNull(chapterSel)?.let { seekTo(it.startMs) }; focus = Focus.Seek }
                Focus.Skip -> pressSkip()
                is Focus.Button -> press(f.btn)
            }
        }
        return true
    }

    // Reporting and leaving

    /** One after the other, so "stopped" never overtakes "playing". */
    private fun report(state: PlayState, at: Long = timeMs) {
        val m = item ?: return
        val dur = durationMs
        val before = lastReport
        lastReport = reports.launch { before?.join(); runCatching { server.report(m, state, at, dur) } }
    }

    fun leave(reported: Boolean = false) {
        if (left) return
        left = true
        // Nothing started yet: a report now would wipe the resume point
        if (!reported && loaded) report(PlayState.Stopped)
        if (source?.converted == true) reports.launch { runCatching { server.stopStream(session) } }
        scope.cancel()
        engine?.release(); engine = null
        onLeave()
    }

    /** The window is closing: let the last report reach the server. */
    fun leaveAndWait() {
        leave()
        runBlocking { withTimeoutOrNull(2000) { lastReport?.join() } }
    }

    private fun now() = System.nanoTime() / 1_000_000

    private suspend fun <T> attempt(block: suspend () -> T): T? =
        try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    private companion object {
        /** Outlives the player. */
        val reports = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var lastReport: Job? = null
    }
}
