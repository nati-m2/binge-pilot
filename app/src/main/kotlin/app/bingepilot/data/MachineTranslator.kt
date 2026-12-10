package app.bingepilot.data

import app.bingepilot.core.SubText
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * English -> another language on the device (ML Kit). Targets: the app's own languages other than English
 * that ML Kit has (today Hebrew; a language added to [Languages] gets it too). A model cannot ship inside
 * the app: each downloads once (~30-40 MB, the app's no_backup folder). Measured on the Shield, Hebrew:
 * ~37 s for an episode.
 */
class MachineTranslator {
    private val models = RemoteModelManager.getInstance()
    /** One translation at a time (the player and the next episode's preparation). */
    private val busy = Mutex()

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { c ->
        addOnSuccessListener { c.resume(it) }; addOnFailureListener { c.resumeWithException(it) }
    }

    private fun mlkit(lang: String) = TranslateLanguage.fromLanguageTag(if (lang == "iw") "he" else lang)
    private fun model(lang: String) = TranslateRemoteModel.Builder(mlkit(lang)!!).build()

    /** Subtitle languages (ISO 639-1) it can translate into. */
    val targets: List<String> = Languages.all.map { it.tag }.filter { it != "en" && mlkit(it) != null }

    fun supports(lang: String) = lang in targets

    suspend fun ready(lang: String): Boolean =
        supports(lang) && runCatching { models.isModelDownloaded(model(lang)).await() }.getOrDefault(false)

    suspend fun download(lang: String) { models.download(model(lang), DownloadConditions.Builder().build()).await() }

    suspend fun delete(lang: String) { runCatching { models.deleteDownloadedModel(model(lang)).await() } }

    /** Each cue's text in [lang], times kept; [progress] 0..1. Downloads the model if needed. */
    suspend fun translate(cues: List<SubText.Cue>, lang: String, progress: (Float) -> Unit = {}): List<SubText.Cue> = busy.withLock {
        val tr = Translation.getClient(TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH).setTargetLanguage(mlkit(lang)!!).build())
        // Hebrew (and other right-to-left) lines go in the order their subtitle files use
        val rtl = lang in setOf("he", "iw", "ar", "fa", "ur")
        try {
            tr.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
            val out = arrayOfNulls<String>(cues.size)
            var done = 0
            // A few at once: ML Kit runs them on several threads
            for (chunk in cues.indices.chunked(4)) coroutineScope {
                chunk.map { i -> async {
                    val t = SubText.wrap(SubText.tidy(tr.translate(SubText.flat(cues[i].text)).await()))
                    out[i] = if (rtl) t.lines().joinToString("\n") { SubText.ltrOrder(it) } else t
                } }.awaitAll()
                done += chunk.size
                progress(done.toFloat() / cues.size)
            }
            cues.mapIndexed { i, c -> c.copy(text = out[i] ?: "") }
        } finally {
            tr.close() // frees what it can at once
        }
    }
}
