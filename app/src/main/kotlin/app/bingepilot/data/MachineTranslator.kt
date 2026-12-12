package app.bingepilot.data

import app.bingepilot.core.SubText
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * English -> another app language on the device, with [OpusMt] (~95 MB a language, downloaded once,
 * from Settings › Subtitles or by SubPilot when it first needs one). No model ships inside the app.
 * ML Kit was removed on 2026-12-12: its sentences often made no sense to a reader without English.
 */
class MachineTranslator(val opus: OpusMt) {
    /** One translation at a time (the player and the next episode's preparation). */
    private val busy = Mutex()

    /** Subtitle languages (ISO 639-1) it can translate into. */
    val targets: List<String> = Languages.all.map { it.tag }.filter { it != "en" && opus.supports(it) }

    fun supports(lang: String) = lang in targets

    /** Its model is on the device. */
    fun ready(lang: String): Boolean = opus.ready(lang)

    /** The model of [lang]; [progress] 0..1 while it downloads. */
    suspend fun download(lang: String, progress: (Float) -> Unit = {}) = coroutineScope {
        val watch = launch { opus.downloading.collect { m -> m[opus.code(lang)]?.let { progress(it / 100f) } } }
        try { opus.download(lang) } finally { watch.cancel() }
    }

    fun delete(lang: String) = opus.delete(lang)

    /** Each cue's text in [lang], times kept; [progress] 0..1. The model must be [ready]. */
    suspend fun translate(cues: List<SubText.Cue>, lang: String, progress: (Float) -> Unit = {}): List<SubText.Cue> = busy.withLock {
        // Speakers apart, a sentence cut over cues whole (SubText.pieces), then back onto the cues
        val pieces = SubText.pieces(cues)
        // A credit or web address is kept as is: opus makes up credits for them
        val keep = pieces.map { SubText.isCredit(it.text) }
        val todo = pieces.indices.filter { !keep[it] }
        val got = opus.translate(todo.map { pieces[it].text }, lang, progress)
        val out = pieces.map { it.text }.toMutableList()
        todo.forEachIndexed { k, i -> out[i] = got[k] }
        val texts = SubText.assemble(cues, pieces, out)
        // Hebrew (and other right-to-left) lines go in the order their subtitle files use
        val rtl = lang in setOf("he", "iw", "ar", "fa", "ur")
        cues.mapIndexed { i, c ->
            c.copy(text = if (rtl) texts[i].lines().joinToString("\n") { SubText.ltrOrder(it) } else texts[i])
        }
    }
}
