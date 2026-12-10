package app.bingepilot.data

import android.content.Context
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Debug experiment (2026-12-10): English subtitle -> Hebrew with ML Kit on the device. Two ways:
 * line by line, and whole sentences (lines joined until . ? !) split back over their lines by length.
 * Logs time and memory ("MT"), writes he_line.srt and he_sent.srt next to the input.
 */
object MtProbe {
    private class Cue(val time: String, val text: String)

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { c ->
        addOnSuccessListener { c.resume(it) }; addOnFailureListener { c.resumeWithException(it) }
    }

    private fun parse(srt: String): List<Cue> = srt.replace("\r", "").split(Regex("""\n\s*\n""")).mapNotNull { b ->
        val l = b.trim().lines()
        val t = l.indexOfFirst { "-->" in it }
        if (t < 0) null else Cue(l[t], l.drop(t + 1).joinToString(" ") { it.trim() }.replace(Regex("""<[^>]+>|\{[^}]+\}"""), "").trim())
    }

    private fun write(f: File, cues: List<Cue>, texts: List<String>) =
        f.writeText(cues.indices.joinToString("\n\n") { "${it + 1}\n${cues[it].time}\n${texts[it]}" } + "\n")

    private fun pssMb() = android.os.Debug.getPss() / 1024

    fun run(ctx: Context, path: String) {
        CoroutineScope(Dispatchers.Default).launch {
            val inFile = File(ctx.filesDir, path)
            runCatching {
                val cues = parse(inFile.readText())
                Log.d("BingePilot", "MT start: ${cues.size} lines, abi ${android.os.Build.SUPPORTED_ABIS.joinToString()}, pss ${pssMb()}MB")
                val tr = Translation.getClient(TranslatorOptions.Builder()
                    .setSourceLanguage(TranslateLanguage.ENGLISH).setTargetLanguage(TranslateLanguage.HEBREW).build())
                var t0 = System.currentTimeMillis()
                tr.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
                Log.d("BingePilot", "MT model ready in ${System.currentTimeMillis() - t0}ms, pss ${pssMb()}MB")

                // 1. Line by line
                t0 = System.currentTimeMillis()
                val byLine = cues.map { c -> if (c.text.isBlank()) "" else tr.translate(c.text).await() }
                Log.d("BingePilot", "MT by line: ${System.currentTimeMillis() - t0}ms, pss ${pssMb()}MB")
                write(File(inFile.parentFile, "he_line.srt"), cues, byLine)

                // 2. Whole sentences, split back over their lines by the English length of each
                t0 = System.currentTimeMillis()
                val out = MutableList(cues.size) { "" }
                var i = 0
                var sentences = 0
                while (i < cues.size) {
                    var j = i
                    while (j < cues.size - 1 && !cues[j].text.trimEnd('"', '\'', ' ', '♪').let { it.isEmpty() || it.last() in ".?!…" }) j++
                    val group = (i..j).toList()
                    val he = tr.translate(group.joinToString(" ") { cues[it].text }).await()
                    sentences++
                    if (group.size == 1) out[i] = he else {
                        val words = he.split(' ')
                        val total = group.sumOf { cues[it].text.length }.coerceAtLeast(1)
                        var w = 0; var acc = 0
                        for ((k, g) in group.withIndex()) {
                            acc += cues[g].text.length
                            val end = if (k == group.lastIndex) words.size else (words.size * acc / total).coerceIn(w, words.size)
                            out[g] = words.subList(w, end).joinToString(" "); w = end
                        }
                    }
                    i = j + 1
                }
                Log.d("BingePilot", "MT by sentence: $sentences sentences in ${System.currentTimeMillis() - t0}ms, pss ${pssMb()}MB")
                write(File(inFile.parentFile, "he_sent.srt"), cues, out)
                tr.close()
                Log.d("BingePilot", "MT done, pss ${pssMb()}MB")
            }.onFailure { Log.w("BingePilot", "MT failed: $it", it) }
        }
    }
}
