package app.bingepilot.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import app.bingepilot.core.SentencePiece
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * opus-mt (Helsinki-NLP) on the device with ONNX Runtime: the app's translation engine.
 * Per language: int8 encoder and decoder in ORT format (vocabulary cut to each side's own pieces,
 * greedy pick inside the graph), src.vocab and tgt.vocab; ~95 MB, downloaded once into [dir]/<lang>
 * and checked against [OpusModels]. Built by models/build.py.
 */
class OpusMt(private val dir: File, private val http: OkHttpClient, private val local: File? = null) {

    /** The model folder and asset name of [lang] ("iw" is Hebrew's old code); also a model's own id ("he2"). */
    fun code(lang: String) = if (lang == "iw") "he" else lang
    private fun langDir(lang: String) = File(dir, code(lang))

    /** Which model translates a language: its own, or another version of it ([VARIANTS]); set by the app from Prefs. */
    @Volatile var route: (String) -> String = { it }
    /** The model that translates [lang] now (ready/download/delete take a model id as it is). */
    fun model(lang: String): String {
        val chosen = route(code(lang)).takeIf { supports(it) } ?: code(lang)
        if (ready(chosen)) return chosen
        // Not on the device yet: another version of the language that is translates meanwhile
        val family = VARIANTS[chosen] ?: chosen
        return (listOf(family) + VARIANTS.filterValues { it == family }.keys).firstOrNull { it != chosen && ready(it) } ?: chosen
    }

    fun supports(lang: String) = code(lang) in OpusModels.LANGS

    fun ready(lang: String) = supports(lang) && FILES.all { File(langDir(lang), it).length() > 0 }

    /** Downloads live as long as the app, not the screen that started them; one per language at a time. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = HashMap<String, Deferred<Unit>>()
    private val _downloading = MutableStateFlow<Map<String, Int>>(emptyMap())
    /** Language -> percent, while its model downloads. */
    val downloading: StateFlow<Map<String, Int>> = _downloading

    /**
     * All files of [lang]. A second call while one runs waits for the same download; leaving the caller
     * (e.g. the Settings screen) does not stop it. Throws if it fails, and leaves no part files.
     */
    suspend fun download(lang: String) {
        val c = code(lang)
        val job = synchronized(jobs) {
            jobs[c] ?: scope.async { fetch(c) }.also { j ->
                jobs[c] = j
                j.invokeOnCompletion { synchronized(jobs) { jobs.remove(c) }; _downloading.update { it - c } }
            }
        }
        job.await()
    }

    /**
     * Each file through a .part file; progress in [downloading] when the percent changes.
     * A file put with adb in [local] as <lang>-<file> is taken from there (and removed) instead of downloaded.
     * Size and SHA-256 must match [OpusModels.FILES], or the file is thrown away.
     */
    private suspend fun fetch(c: String) {
        val d = File(dir, c).apply { mkdirs() }
        var done = 0L
        var shown = -1
        val total = FILES.sumOf { OpusModels.FILES.getValue("$c-$it").first }
        _downloading.update { it + (c to 0) }
        try {
            for (name in FILES) {
                val f = File(d, name)
                if (f.length() > 0) continue
                val (size, sha) = OpusModels.FILES.getValue("$c-$name")
                val part = File(d, "$name.part")
                val md = MessageDigest.getInstance("SHA-256")
                val side = local?.let { File(it, "$c-$name") }?.takeIf { it.length() > 0 }
                val call = if (side != null) null else http.newCall(Request.Builder().url(url(c, name)).build()).execute()
                (call ?: java.io.Closeable {}).use {
                    check(call == null || call.isSuccessful) { "opus download ${call?.code}" }
                    part.outputStream().use { out ->
                        (side?.inputStream() ?: call!!.body!!.byteStream()).use { inp ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = inp.read(buf); if (n < 0) break
                                out.write(buf, 0, n); md.update(buf, 0, n); done += n
                                val pc = (done * 100 / total).toInt().coerceAtMost(100)
                                if (pc != shown) { shown = pc; _downloading.update { it + (c to pc) } }
                            }
                        }
                    }
                }
                val hex = md.digest().joinToString("") { "%02x".format(it) }
                if (part.length() != size || hex != sha) {
                    side?.delete() // a bad side file would fail every time
                    error("opus $c-$name: wrong size or checksum")
                }
                check(part.renameTo(f)) { "opus rename $name" }
                side?.delete()
            }
        } catch (t: Throwable) {
            d.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
            throw t
        }
    }

    /** Stops a running download of [lang] too. */
    fun delete(lang: String) {
        synchronized(jobs) { jobs[code(lang)]?.cancel() }
        langDir(lang).deleteRecursively()
    }

    /** Each text in [lang] ("" for an empty one); [progress] 0..1. The model is loaded for this call only. */
    suspend fun translate(texts: List<String>, lang: String, progress: (Float) -> Unit = {}): List<String> = withContext(Dispatchers.Default) {
        // Nothing to say: no model load (seconds and ~100 MB)
        if (texts.all { it.isBlank() }) return@withContext texts.map { "" }
        open(lang).use { s ->
            val out = arrayOfNulls<String>(texts.size)
            // Similar lengths together: less padding
            val order = texts.indices.filter { texts[it].isNotBlank() }.sortedBy { s.size(texts[it]) }
            texts.indices.filter { texts[it].isBlank() }.forEach { out[it] = "" }
            var done = 0
            for (chunk in order.chunked(BATCH)) {
                coroutineContext.ensureActive()
                s.run(chunk.map { texts[it] }).forEachIndexed { k, r -> out[chunk[k]] = r }
                done += chunk.size
                progress(done.toFloat() / order.size.coerceAtLeast(1))
            }
            out.map { it ?: "" }
        }
    }

    /** The model that translates [lang] ([model]), loaded for batches one after another (a buffer filled while it plays). */
    fun open(lang: String): Session = Session(File(dir, model(lang)))

    inner class Session internal constructor(private val d: File) : AutoCloseable {
        private val sp = File(d, "src.vocab").useLines { SentencePiece.load(it, UNK.toInt()) }
        private val prefix = File(d, "src.vocab").useLines { SentencePiece.prefix(it) } // e.g. >>pt_BR<< for en-ROMANCE
        private val tgt = File(d, "tgt.vocab").readLines()
        private val env = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
        private val maps = ArrayList<MappedByteBuffer>() // ORT reads weights from these for the sessions' lifetime
        private val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(THREADS)
            // Weights used in place from the mapped file: clean pages the system can drop
            addConfigEntry("session.use_ort_model_bytes_directly", "1")
            addConfigEntry("session.use_ort_model_bytes_for_initializers", "1")
        }
        private fun load(name: String): OrtSession = RandomAccessFile(File(d, name), "r").use { f ->
            val buf = f.channel.map(FileChannel.MapMode.READ_ONLY, 0, f.length()); maps += buf
            env.createSession(buf, opts)
        }
        private val enc = load("encoder_model.ort")
        private val dec = load("decoder_model_merged.ort")

        private fun ids(text: String) = listOfNotNull(prefix) + sp.encode(text).take(MAX_IN - 2) + EOS.toInt()

        /** Tokens of [text]: batches of alike sizes pad less. */
        fun size(text: String) = ids(text).size

        /** One batch ([BATCH] at most is what was measured); blank texts give "". */
        fun run(texts: List<String>): List<String> {
            val live = texts.indices.filter { texts[it].isNotBlank() }
            val out = MutableList(texts.size) { "" }
            if (live.isEmpty()) return out
            val res = greedy(env, enc, dec, live.map { ids(texts[it]) })
            live.forEachIndexed { k, i -> out[i] = SentencePiece.decode(res[k].filter { it > PAD }.map { tgt[it.toInt()] }) }
            return out
        }

        override fun close() {
            enc.close(); dec.close(); opts.close()
            maps.clear()
        }
    }

    /** Greedy decoding with the key/value cache; the graph returns the next id per row (am_idx). */
    private fun greedy(env: OrtEnvironment, enc: OrtSession, dec: OrtSession, batch: List<List<Int>>): List<List<Long>> {
        val n = batch.size; val len = batch.maxOf { it.size }
        val inp = LongArray(n * len) { PAD }; val mask = LongArray(n * len)
        batch.forEachIndexed { i, x -> x.forEachIndexed { j, v -> inp[i * len + j] = v.toLong(); mask[i * len + j] = 1 } }
        val shape = longArrayOf(n.toLong(), len.toLong())
        val pastNames = dec.inputNames.filter { it.startsWith("past_key_values") }
        val outNames = dec.outputNames.toList()
        val inpT = OnnxTensor.createTensor(env, LongBuffer.wrap(inp), shape)
        val maskT = OnnxTensor.createTensor(env, LongBuffer.wrap(mask), shape)
        val encRes = enc.run(mapOf("input_ids" to inpT, "attention_mask" to maskT))
        val empty = pastNames.associateWith { OnnxTensor.createTensor(env, FloatBuffer.allocate(0), longArrayOf(n.toLong(), 8, 0, 64)) }
        val past = HashMap<String, OnnxTensor>(empty)
        val outs = List(n) { ArrayList<Long>() }
        val done = BooleanArray(n)
        var cur = LongArray(n) { PAD }
        var first: OrtSession.Result? = null // keeps the encoder keys/values of step 0
        var prev: OrtSession.Result? = null
        try {
            for (step in 0 until minOf(MAX_OUT, 2 * len + 10)) {
                val curT = OnnxTensor.createTensor(env, LongBuffer.wrap(cur), longArrayOf(n.toLong(), 1))
                val flag = OnnxTensor.createTensor(env, booleanArrayOf(step > 0))
                val res = try {
                    dec.run(mapOf("input_ids" to curT, "encoder_attention_mask" to maskT,
                        "encoder_hidden_states" to encRes.get(0) as OnnxTensor, "use_cache_branch" to flag) + past)
                } finally { curT.close(); flag.close() }
                val next = LongArray(n)
                try {
                    (res.get(0) as OnnxTensor).longBuffer.get(next)
                    // After step 0 only the decoder's own keys/values change
                    for (k in 1 until outNames.size) {
                        val name = outNames[k].replace("present", "past_key_values")
                        if (step == 0 || ".decoder." in name) past[name] = res.get(k) as OnnxTensor
                    }
                } catch (t: Throwable) {
                    res.close(); throw t // not yet first or prev: the finally below would not close it
                }
                for (i in 0 until n) if (!done[i]) { if (next[i] == EOS) done[i] = true else outs[i] += next[i] }
                if (step == 0) first = res else { prev?.close(); prev = res }
                cur = next
                if (done.all { it }) break
            }
        } finally {
            prev?.close(); first?.close(); empty.values.forEach { it.close() }
            encRes.close(); inpT.close(); maskT.close()
        }
        return outs
    }

    companion object {
        /** Release assets of the public repo (never marked Latest: the updater reads that): <lang>-<file>. */
        const val BASE = "https://github.com/nati-m2/binge-pilot/releases/download/opus-mt-1/"
        /** A model's file: opus-mt-1, or the release [OpusModels.RELEASE] names for it. */
        fun url(c: String, name: String) = OpusModels.RELEASE[c]?.let { BASE.replace("/opus-mt-1/", "/$it/") + "$c-$name" } ?: "$BASE$c-$name"
        /** Other versions of a language's model, shown and installed beside it: id -> language. */
        val VARIANTS = mapOf("he2" to "he")
        /** "2" for he2, "" for a language's own model. */
        fun version(model: String) = if (model in VARIANTS) model.takeLastWhile { it.isDigit() } else ""
        val FILES = listOf("encoder_model.ort", "decoder_model_merged.ort", "src.vocab", "tgt.vocab")
        // Token ids of the cut vocabulary (both sides)
        private const val EOS = 0L
        private const val UNK = 1L
        private const val PAD = 2L // also the decoder's start
        private const val THREADS = 3 // one core left for playback
        const val BATCH = 16 // measured: same quality as 1, 2.8x faster
        private const val MAX_IN = 256
        private const val MAX_OUT = 256
    }
}
