package app.bingepilot.data

import app.bingepilot.core.Crumbs
import app.bingepilot.core.MtBuffer
import app.bingepilot.core.SubText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * English -> another app language on the device, with [OpusMt] (~95 MB a language, downloaded once,
 * from Settings › Subtitles or by SubPilot when it first needs one). No model ships inside the app.
 * ML Kit is not used: its sentences often made no sense to a reader without English.
 */
class MachineTranslator(val opus: OpusMt) {
    /** One translation at a time (the player and the next episode's preparation). */
    private val busy = Mutex()

    /** Subtitle languages (ISO 639-1) it can translate into: those with a model on offer or on the device. */
    val targets: List<String> get() = SubLangs.codes.filter { supports(it) }

    fun supports(lang: String) = lang != "en" && lang in SubLangs.codes && opus.supports(lang)

    /**
     * The models the settings list: those into the subtitle languages [langs] ([Prefs.subLangs]), and any on the
     * device, on offer or not, so that it can be removed.
     */
    fun models(langs: List<String>): List<String> =
        targets.flatMap { l -> ((if (l in langs) opus.offered(l) else emptyList()) + opus.installed(l)).distinct() }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Reads the list of models in the background, unless read in the last [maxAgeMs]. Only the list: models come and go by the user. */
    fun refreshLater(maxAgeMs: Long) {
        scope.launch { runCatching { opus.refresh(maxAgeMs) } } // offline: the list stays
    }

    /** The model that translates [lang] now ([OpusMt.model]) is on the device. */
    fun ready(lang: String): Boolean = opus.ready(opus.model(lang))

    /** The model for [lang] is downloading now (from the settings, or an earlier run). */
    fun downloading(lang: String): Boolean = opus.model(lang) in opus.downloading.value

    /** The model that translates [lang]; [progress] 0..1 while it downloads. */
    suspend fun download(lang: String, progress: (Float) -> Unit = {}) = coroutineScope {
        val m = opus.model(lang)
        val watch = launch { opus.downloading.collect { d -> d[m]?.let { progress(it / 100f) } } }
        try { opus.download(m) } finally { watch.cancel() }
    }

    /** A model by its id ([models]). */
    fun delete(model: String) = opus.delete(model)

    /** The credit's name for a translation into [lang]: "OpusSubPilot Dracula"; by its version with no name on the list. */
    fun creditName(lang: String) = SubText.CREDIT_NAME + opus.model(lang).let { m ->
        opus.name(m)?.let { " $it" } ?: opus.version(m).let { if (it < 2) "" else " $it" } }

    /** Each cue's text in [lang], times kept; [progress] 0..1. The model must be [ready]. */
    suspend fun translate(cues: List<SubText.Cue>, lang: String, progress: (Float) -> Unit = {}): List<SubText.Cue> = busy.withLock {
        crumb(lang, cues.size) { translateNow(cues, lang, progress) }
    }

    /** Marks a translation as running, for a crash report ([Crumbs]). */
    private inline fun <T> crumb(lang: String, lines: Int, run: () -> T): T {
        Crumbs.set("translate", "opus $lang, $lines lines, batch ${OpusMt.BATCH}")
        try { return run() } finally { Crumbs.set("translate", null) }
    }

    private suspend fun translateNow(cues: List<SubText.Cue>, lang: String, progress: (Float) -> Unit): List<SubText.Cue> {
        // Speakers apart, a sentence cut over cues whole (SubText.pieces), then back onto the cues
        val pieces = SubText.pieces(cues)
        // A credit or web address is kept as is: opus makes up credits for them
        val keep = pieces.map { SubText.isCredit(it.text) }
        val todo = pieces.indices.filter { !keep[it] }
        // A line repeated (signs redrawn frame by frame) once
        val texts = todo.map { pieces[it].text }.distinct()
        val got = texts.zip(opus.translate(texts, lang, progress)).toMap()
        val out = pieces.map { it.text }.toMutableList()
        todo.forEach { i -> out[i] = got.getValue(pieces[i].text) }
        return onto(cues, pieces, out, lang)
    }

    /**
     * [translate] filled like a player's buffer ([MtBuffer]): from [posMs] (the viewer, English times)
     * forward. After each batch [update] gets the cues ready so far (the others: English when [english],
     * else left out) and how many of all are ready. Returns the whole translation, as [translate] does.
     * Stopped half way, nothing is kept.
     */
    suspend fun stream(
        cues: List<SubText.Cue>, lang: String, posMs: () -> Long, english: Boolean,
        update: suspend (ready: List<SubText.Cue>, done: Int, total: Int) -> Unit,
    ): List<SubText.Cue> = busy.withLock { crumb(lang, cues.size) { streamNow(cues, lang, posMs, english, update) } }

    private suspend fun streamNow(
        cues: List<SubText.Cue>, lang: String, posMs: () -> Long, english: Boolean,
        update: suspend (ready: List<SubText.Cue>, done: Int, total: Int) -> Unit,
    ): List<SubText.Cue> {
        val pieces = SubText.pieces(cues)
        val keep = pieces.map { SubText.isCredit(it.text) }
        val buf = MtBuffer(cues, pieces, keep)
        suspend fun show() {
            val texts = onto(cues, pieces, buf.out.map { it ?: "" }, lang)
            update(cues.indices.mapNotNull { i -> if (buf.ready(i)) texts[i] else cues[i].takeIf { english } }, buf.done, buf.total)
        }
        // Not cancellable while it opens: a session dropped at that moment would keep ~100MB until the process ends
        if (!buf.complete) withContext(Dispatchers.Default + NonCancellable) { opus.open(lang) }.use { s ->
            while (true) {
                coroutineContext.ensureActive()
                val batch = buf.next(posMs())
                if (batch.isEmpty()) break
                withContext(Dispatchers.Default) { s.run(batch.map { pieces[it].text }) }.forEachIndexed { k, r -> buf.put(batch[k], r) }
                show()
            }
        }
        return onto(cues, pieces, buf.out.map { it ?: "" }, lang)
    }

    /** The pieces' texts back onto [cues]; right-to-left lines in the order their subtitle files use. */
    private fun onto(cues: List<SubText.Cue>, pieces: List<SubText.Piece>, out: List<String>, lang: String): List<SubText.Cue> {
        val texts = SubText.assemble(cues, pieces, out)
        val rtl = lang in setOf("he", "iw", "ar", "fa", "ur")
        return cues.mapIndexed { i, c ->
            c.copy(text = if (rtl) texts[i].lines().joinToString("\n") { SubText.ltrOrder(it) } else texts[i])
        }
    }
}
