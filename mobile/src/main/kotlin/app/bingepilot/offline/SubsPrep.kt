package app.bingepilot.offline

import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.MediaServer
import app.bingepilot.core.MediaVersion
import app.bingepilot.core.RefSync
import app.bingepilot.core.SubMatch
import app.bingepilot.core.Track
import app.bingepilot.core.TrackMatcher
import app.bingepilot.core.TrackType
import app.bingepilot.data.MachineTranslator
import app.bingepilot.data.SubLangs
import app.bingepilot.player.PilotRunner
import app.bingepilot.player.ServerAudio
import app.bingepilot.player.SubPilot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * The subtitles of what was downloaded, while the server is there: its own files in the user's languages, and with
 * automatic subtitles on also what [SubPilot] would show in the player (a human one, else a translation made here).
 * Gives way to the player, which has the same translator and the same subtitle on the server.
 */
internal class SubsPrep(private val off: Offline) {
    private val app get() = off.app
    private val store get() = off.store
    private val kicks = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var current: Job? = null
    /** Tries that ended in an error, in this run of the app. */
    private val failed = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** The title being worked on. */
    val on = MutableStateFlow<String?>(null)

    fun start() { off.work.launch { for (x in kicks) off.guarded { run() } } }
    fun kick() { kicks.trySend(Unit) }
    fun stop() { current?.cancel() }

    /** What the subtitles should be ready for, as the settings are now. */
    private fun want() = app.prefs.subLangs.joinToString(",") + if (app.prefs.autoDownloadSub) "+" else ""

    private suspend fun run() {
        try {
            while (off.playing == null && off.online.value) {
                val want = want()
                val r = store.saved.value.firstOrNull { it.done && off.mine(it.scope) && it.subsFor != want && (failed[it.id] ?: 0) < 2 } ?: return
                on.value = r.id; off.working()
                val job = off.work.launch(Dispatchers.IO) {
                    try { prepare(r, want) } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        android.util.Log.w("BingePilot", "subtitles for a download: $e")
                    }
                }
                current = job
                job.join()
                current = null
                // Nothing came of it, and nobody stopped it
                if (!job.isCancelled && off.online.value && store.find(r.scope, r.id)?.subsFor != want) failed.merge(r.id, 1, Int::plus)
            }
        } finally { on.value = null; off.working() }
    }

    private suspend fun prepare(r: Saved, want: String) {
        val s = off.server.live ?: return
        val m = s.item(r.id) ?: return
        val v = m.version ?: return
        // Replaced on the server since: the one here keeps the tracks it came with, and their subtitles
        if (!sameFile(r.item.version, v)) { put(r, r.item, r.subs, want); return }
        val lang = app.prefs.subLang
        var files = copies(s, r, v)
        put(r, m, files + r.subs.filter { it.own })
        if (!app.prefs.autoDownloadSub || !s.features.subtitleSearch || !missing(m, v, lang)) { put(r, m, files, want); return }
        // Through the offline server: what it reads of the film comes from the file that is here
        val pilot = SubPilot(off.server, app.store, app.translator, ServerAudio(), upload = { app.prefs.subUpload })
        val mt = !mtOff(m)
        val kept = pilot.savedMachine(m, lang)?.takeIf { mt }?.outcome()
        // A translation's model is a big download of its own
        if (kept == null && mt && app.translator.supports(lang) && !app.translator.ready(lang) && !off.mayLoad()) return
        val own = when (val out = kept ?: pilot.run(m, v, lang, { _, _, _, _ -> }, mt = mt)) {
            is SubPilot.Outcome.Machine -> own(r, lang, "SubPilot", MachineTranslator.plain(out.srt))
            is SubPilot.Outcome.Human -> {
                s.item(r.id)?.version?.let { files = copies(s, r, it) }
                out.offsets?.takeIf { !RefSync.inSync(it) }?.let { own(r, lang, out.name, RefSync.shift(out.text, out.cues, it)) }
            }
            else -> null
        }
        // Lost on the way: "none found" may only mean that nobody answered
        if (own == null && !off.online.value) return
        put(r, s.item(r.id) ?: m, files + listOfNotNull(own), want)
    }

    private fun put(r: Saved, m: Item, subs: List<SavedSub>, ready: String? = null) = store.change(r.scope, r.id) {
        it.copy(item = it.item.copy(versions = m.versions.ifEmpty { it.item.versions }), subs = subs, subsFor = ready ?: it.subsFor)
    }

    private fun sameFile(here: MediaVersion?, there: MediaVersion): Boolean {
        val a = here?.sizeBytes; val b = there.sizeBytes
        return here == null || if (a != null && b != null) a == b else here.id == there.id
    }

    private fun language(t: Track) = TrackMatcher.language(t.languageCode ?: t.language)

    /** The server's subtitle files: the chosen one, and those in the user's languages. */
    private fun copies(s: MediaServer, r: Saved, v: MediaVersion): List<SavedSub> {
        val langs = app.prefs.subLangs.map { TrackMatcher.language(it) }
        return v.subtitles.filter { it.external && (it.selected || language(it) in langs) }.mapNotNull { t ->
            val url = s.subtitleUrl(t) ?: return@mapNotNull null
            try { file(r, t, off.bytes(url)) } catch (e: IOException) { null }
        }
    }

    private fun file(r: Saved, t: Track, bytes: ByteArray): SavedSub {
        val ext = t.codec?.lowercase()?.takeIf { it in setOf("srt", "ass", "ssa", "vtt") } ?: "srt"
        return SavedSub(t, store.nameFor(r.scope, r.id + "|" + t.id, ext)).also { store.subOf(it).writeBytes(bytes) }
    }

    private fun own(r: Saved, lang: String, name: String, srt: String) = file(r, Track(SavedSub.OWN + r.id + ":" + lang, TrackType.Subtitle, "srt",
        language = SubLangs.name(lang), languageCode = lang, title = name, label = SubLangs.name(lang) + " (" + name + ")", external = true), srt.toByteArray())

    // As the player decides it (PilotRunner), which knows only the title it plays

    /** Subtitles are wanted, and there are none in [lang]: neither in the file nor on the server. */
    private fun missing(m: Item, v: MediaVersion, lang: String): Boolean {
        if (m.type == ItemType.Episode && (app.prefs.subsOff(m.showId) || app.prefs.subsOff(m.parentId))) return false
        val names = SubMatch.names(m, v.file)
        return v.subtitles.none { t ->
            val said = listOfNotNull(t.title, t.label)
            language(t) == TrackMatcher.language(lang) &&
                if (t.external) !(t.temporary && said.any { SubMatch.fit(it, names) == SubMatch.Fit.Other }) else !t.forced && said.none { PilotRunner.SIGNS.containsMatchIn(it) }
        }
    }

    private fun mtOff(m: Item) = app.prefs.mtOff(m.libraryId) || m.type == ItemType.Episode && (app.prefs.mtOff(m.showId) || app.prefs.mtOff(m.parentId))
}
