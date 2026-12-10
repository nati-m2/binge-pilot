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
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * English -> Hebrew on the device (ML Kit). The model cannot ship inside the app: it downloads once
 * (~39 MB, the app's no_backup folder). Measured on the Shield: ~40 s and +160 MB PSS for an episode.
 */
class MachineTranslator {
    private val models = RemoteModelManager.getInstance()
    private val hebrew = TranslateRemoteModel.Builder(TranslateLanguage.HEBREW).build()

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { c ->
        addOnSuccessListener { c.resume(it) }; addOnFailureListener { c.resumeWithException(it) }
    }

    suspend fun ready(): Boolean = runCatching { models.isModelDownloaded(hebrew).await() }.getOrDefault(false)

    suspend fun download() { models.download(hebrew, DownloadConditions.Builder().build()).await() }

    suspend fun delete() { runCatching { models.deleteDownloadedModel(hebrew).await() } }

    /** Each cue's text translated, times kept; [progress] 0..1. Downloads the model if needed. */
    suspend fun translate(cues: List<SubText.Cue>, progress: (Float) -> Unit = {}): List<SubText.Cue> {
        val tr = Translation.getClient(TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH).setTargetLanguage(TranslateLanguage.HEBREW).build())
        try {
            tr.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
            val out = arrayOfNulls<String>(cues.size)
            var done = 0
            // A few at once: ML Kit runs them on several threads
            for (chunk in cues.indices.chunked(4)) coroutineScope {
                chunk.map { i -> async {
                    out[i] = SubText.wrap(SubText.tidy(tr.translate(SubText.flat(cues[i].text)).await()))
                        .lines().joinToString("\n") { SubText.ltrOrder(it) }
                } }.awaitAll()
                done += chunk.size
                progress(done.toFloat() / cues.size)
            }
            return cues.mapIndexed { i, c -> c.copy(text = out[i] ?: "") }
        } finally {
            tr.close() // frees the model's memory at once
        }
    }
}
