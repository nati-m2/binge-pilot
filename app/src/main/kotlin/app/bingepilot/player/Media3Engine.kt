package app.bingepilot.player

import androidx.media3.common.text.Cue
import app.bingepilot.BuildConfig
import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegAudioRenderer
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegVideoRenderer
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.exoplayer.video.VideoDecoderGLSurfaceView
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.common.util.Consumer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import app.bingepilot.core.AssKaraoke
import app.bingepilot.core.Bitstream
import app.bingepilot.core.TrackInfo
import app.bingepilot.core.StreamSource
import app.bingepilot.core.awayCode
import java.util.Locale

/**
 * Media3 (ExoPlayer) behind [PlaybackEngine]. Created per item and released on exit.
 * Video goes to a SurfaceView (HDR path), subtitles to a SubtitleView drawn above it.
 * Track ids are the index within the type, in stream order, so the player screen can map them to
 * the server's tracks.
 */
@OptIn(UnstableApi::class)
class Media3Engine(
    private val ctx: Context,
    private val host: FrameLayout,
    private val config: EngineConfig,
    private val onEvent: (EngineEvent) -> Unit,
) : PlaybackEngine {
    private val main = Handler(Looper.getMainLooper())
    private val frame = AspectRatioFrameLayout(ctx)
    // GL view: ExoPlayer sends the software decoder's YUV frames to it (C.VIDEO_OUTPUT_MODE_YUV)
    private val surface: SurfaceView = if (config.softwareVideo) VideoDecoderGLSurfaceView(ctx) else SurfaceView(ctx)
    private val subs = SubtitleView(ctx)
    private val http = DefaultHttpDataSource.Factory()
        .setUserAgent("BingePilot")
        .setAllowCrossProtocolRedirects(true)
    private var player: ExoPlayer? = null
    override var lastError: String? = null
        private set
    private var item: MediaItem? = null
    private var knownLength = 0L
    private val sideSubs = mutableListOf<MediaItem.SubtitleConfiguration>()
    private var videoDecoder: String? = null
    private var audioDecoder: String? = null
    // Side-loaded file per SubtitleConfiguration id ("side:N"): url and MIME
    private val sideFiles = mutableMapOf<String, Pair<String, String>>()
    // The selected side-loaded file, parsed here and drawn by position - delay, so a delay change
    // is instant both ways and playback never stops. Null: Media3 draws (embedded tracks).
    private class Timed(val startUs: Long, val endUs: Long, val cues: List<Cue>)
    private var manualId: String? = null
    /** A side file just added with select: chosen by override once Media3 lists it (a default embedded track would win). */
    private var wantSide: String? = null

    /**
     * An empty side file kept last on the media item from the start ([SLOT]). A translation goes into it from
     * memory ([liveSlot]), so showing one is a track change: adding a file means a new media item, which reloads
     * the video (a visible jump as the translation came in). Listed only while it holds one.
     */
    private fun slotFile() = java.io.File(ctx.cacheDir, "subslot.srt")
        // In the cache, which the system may clear: a missing side file turns all subtitles off
        .apply { if (!isFile) writeText("1\n99:00:00,000 --> 99:00:00,500\n.\n") }
    private fun slotConfig(id: String = SLOT) = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(slotFile())).setId(id)
        .setMimeType(MimeTypes.APPLICATION_SUBRIP).setSelectionFlags(0).build()
    /** The live slot or a spare one ([SPARES]): an empty file on the media item, listed only while it holds one. */
    private fun isSlot(f: Format) = f.id?.let { Regex("side:[0-9]+").find(it)?.value }.let { it == SLOT || it in SPARES }
    private var manual: List<Timed>? = null
    private var shown: List<Timed> = emptyList()
    private var scale = 1.0
    private val manualTick = object : Runnable {
        override fun run() {
            renderManual()
            if (manualId != null) main.postDelayed(this, MANUAL_TICK_MS)
        }
    }
    // Subtitle delay: cues are shifted while parsed, so a change reloads the item (debounced)
    private val shifted = ShiftedSubtitles()
    private var delayMs = 0L
    private val reload = Runnable {
        val p = player ?: return@Runnable
        val it = item ?: return@Runnable
        shifted.shiftUs = delayMs * 1000
        p.setMediaItem(it, p.currentPosition)
        p.prepare()
    }

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_BUFFERING)
                onEvent(EngineEvent.Time(p.currentPosition))
            checkStuckEnd(p)
            main.postDelayed(this, TICK_MS)
        }
    }

    /** Wall clock when playback first reached the end without Media3 ending it; -1 not there. */
    private var endSeenAt = -1L
    private var endForced = false

    /**
     * Media3 ends only when every renderer has ended. When one never does (the software video decoder can stop
     * short of the last frame), the picture freezes, the clock runs on past the end and auto-next never comes:
     * after [STUCK_END_MS] at the end while playing, the item counts as ended.
     */
    private fun checkStuckEnd(p: ExoPlayer) {
        val len = lengthMs
        val atEnd = p.playbackState == Player.STATE_READY && p.playWhenReady && len > 0 && p.currentPosition >= len - END_SLACK_MS
        if (!atEnd || endForced) { if (!atEnd) endSeenAt = -1; return }
        val now = android.os.SystemClock.uptimeMillis()
        if (endSeenAt < 0) { endSeenAt = now; return }
        if (now - endSeenAt < STUCK_END_MS) return
        endForced = true
        Log.w(TAG, "stuck at the end: position ${p.currentPosition} of $len, not ended after ${STUCK_END_MS}ms; ending here " +
            "(video ${p.videoFormat?.sampleMimeType} ${p.videoFormat?.width}x${p.videoFormat?.height}, audio ${p.audioFormat?.sampleMimeType})")
        // No pause first: it would send Paused (sticky controls, a paused report) just before the switch
        onEvent(EngineEvent.Ended)
    }

    private fun build(): ExoPlayer {
        val renderers = object : DefaultRenderersFactory(ctx.applicationContext) {
            // The sink may send out only what the audio policy chose: PCM, or that one bitstream.
            // Built without a Context on purpose: with one, Media3 1.11 ignores the capabilities and
            // passes through whatever HDMI reports (DTS went out and crashed the audio server).
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? =
                DefaultAudioSink.Builder()
                    .setAudioCapabilities(capabilities())
                    .build()

            // FFmpeg after Android's decoders: DTS, TrueHD and others the Shield can't decode
            override fun buildAudioRenderers(context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
                                             enableDecoderFallback: Boolean, audioSink: AudioSink, eventHandler: Handler,
                                             eventListener: AudioRendererEventListener, out: ArrayList<Renderer>) {
                super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
                    audioSink, eventHandler, eventListener, out)
                out.add(FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
            }

            // FFmpeg video after the hardware decoders: AV1 (dav1d) on devices without AV1 hardware.
            // Android's own software AV1 declares low levels only, so Media3 dropped 1080p (black picture)
            override fun buildVideoRenderers(context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
                                             enableDecoderFallback: Boolean, eventHandler: Handler,
                                             eventListener: VideoRendererEventListener, allowedVideoJoiningTimeMs: Long,
                                             out: ArrayList<Renderer>) {
                super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
                    eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
                out.add(FfmpegVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, MAX_DROPPED_FRAMES))
            }

            override fun buildTextRenderers(context: Context, output: TextOutput, outputLooper: Looper,
                                            extensionRendererMode: Int, out: ArrayList<Renderer>) {
                val texts = ArrayList<Renderer>()
                super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, texts)
                texts.mapTo(out) { PatientText(it) }
            }
        }.setEnableDecoderFallback(true)

        // Close limits keep the buffer nearly full all the time: a Wi-Fi break of ~25 s passes unseen.
        // Capped by bytes too, at half of what the app may use, 64 to 128MB: 128MB is ~40 s of heavy 4K (25 Mbit/s), so
        // for such a file, or a device with less memory, the break it covers is shorter
        val memory = (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(BUFFER_MS - 10_000, BUFFER_MS, 1_500, 3_000)
            .setTargetBufferBytes((memory / 2).coerceIn(64, 128) * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        // Files without a seek index (MPEG-TS, some AVI/MP3) still seek
        val extractors = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
        // .ts files: continuity counters fixed on the way in (TsFixDataSource)
        val sources = DefaultMediaSourceFactory(TsFixDataSource.Factory(DefaultDataSource.Factory(ctx.applicationContext, http)), extractors)
            .setSubtitleParserFactory(shifted)

        // Application context: Media3 1.11's StuckPlayerDetector keeps a message holding the player after
        // release, and through the codec factory it held the finished PlayerActivity (LeakCanary)
        val p = ExoPlayer.Builder(ctx.applicationContext, renderers)
            .setLoadControl(load)
            .setMediaSourceFactory(sources)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), false)
            .build()
        // DisplayMode already matches the refresh rate; don't let Media3 ask for a second switch
        p.videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF

        frame.addView(surface, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        host.addView(frame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        host.addView(subs, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        subs.setStyle(captionStyle(config.subStyle))
        // Settings 60/80/100 percent of Media3's default (5.3% of the height)
        subs.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * config.subScale / 100f)
        p.setVideoSurfaceView(surface)
        p.addListener(listener)
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String,
                                                   initializedTimestampMs: Long, initializationDurationMs: Long) {
                audioDecoder = decoderName
                Log.i(TAG, "audio decoder $decoderName")
            }
            override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String,
                                                   initializedTimestampMs: Long, initializationDurationMs: Long) {
                videoDecoder = decoderName
                Log.i(TAG, "video decoder $decoderName")
            }
        })
        return p
    }

    private fun captionStyle(s: SubStyle): CaptionStyleCompat {
        val fg = 0xFF000000.toInt() or s.color.rgb
        val face = android.graphics.Typeface.create(s.font.family, android.graphics.Typeface.NORMAL)
        return when (s.edge) {
            SubEdge.Outline -> CaptionStyleCompat(fg, Color.TRANSPARENT, Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, face)
            SubEdge.Shadow -> CaptionStyleCompat(fg, Color.TRANSPARENT, Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW, Color.BLACK, face)
            SubEdge.Box -> CaptionStyleCompat(fg, 0xB0000000.toInt(), Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_NONE, Color.BLACK, face)
        }
    }

    @Suppress("DEPRECATION")
    private fun capabilities(): AudioCapabilities {
        if (!config.passthrough || config.bitstreams.isEmpty()) return AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES
        val enc = config.bitstreams.flatMap {
            when (it) {
                Bitstream.AC3 -> listOf(C.ENCODING_AC3)
                Bitstream.EAC3 -> listOf(C.ENCODING_E_AC3, C.ENCODING_E_AC3_JOC)
                Bitstream.DTS -> listOf(C.ENCODING_DTS)
                Bitstream.DTS_HD -> listOf(C.ENCODING_DTS, C.ENCODING_DTS_HD)
                Bitstream.TRUEHD -> listOf(C.ENCODING_DOLBY_TRUEHD)
            }
        } + C.ENCODING_PCM_16BIT
        return AudioCapabilities(enc.distinct().toIntArray(), 8)
    }

    private val listener = object : Player.Listener {
        override fun onVideoSizeChanged(v: VideoSize) {
            if (v.width > 0 && v.height > 0) frame.setAspectRatio(v.width * v.pixelWidthHeightRatio / v.height)
        }
        override fun onCues(cueGroup: CueGroup) { if (manualId == null) show(cueGroup.cues) }
        override fun onTracksChanged(tracks: Tracks) {
            asked.clear()
            if (BuildConfig.DEBUG) tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.forEach { g ->
                for (i in 0 until g.length) Log.d(TAG, "video track ${g.getTrackFormat(i).sampleMimeType} ${g.getTrackFormat(i).codecs} " +
                    "${g.getTrackFormat(i).width}x${g.getTrackFormat(i).height} support=${g.getTrackSupport(i)} selected=${g.isTrackSelected(i)}")
            }
            if (BuildConfig.DEBUG) tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.forEach { g ->
                for (i in 0 until g.length) g.getTrackFormat(i).let { f -> Log.d(TAG, "audio track group=${g.mediaTrackGroup.id} id=${f.id} " +
                    "${f.sampleMimeType} lang=${f.language} ch=${f.channelCount} support=${g.getTrackSupport(i)} selected=${g.isTrackSelected(i)}") }
            }
            if (BuildConfig.DEBUG) tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.forEach { g ->
                for (i in 0 until g.length) g.getTrackFormat(i).let { f -> Log.d(TAG, "text track id=${f.id} ${f.sampleMimeType} " +
                    "lang=${f.language} flags=${f.selectionFlags} support=${g.getTrackSupport(i)} selected=${g.isTrackSelected(i)}") }
            }
            if (pickSide(tracks)) return
            followTextTrack(tracks)
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) onEvent(EngineEvent.Playing) }
        override fun onAudioSessionIdChanged(audioSessionId: Int) { applyNight() }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) onEvent(EngineEvent.Paused)
        }
        override fun onPlaybackStateChanged(state: Int) {
            // Idle: an error, told by itself
            if (state != Player.STATE_IDLE) onEvent(EngineEvent.Buffering(state == Player.STATE_BUFFERING))
            when (state) {
                Player.STATE_READY -> if (lengthMs > 0) onEvent(EngineEvent.Length(lengthMs))
                Player.STATE_ENDED -> onEvent(EngineEvent.Ended)
            }
        }
        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "playback error ${error.errorCodeName}", error)
            val cause = generateSequence(error.cause) { it.cause }.lastOrNull()
            lastError = error.errorCodeName + (cause?.let { " · ${it.javaClass.simpleName}: ${it.message.orEmpty().take(160)}" } ?: "")
            onEvent(if (isLost(error)) EngineEvent.Lost else EngineEvent.Error)
        }
    }

    init { player = build() } // after listener/tick exist

    override fun open(source: StreamSource, startMs: Long, durationMs: Long) {
        val p = player ?: return
        knownLength = durationMs
        sideSubs.clear(); sideFiles.clear(); wantSide = null; live.clear()
        manualId = null; manual = null; main.removeCallbacks(manualTick)
        http.setDefaultRequestProperties(source.headers)
        val b = MediaItem.Builder().setUri(Uri.parse(source.url))
        if (source.url.contains(".m3u8")) b.setMimeType(MimeTypes.APPLICATION_M3U8)
        SPARES.forEach { sideSubs += slotConfig(it) }
        sideSubs += slotConfig()
        val it = b.setSubtitleConfigurations(sideSubs.toList()).build()
        item = it
        p.setMediaItem(it, startMs)
        p.prepare()
        main.removeCallbacks(tick); main.post(tick)
    }

    override fun reopen(source: StreamSource?) {
        val p = player ?: return
        val old = item ?: return
        if (source != null && Uri.parse(source.url) != old.localConfiguration?.uri) {
            http.setDefaultRequestProperties(source.headers)
            // The server's subtitle files moved with it
            val now = moved(old.localConfiguration?.uri.toString(), source.url)
            sideFiles.entries.forEach { it.setValue(now(it.value.first) to it.value.second) }
            sideSubs.replaceAll { it.buildUpon().setUri(Uri.parse(now(it.uri.toString()))).build() }
            item = old.buildUpon().setUri(Uri.parse(source.url)).setSubtitleConfigurations(sideSubs.toList()).build()
                .also { p.setMediaItem(it, p.currentPosition) }
        }
        p.prepare() // from the position of the error
    }

    override fun play() { player?.play() }
    override fun pause() { player?.pause() }
    override val isPlaying get() = player?.isPlaying == true
    override val timeMs get() = player?.currentPosition ?: 0L
    override val lengthMs get() = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0 } ?: knownLength
    override fun seek(ms: Long) { endSeenAt = -1; endForced = false; player?.seekTo(ms) }
    override fun stop() { player?.stop() }

    // ---- Tracks: every track of the type in stream order, so indexes match the server's list ----

    private fun tracksOf(type: Int): List<Pair<Tracks.Group, Int>> =
        player?.currentTracks?.groups.orEmpty().filter { it.type == type }
            .flatMap { g -> (0 until g.length).map { g to it } }
            // The slots are last, and taken in order, so leaving the empty ones out moves no other track's index
            .filter { (g, t) -> type != C.TRACK_TYPE_TEXT || !isSlot(g.getTrackFormat(t)) ||
                g.getTrackFormat(t).id?.let { Regex("side:[0-9]+").find(it)?.value } in sideFiles }

    private fun engineTracks(type: Int) = tracksOf(type).mapIndexed { i, (g, t) ->
        val f = g.getTrackFormat(t)
        EngineTrack(i, label(f), TrackInfo(f.language, f.sampleMimeType, f.channelCount.takeIf { it > 0 },
            forced = (f.selectionFlags and C.SELECTION_FLAG_FORCED) != 0))
    }

    /** A choice Media3 has not applied yet: its track list changes later, and "what is on" must not lag. */
    private val asked = mutableMapOf<Int, Int>()

    private fun selected(type: Int) = asked[type] ?: tracksOf(type).indexOfFirst { (g, t) -> g.isTrackSelected(t) }
        .takeIf { it >= 0 } ?: PlaybackEngine.NONE

    private fun select(type: Int, id: Int) {
        val p = player ?: return
        val pick = tracksOf(type).getOrNull(id)
        // A track that isn't there (the list is reloading for a new side file): not a reason to turn the type off,
        // nor to drop the side file waiting to be selected
        if (pick == null && id != PlaybackEngine.NONE) { if (BuildConfig.DEBUG) Log.d(TAG, "select type=$type id=$id: no such track"); return }
        // The user's choice beats a side file still loading
        if (type == C.TRACK_TYPE_TEXT) wantSide = null
        val b = p.trackSelectionParameters.buildUpon()
        if (pick == null) b.setTrackTypeDisabled(type, true)
        else b.setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(pick.first.mediaTrackGroup, pick.second))
        p.trackSelectionParameters = b.build()
        asked[type] = if (pick == null) PlaybackEngine.NONE else id
        // A text track enabled mid-play may have had its cues dropped while off: re-read from here
        if (type == C.TRACK_TYPE_TEXT && pick != null) p.seekTo(p.currentPosition)
        if (BuildConfig.DEBUG) Log.d(TAG, "select type=$type id=$id group=${pick?.first?.mediaTrackGroup?.id}")
    }

    override val audioTracks get() = engineTracks(C.TRACK_TYPE_AUDIO)
    override val subtitleTracks get() = engineTracks(C.TRACK_TYPE_TEXT)
    override val audioTrack get() = selected(C.TRACK_TYPE_AUDIO)
    override val subtitleTrack get() = selected(C.TRACK_TYPE_TEXT)
    override fun selectAudio(id: Int) = select(C.TRACK_TYPE_AUDIO, id)
    override fun selectSubtitle(id: Int) = select(C.TRACK_TYPE_TEXT, id)

    /**
     * Into a free spare slot: a track change, no reload (we draw side files ourselves). With none left, Media3
     * takes the file on the media item, so the item is set again: the video stops and buffers for a moment.
     */
    override fun addSubtitle(url: String, select: Boolean, codec: String?, keep: Set<String>?) {
        val p = player ?: return
        val base = item ?: return
        // Files the server deleted: their spare slots are free again (not the one on screen)
        if (keep != null) SPARES.filter { sideFiles[it]?.first?.let { u -> u !in keep } == true && it != manualId }
            .forEach { sideFiles.remove(it) }
        // The same file again, or our own file gone (an older synced copy): its slot is free, unless on screen
        SPARES.filter { s -> s != manualId && sideFiles[s]?.first?.let { u -> u == url || u.startsWith("file:") &&
            !java.io.File(Uri.parse(u).path ?: "").isFile } == true }.forEach { sideFiles.remove(it) }
        SPARES.firstOrNull { it !in sideFiles }?.let { spare ->
            sideFiles[spare] = url to subtitleMime(codec)
            if (BuildConfig.DEBUG) Log.d(TAG, "side subtitle into $spare, select=$select")
            if (select) {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
                wantSide = spare
                asked.remove(C.TRACK_TYPE_TEXT)
                // Already selected (a freed slot left on after a failed read): no track change, so read it here
                if (!pickSide(p.currentTracks) && wantSide == null) { manualId = null; followTextTrack(p.currentTracks) }
            }
            return
        }
        // A file the server replaced answers 404, and that error turns all subtitles off
        if (keep != null) sideSubs.removeAll { !it.id.isReserved() && it.uri.toString() !in keep }
        val id = "side:${sideFiles.keys.count { !it.isReserved() }}"
        // One default only: with two, Media3 takes the first (a kept server file beat a new local one)
        if (select) sideSubs.replaceAll { it.buildUpon().setSelectionFlags(0).build() }
        sideFiles[id] = url to subtitleMime(codec)
        // Before the slots, which stay last
        sideSubs.add(sideSubs.indexOfFirst { it.id.isReserved() }.takeIf { it >= 0 } ?: sideSubs.size,
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(url))
            .setId(id)
            .setMimeType(subtitleMime(codec))
            .setSelectionFlags(if (select) C.SELECTION_FLAG_DEFAULT else 0)
            .build())
        val it = base.buildUpon().setSubtitleConfigurations(sideSubs.toList()).build()
        item = it
        // An override or "off" from an earlier choice would beat the new track's default flag
        if (select) p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        // The slot has no default flag: a translation on it is picked again after the reload
        wantSide = if (select) id else manualId?.takeIf { it.isReserved() }
        asked.remove(C.TRACK_TYPE_TEXT)
        val at = p.currentPosition
        p.setMediaItem(it, at)
        p.prepare()
    }

    override fun liveSlot(url: String): Boolean {
        val p = player ?: return false
        if (sideSubs.none { it.id == SLOT }) return false
        sideFiles[SLOT]?.first?.takeIf { it != url }?.let { live.remove(it) }
        sideFiles[SLOT] = url to MimeTypes.APPLICATION_SUBRIP
        // Already on screen (an earlier translation): new lines, the old ones and their timing go
        if (manualId == SLOT) { readSeq++; manual = live[url]; shown = emptyList(); view = null; breaks = null; show(emptyList()) }
        wantSide = SLOT
        asked.remove(C.TRACK_TYPE_TEXT)
        pickSide(p.currentTracks)
        // A file on the slot that is not in memory: read it (followTextTrack does when the slot is picked anew)
        if (manualId == SLOT && url !in live) liveSubtitle(url, null)
        return true
    }

    /** Side files whose lines come from memory for now (liveSubtitle), by url. */
    private val live = mutableMapOf<String, List<Timed>>()
    private var readSeq = 0

    override fun liveSubtitle(url: String, cues: List<app.bingepilot.core.SubText.Cue>?): Boolean {
        val id = sideFiles.entries.firstOrNull { it.value.first == url }?.key ?: return false
        if (cues != null) {
            val timed = cues.map { Timed(it.startMs * 1000, it.endMs * 1000, listOf(Cue.Builder().setText(it.text).build())) }
            live[url] = timed
            // Not drawn yet: these are used when it is selected (followTextTrack)
            if (id == manualId) { readSeq++; manual = timed; view = null; shown = emptyList(); renderManual() }
            return true
        }
        live.remove(url)
        if (id != manualId || !url.startsWith("file:")) return true
        // The file again; what is drawn stays until it is read
        val mime = sideFiles.getValue(id).second
        val seq = ++readSeq
        kotlin.concurrent.thread(name = "subs-reread") {
            val parsed = runCatching { parseSubtitle(java.io.File(Uri.parse(url).path!!).readBytes(), mime) }.getOrNull()
            main.post {
                if (parsed == null || seq != readSeq || manualId != id || url in live) return@post
                manual = parsed; view = null; shown = emptyList()
                renderManual()
            }
        }
        return true
    }

    /** Media3 has no cue offset: cues are re-parsed shifted, after the user stops adjusting. */
    override fun setSubtitleDelay(ms: Long) {
        if (ms == delayMs) return
        delayMs = ms
        Log.d(TAG, "subtitle delay ${ms}ms, ${if (manualId != null) "drawn here (manual=${manual?.size})" else "Media3 reload"}")
        // Our own drawing: applies at once. Embedded tracks still need the shifted re-parse.
        if (manualId != null) { renderManual(); return }
        main.removeCallbacks(reload)
        main.postDelayed(reload, DELAY_APPLY_MS)
    }

    override val canScaleSubtitles get() = manualId != null

    private var breaks: List<Pair<Long, Long>>? = null
    private var view: List<Timed>? = null // manual cues with section offsets applied

    override fun setSubtitleSections(breaks: List<Pair<Long, Long>>?): Boolean {
        if (manualId == null) return false
        this.breaks = breaks; view = null; renderManual()
        return true
    }

    private fun sectioned(all: List<Timed>): List<Timed> {
        val b = breaks ?: return all
        return all.map { c ->
            val ms = c.startUs / 1000
            val off = b.lastOrNull { it.first <= ms }?.second ?: b.first().second
            Timed(c.startUs + off * 1000, c.endUs + off * 1000, c.cues)
        }.sortedBy { it.startUs }
    }
    override val selectedSubtitleUrl get() = manualId?.let { sideFiles[it]?.first }
    override fun subtitleUrl(id: Int): String? = tracksOf(C.TRACK_TYPE_TEXT).getOrNull(id)?.let { (g, t) ->
        g.getTrackFormat(t).id?.let { Regex("side:[0-9]+").find(it)?.value }?.let { sideFiles[it]?.first }
    }

    override fun setSubtitleScale(ratio: Double) {
        if (manualId == null) return
        scale = ratio; renderManual()
    }

    /** True when the wanted side file was just selected (tracks change again with it). */
    private fun pickSide(tracks: Tracks): Boolean {
        val want = wantSide ?: return false
        val p = player ?: return false
        val g = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.firstOrNull { g ->
            (0 until g.length).any { g.getTrackFormat(it).id?.let { id -> Regex("side:[0-9]+").find(id)?.value } == want }
        } ?: return false
        wantSide = null
        val i = (0 until g.length).first { g.getTrackFormat(it).id?.let { id -> Regex("side:[0-9]+").find(id)?.value } == want }
        if (g.isTrackSelected(i)) return false
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
        return true
    }

    /** Selected text track changed: draw a side-loaded file ourselves, leave embedded ones to Media3. */
    private fun followTextTrack(tracks: Tracks) {
        val f = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.firstNotNullOfOrNull { g ->
            (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) }
        }
        // Merging prefixes ids ("1:side:0"); our side files carry "side:N"
        val id = f?.id?.let { Regex("side:[0-9]+").find(it)?.value }?.takeIf { it in sideFiles }
        if (id == manualId) return
        Log.d(TAG, "text track format id=${f?.id} mime=${f?.sampleMimeType} -> manual=$id")
        manualId = id; manual = null; shown = emptyList(); scale = 1.0; breaks = null; view = null
        main.removeCallbacks(manualTick)
        show(emptyList())
        if (id == null) {
            // An embedded track: its cues come from Media3, shifted by a re-parse if the delay changed meanwhile
            if (shifted.shiftUs != delayMs * 1000) { main.removeCallbacks(reload); main.postDelayed(reload, DELAY_APPLY_MS) }
            return
        }
        val (url, mime) = sideFiles.getValue(id)
        // Lines in memory (a translation being made): no file to read
        live[url]?.let { manual = it; main.post(manualTick); return }
        kotlin.concurrent.thread(name = "subs-load") {
            var gone = false
            val parsed = runCatching {
                // Our own files (machine translation, a shifted copy) are on the device
                if (url.startsWith("file:")) return@runCatching parseSubtitle(java.io.File(Uri.parse(url).path!!).readBytes(), mime)
                val c = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 10_000; readTimeout = 15_000
                }
                try {
                    gone = c.responseCode == 404
                    parseSubtitle(c.inputStream.use { it.readBytes() }, mime)
                } finally { c.disconnect() }
            }.onFailure { Log.w(TAG, "side subtitle load failed: " + it.toString().replace(Regex("""(?i)(token=)[^&\s]+"""), "$1…")) }.getOrNull()
            main.post {
                if (manualId != id || url in live) return@post
                if (parsed == null) {
                    manualId = null
                    // Deleted on the server: drop it, so a delay reload does not fetch it again; the app re-adds the current one
                    if (gone) { sideSubs.removeAll { it.uri.toString() == url }; if (id in SPARES) sideFiles.remove(id); onEvent(EngineEvent.SubtitleGone(url)) }
                    return@post
                }
                manual = parsed
                Log.d(TAG, "side subtitle $id: ${parsed.size} lines, drawn here")
                main.post(manualTick)
            }
        }
    }

    private fun parseSubtitle(bytes: ByteArray, mime: String): List<Timed> {
        val factory = DefaultSubtitleParserFactory()
        val format = Format.Builder().setSampleMimeType(mime).build()
        require(factory.supportsFormat(format)) { "no parser for $mime" }
        // Karaoke templates: one still line a lyric, not hundreds of syllables at once
        val data = if (mime != MimeTypes.TEXT_SSA) bytes else assRewrite(bytes, AssKaraoke::flatten)
        val raw = mutableListOf<CuesWithTiming>()
        factory.create(format).parse(data, SubtitleParser.OutputOptions.allCues()) { raw += it }
        raw.sortBy { it.startTimeUs }
        return raw.mapIndexed { i, c ->
            val end = if (c.durationUs != C.TIME_UNSET) c.startTimeUs + c.durationUs
                else raw.getOrNull(i + 1)?.startTimeUs ?: Long.MAX_VALUE
            Timed(c.startTimeUs, end, c.cues)
        }
    }

    private fun renderManual() {
        val src = manual ?: return
        val all = view ?: sectioned(src).also { view = it }
        val p = player ?: return
        val t = ((p.currentPosition - delayMs) * 1000 / scale).toLong()
        val now = all.filter { t >= it.startUs && t < it.endUs }
        if (now != shown) { shown = now; show(now.flatMap { it.cues }) }
    }

    private var lift = 0f
    private var onScreen: List<Cue> = emptyList()

    /** Cues to the view, lifted above the controls while they show. */
    private fun show(given: List<Cue>) {
        val cues = stacked(given)
        onScreen = cues
        subs.setCues(cues.map { c ->
            val text = c.text?.let(::forRtl)
            (if (text === c.text) c else c.buildUpon().setText(text!!).build()).let { if (lift == 0f) it else lifted(it, lift) }
        })
    }

    /**
     * Text lines with no place of their own, at the same time, as one block (one under the other). SubtitleView
     * draws each at the bottom, so they were drawn over each other (a translation of sign lines, whose
     * positions the SRT lost).
     */
    private fun stacked(cues: List<Cue>): List<Cue> {
        val free = cues.filter { it.bitmap == null && it.text != null && it.line == Cue.DIMEN_UNSET && it.position == Cue.DIMEN_UNSET }
        if (free.size < 2) return cues
        val text = android.text.SpannableStringBuilder()
        free.forEachIndexed { i, c -> if (i > 0) text.append('\n'); text.append(c.text) }
        return cues.filterNot { c -> free.any { it === c } } + free.first().buildUpon().setText(text).build()
    }

    /**
     * The bottom padding moves only lines with no position of their own. Lines placed in the lower half
     * by the file (PGS pictures, positioned text) are moved up by the same share of the height.
     */
    private fun lifted(c: Cue, f: Float): Cue {
        if (c.line == Cue.DIMEN_UNSET || c.lineType != Cue.LINE_TYPE_FRACTION || c.line < 0.5f) return c
        return c.buildUpon().setLine(c.line - f, Cue.LINE_TYPE_FRACTION).build()
    }

    override fun liftSubtitles(fraction: Float) {
        subs.setBottomPaddingFraction(SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION + fraction)
        if (fraction != lift) { lift = fraction; show(onScreen) }
    }

    override val videoFrameRate: Double?
        get() = player?.videoFormat?.frameRate?.takeIf { it > 0 }?.toDouble()

    override fun stats(): EngineStats? {
        val p = player ?: return null
        val c = p.videoDecoderCounters ?: return null
        c.ensureUpdated()
        val f = p.videoFormat
        val bitrate = f?.bitrate?.takeIf { it > 0 }?.let { it / 1_000_000f } ?: 0f
        val range = when {
            f?.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
            f?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR10 (PQ)"
            f?.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
            else -> "SDR"
        }
        val video = listOfNotNull(videoDecoder, range,
            f?.frameRate?.takeIf { it > 0 }?.let { "%.3f fps".format(it) }).joinToString(" · ")
        val a = p.audioFormat
        val audio = a?.let { listOfNotNull(it.sampleMimeType?.substringAfter('/'), it.codecs,
            it.channelCount.takeIf { n -> n > 0 }?.let { n -> "${n}ch" }, it.sampleRate.takeIf { r -> r > 0 }?.let { r -> "${r / 1000f}kHz" }).joinToString(" ") }
        val vf = f?.let { listOfNotNull(it.codecs ?: it.sampleMimeType?.substringAfter('/'), "${it.width}x${it.height}".takeIf { _ -> it.width > 0 }).joinToString(" ") }
        return EngineStats(bitrate, c.renderedOutputBufferCount, c.droppedBufferCount, video,
            audioDecoder, audio, (p.bufferedPosition - p.currentPosition).coerceAtLeast(0), vf)
    }

    private var night = false
    private var nightFx: android.media.audiofx.DynamicsProcessing? = null

    override fun setNightMode(on: Boolean): Boolean { if (on != night || (on && nightFx == null)) { night = on; applyNight() }; return true }

    /**
     * A compressor on the player's audio session: above -28dB the level rises a quarter as fast,
     * then +9dB back, so dialogue gets louder and explosions softer; a limiter stops peaks.
     * Has no effect on passthrough (the receiver decodes).
     */
    private fun applyNight() {
        nightFx?.release(); nightFx = null
        val session = player?.audioSessionId ?: return
        if (!night || session == androidx.media3.common.C.AUDIO_SESSION_ID_UNSET) return
        nightFx = runCatching {
            val cfg = android.media.audiofx.DynamicsProcessing.Config.Builder(
                android.media.audiofx.DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 8,
                false, 0, true, 1, false, 0, true).build()
            // enabled, cutoff Hz, attack ms, release ms, ratio, threshold dB, knee dB, gate dB, expander, pre dB, post dB
            cfg.setMbcBandAllChannelsTo(0, android.media.audiofx.DynamicsProcessing.MbcBand(
                true, 20000f, 10f, 250f, 4f, -28f, 6f, -90f, 1f, 0f, 9f))
            // in use, enabled, link group, attack ms, release ms, ratio, threshold dB, post dB
            cfg.setLimiterAllChannelsTo(android.media.audiofx.DynamicsProcessing.Limiter(
                true, true, 0, 1f, 60f, 10f, -2f, 0f))
            android.media.audiofx.DynamicsProcessing(0, session, cfg).apply { enabled = true }
        }.onFailure { android.util.Log.w(TAG, "night mode: $it") }.getOrNull()
        android.util.Log.d(TAG, "night mode ${if (nightFx != null) "on" else "off"} (session $session)")
    }

    override fun release() {
        nightFx?.release(); nightFx = null
        main.removeCallbacks(tick)
        main.removeCallbacks(reload)
        main.removeCallbacks(manualTick)
        manualId = null; manual = null
        val p = player
        player = null
        if (p != null) {
            p.removeListener(listener)
            p.clearVideoSurfaceView(surface)
            p.release()
        }
        host.removeView(subs)
        host.removeView(frame)
    }

    private fun label(f: Format): String {
        val lang = f.language?.takeIf { it != C.LANGUAGE_UNDETERMINED && it.isNotBlank() }
            ?.let { Locale.forLanguageTag(it).displayLanguage.ifBlank { it } }
        val codec = f.sampleMimeType?.substringAfter('/')?.uppercase()
        val ch = if (f.channelCount > 0) "${f.channelCount}ch" else null
        return listOfNotNull(f.label, lang, codec, ch).distinct().joinToString(" · ").ifBlank { "Track" }
    }

    private fun subtitleMime(codec: String?) = when (codec?.lowercase()) {
        "ass", "ssa" -> MimeTypes.TEXT_SSA
        "vtt", "webvtt" -> MimeTypes.TEXT_VTT
        "ttml" -> MimeTypes.APPLICATION_TTML
        "pgs" -> MimeTypes.APPLICATION_PGS
        else -> MimeTypes.APPLICATION_SUBRIP
    }

    /**
     * Subtitles never stop the film. After a failed load Media3's renderer is "not ready" while no next line is loaded,
     * and that ends playback with the error although seconds of picture and sound are still in the buffer.
     * Nor do they hold its end, which waits for the picture, the sound and the length: Media3's renderer reads a line only
     * near its time, so the one at 99:00:00 in every slot ([slotFile]) is never read and never over. Every film with a side
     * file or a translation stood still at its end until [checkStuckEnd].
     * Only a file that can't be read, not for the connection (gone, refused), is told as it is: Media3 then turns that track
     * off. Kept on, it would hold back the loading of the film itself.
     */
    private class PatientText(text: Renderer) : ForwardingRenderer(text) {
        override fun isReady() = super.isReady() || !broken()
        override fun isEnded() = super.isEnded() || !broken()
        private fun broken() = try { maybeThrowStreamError(); false } catch (e: Exception) { !isLost(e) }
    }

    companion object {
        private const val TAG = "Media3Engine"
        /** The slot's side id; matches "side:N" like the others, and is past any real one. */
        private const val SLOT = "side:999"
        /** Empty side files from the start, taken in order by [addSubtitle]: a new file without a reload. */
        private val SPARES = (990..997).map { "side:$it" }
        private fun String?.isReserved() = this == SLOT || this in SPARES

        /** Addresses on a server that is now somewhere else, by one file's address [before] and [after]; others stay as they are. */
        internal fun moved(before: String, after: String): (String) -> String {
            val path = before.commonSuffixWith(after)
            val old = before.removeSuffix(path); val new = after.removeSuffix(path)
            return { if (path.isNotEmpty() && old.startsWith("http") && it.startsWith(old)) new + it.removePrefix(old) else it }
        }

        /** The connection broke, or the server is away. An answer such as 404 is about the file. */
        internal fun isLost(error: Throwable): Boolean {
            val e = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<HttpDataSource.HttpDataSourceException>().firstOrNull()
            return when (e) {
                null, is HttpDataSource.InvalidContentTypeException, is HttpDataSource.CleartextNotPermittedException -> false
                is HttpDataSource.InvalidResponseCodeException -> awayCode(e.responseCode)
                else -> e.reason != PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
            }
        }

        /** Dropped frames in a row before the video renderer reports them (Media3's own default). */
        private const val MAX_DROPPED_FRAMES = 50

        private const val TICK_MS = 250L
        private const val END_SLACK_MS = 500L
        private const val STUCK_END_MS = 3_000L
        private const val BUFFER_MS = 70_000
        private const val DELAY_APPLY_MS = 700L
        private const val MANUAL_TICK_MS = 50L
    }
}

/** Subtitle parsers whose cues come out [shiftUs] later (negative: earlier). */
@OptIn(UnstableApi::class)
private class ShiftedSubtitles(private val base: SubtitleParser.Factory = DefaultSubtitleParserFactory()) : SubtitleParser.Factory {
    @Volatile var shiftUs = 0L

    override fun supportsFormat(format: Format) = base.supportsFormat(format)
    override fun getCueReplacementBehavior(format: Format) = base.getCueReplacementBehavior(format)
    override fun create(format: Format): SubtitleParser {
        val p = base.create(format)
        // ASS in Matroska comes a line at a time, after the Format the extractor puts first
        val ssa = format.sampleMimeType == MimeTypes.TEXT_SSA
        val ssaFormat = format.initializationData.firstOrNull()?.let { String(it, Charsets.UTF_8) }?.takeIf { it.startsWith("Format:") }
        return object : SubtitleParser by p {
            override fun parse(data: ByteArray, outputOptions: SubtitleParser.OutputOptions, output: Consumer<CuesWithTiming>) =
                parse(data, 0, data.size, outputOptions, output)
            override fun parse(raw: ByteArray, rawOffset: Int, rawLength: Int, outputOptions: SubtitleParser.OutputOptions,
                               output: Consumer<CuesWithTiming>) {
                var data = raw; var offset = rawOffset; var length = rawLength
                if (ssa) {
                    // Karaoke template lines and drawings: one syllable cannot make a line, so they are left out
                    val slice = raw.copyOfRange(rawOffset, rawOffset + rawLength)
                    val kept = assRewrite(slice) { AssKaraoke.withoutTemplate(it, ssaFormat) }
                    if (kept !== slice) {
                        if (kept.all { it == 10.toByte() || it == 13.toByte() || it == 32.toByte() }) return // nothing left
                        data = kept; offset = 0; length = kept.size
                    }
                }
                val shift = shiftUs
                if (shift == 0L) return p.parse(data, offset, length, outputOptions, output)
                p.parse(data, offset, length, outputOptions) { c ->
                    // Unset start means "at the sample time": a shift relative to it works the same way
                    val start = (if (c.startTimeUs == C.TIME_UNSET) 0L else c.startTimeUs) + shift
                    output.accept(CuesWithTiming(c.cues, start, c.durationUs))
                }
            }
        }
    }
}

/**
 * ASS text through [f]: UTF-8 when the bytes are (Japanese and accents read as letters), else Latin-1, which
 * keeps the bytes as they were. The same array when [f] changed nothing.
 */
private fun assRewrite(bytes: ByteArray, f: (String) -> String): ByteArray {
    val cs = if (runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)) }.isSuccess) Charsets.UTF_8 else Charsets.ISO_8859_1
    val s = String(bytes, cs)
    return f(s).let { if (it === s) bytes else it.toByteArray(cs) }
}
