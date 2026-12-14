package app.bingepilot.player

import app.bingepilot.R
import app.bingepilot.core.AudioRoute
import app.bingepilot.core.MediaVersion
import app.bingepilot.core.Track
import app.bingepilot.core.TrackMatcher
import app.bingepilot.data.SubLangs
import app.bingepilot.ui.streamLabel
import kotlinx.coroutines.launch

/** The server's audio and subtitle tracks matched to the engine's, the names the panels show, audio choice. */
class PlayerTracks(private val s: PlayerSession) {
    private val ui get() = s.ui

    // Server tracks in the order engines list them: embedded first, then side-loaded files
    fun serverSubs(p: MediaVersion) = p.subtitles.filter { !it.external } + p.subtitles.filter { it.external }
    fun serverAudio(p: MediaVersion) = if (s.route == AudioRoute.TranscodeAc3) emptyList() else p.audio

    /** server track -> engine track, matched by language, codec and channels ([TrackMatcher]). */
    fun pairs(server: List<Track>, engine: List<EngineTrack>): List<Pair<Track, EngineTrack>> =
        TrackMatcher.match(server, engine.map { it.info }).map { (s, e) -> server[s] to engine[e] }

    /** The server's file behind a side-loaded subtitle, by its URL (a synced copy: the file it was made from). */
    fun serverFileFor(url: String?): Track? {
        val u = (if (url != null && "/synced/" in url) s.sub.shiftedFrom else url)?.substringBefore('?') ?: return null
        return s.part?.subtitles?.firstOrNull { it.external && s.server.subtitleUrl(it)?.substringBefore('?') == u }
    }

    /**
     * server subtitle -> engine track: files by their URL (Media3 knows no language for them, so pairing by
     * order named them wrong, or "X-MEDIA3-CUES"), tracks inside the video by language and codec.
     */
    fun subPairs(): List<Pair<Track, EngineTrack>> {
        val eng = s.engine ?: return emptyList(); val p = s.part ?: return emptyList()
        val all = eng.subtitleTracks
        val files = all.mapNotNull { e -> eng.subtitleUrl(e.id)?.let { serverFileFor(it) }?.let { it to e } }
        return files + pairs(p.subtitles.filter { !it.external }, all.filter { eng.subtitleUrl(it.id) == null })
    }

    /** Track lists for the side panel: server names when they line up with the engine's tracks. */
    fun refresh() {
        val eng = s.engine ?: return
        val p = s.part
        val engAudio = eng.audioTracks
        val audioNames = p?.let { pairs(serverAudio(it), engAudio) }.orEmpty().associate { (sv, e) -> e.id to streamLabel(sv) }
        ui.audioTracks.value = engAudio.map { t -> t.id to (audioNames[t.id] ?: t.name) }
        ui.audioId.value = eng.audioTrack
        val real = eng.subtitleTracks
        val subNames = subPairs().associate { (sv, e) -> e.id to streamLabel(sv) }.toMutableMap()
        for (t in real) {
            val u = eng.subtitleUrl(t.id) ?: continue
            // The language name isolated: the line's direction follows the UI's words, not it
            if (u == s.sub.mtUrl) subNames[t.id] = s.str(R.string.mt_track, "\u2068" + SubLangs.name(s.sub.mtLang) + "\u2069")
            // A file the server no longer lists (a replaced download): not its MIME type as a name
            if (t.id !in subNames) subNames[t.id] = s.str(R.string.sub_file)
        }
        ui.subTracks.value = listOf(PlaybackEngine.NONE to s.str(R.string.player_subs_off)) + real.map { t ->
            t.id to (subNames[t.id] ?: t.name)
        }
        ui.subId.value = eng.subtitleTrack
    }

    fun selectAudio(id: Int) {
        val eng = s.engine ?: return
        eng.selectAudio(id)
        ui.audioId.value = id
        val p = s.part ?: return
        if (!s.server.features.rememberTracks) return
        // Remember on the server only a track that was matched to one of its own
        pairs(serverAudio(p), eng.audioTracks).firstOrNull { it.second.id == id }?.first
            ?.let { t -> s.scope.launch { attempt { s.server.rememberAudio(p, t) } } }
    }
}
