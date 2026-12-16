package app.bingepilot.mtcli

import app.bingepilot.core.SubText
import app.bingepilot.data.MachineTranslator
import app.bingepilot.data.OpusMt
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.io.File
import kotlin.system.exitProcess

/**
 * The app's translation engine on the command line. MODELS is a folder with <lang>/ inside, holding the four
 * release files (encoder_model.ort, decoder_model_merged.ort, src.vocab, tgt.vocab): the released ones or a
 * candidate build. Nothing is downloaded or checked against OpusModels: a candidate has other checksums.
 *
 *   srt   MODELS LANG IN.srt OUT.srt   a subtitle file, the whole chain of SubPilot.translate: SDH removed, sentences
 *                                      over cues joined, credits kept as is, back onto the cues, our credit added
 *   lines MODELS LANG IN.txt OUT.txt   one text per line, straight through OpusMt (for line-by-line comparisons)
 *
 * LANG may be another version of a language's model ("he2"): it then translates that language, as the app does
 * when Settings choose that version (OpusMt.route), credit included.
 *
 * Timing goes to stderr as one JSON line.
 */
fun main(args: Array<String>) {
    if (args.size != 5 || args[0] !in setOf("srt", "lines")) {
        System.err.println("usage: mtcli srt|lines MODELS LANG IN OUT"); exitProcess(2)
    }
    val (cmd, models, id, inp, out) = args
    val opus = OpusMt(File(models), OkHttpClient())
    val lang = OpusMt.VARIANTS[id] ?: id
    if (id != lang) opus.route = { if (it == lang) id else it }
    if (!opus.ready(lang)) { System.err.println("no model files for $lang in $models/${opus.code(lang)}"); exitProcess(1) }
    val t0 = System.nanoTime()
    val n: Int
    runBlocking {
        when (cmd) {
            "srt" -> {
                // As SubPilot.translate (its whole-file path): SDH off, the translator, then the credit
                val cues = SubText.withoutSdh(SubText.parse(File(inp).readText()))
                val tr = MachineTranslator(opus)
                val res = tr.translate(cues, lang)
                File(out).writeText(SubText.toSrt(SubText.withCredit(res, lang, tr.creditName(lang))))
                n = cues.size
            }
            else -> {
                val texts = File(inp).readLines()
                val res = opus.translate(texts, lang)
                File(out).writeText(res.joinToString("\n", postfix = "\n") { it.replace('\n', ' ') })
                n = texts.size
            }
        }
    }
    val ms = (System.nanoTime() - t0) / 1_000_000
    System.err.println("""{"cmd":"$cmd","lang":"$lang","items":$n,"ms":$ms,"ms_per_item":${if (n > 0) ms / n else 0}}""")
}
