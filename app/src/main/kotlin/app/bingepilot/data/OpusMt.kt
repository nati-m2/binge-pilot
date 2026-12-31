package app.bingepilot.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoraAdapter
import ai.onnxruntime.OrtSession
import app.bingepilot.core.ModelCard
import app.bingepilot.core.ModelLibrary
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * opus-mt (Helsinki-NLP) on the device with ONNX Runtime: the app's translation engine.
 * Per language: int8 encoder and decoder in ORT format (vocabulary cut to each side's own pieces,
 * greedy pick inside the graph), src.vocab and tgt.vocab; ~95 MB, downloaded once into [dir]/<model id>
 * and checked against its card ([ModelLibrary]). Built by models/build.py.
 * A model with a tag step ([Tagger]) brings that step's models too, one copy for all that share them, in [dir]/_tags/<their id>.
 */
class OpusMt(private val dir: File, private val http: OkHttpClient, private val local: File? = null,
             private val library: ModelLibrary = ModelLibrary(File(dir, "models.json")), private val own: List<ModelCard> = emptyList()) {

    /** The library's, and those put on this device by hand ([ownCards]; debug builds). */
    private fun listed() = library.cards.filter { c -> own.none { it.id == c.id } } + own
    private val _cards = MutableStateFlow(listed())
    /** The models on offer ([ModelLibrary]). */
    val cards: StateFlow<List<ModelCard>> = _cards
    private val _changes = MutableStateFlow(0)
    /** Moves when a model came to the device or left it. */
    val changes: StateFlow<Int> = _changes

    /** Where the list of models stands: none ships inside the app, so until it was read once there is none. */
    enum class Listing { Searching, Failed, Ready }
    private val _listing = MutableStateFlow(if (library.listed) Listing.Ready else Listing.Searching)
    val listing: StateFlow<Listing> = _listing

    /** Reads the list of models again, if the last read is older than [maxAgeMs]. Throws when it can't. */
    suspend fun refresh(maxAgeMs: Long) = withContext(Dispatchers.IO) {
        if (!library.listed) _listing.value = Listing.Searching
        try { library.refresh(maxAgeMs) } catch (e: Exception) { if (!library.listed) _listing.value = Listing.Failed; throw e }
        _cards.value = listed()
        _listing.value = Listing.Ready
    }

    /** Hebrew's old code is "iw"; a model's own id ("he2") stays as it is. */
    fun code(lang: String) = if (lang == "iw") "he" else lang
    /** Its card on offer, else the one kept beside it on the device (also with no list). */
    fun card(id: String) = cards.value.firstOrNull { it.id == id } ?: held(id)

    /** The cards of the models on this device as they were downloaded: one no longer on offer keeps its name and its tag step. */
    private var held: Map<String, ModelCard>? = null
    private val holding = Any()
    // Read and forgotten under one lock: a read that began before a card was written must not outlive forget()
    private fun held(): Map<String, ModelCard> = synchronized(holding) {
        held ?: dir.listFiles().orEmpty().mapNotNull { d -> read(File(d, CARD))?.takeIf { it.id == d.name } }.associateBy { it.id }.also { held = it }
    }
    private fun held(id: String): ModelCard? = held()[id]
    private fun forget() = synchronized(holding) { held = null }

    /** The tag step's models that [id] came with; none: it has no such step (or an older app downloaded it). */
    private fun tagDir(tagger: ModelCard.Tagger) = File(File(dir, TAGS), tagger.id)
    /** The card of the model that translates [lang] now, as downloaded: its steps are what runs. Not one a newer app downloaded:
     * read the wrong way, a tagger gives nonsense or fails on every episode. Null too for one with no card (downloaded before cards were kept). */
    fun running(lang: String): ModelCard? = held(model(lang))?.takeIf { it.engine <= ModelLibrary.ENGINE }
    private fun step(lang: String) = running(lang)?.tagger
    /** Where the tag step's models are for the model that translates [lang] now; null: it has none (this app can run). */
    fun tagModels(lang: String): File? = step(lang)?.let { tagDir(it) }
    /** The tag step for [lang], with the thresholds its card tells. */
    internal fun tagger(lang: String): Tagger? = step(lang)?.let { Tagger(tagDir(it), it.from, it.one, it.base) }

    /** What a model translates into, and its version; one no longer on offer by its name. */
    fun family(id: String): String = card(id)?.lang ?: ModelCard.named(id).first
    fun name(id: String): String? = card(id)?.name
    /** Our own models by name, on offer or on this device ([ModelCard.ours]). */
    fun ours(): List<String> = ModelCard.ours(cards.value + held().values)
    private fun isOwn(id: String) = own.any { it.id == id }
    fun version(id: String): Int = card(id)?.version ?: ModelCard.named(id).second

    /** How strong a model is beside its language's others ([ModelCard.strength]). */
    fun strength(id: String): Int = card(id)?.strength ?: version(id)
    /** The same for the one a translation into [lang] is credited to, by its name or version; null: this app does not know it. */
    fun strength(lang: String, name: String?, version: Int?): Int? =
        (cards.value + held().values).firstOrNull { it.lang == code(lang) && if (name != null) it.name == name else it.version == version }?.strength ?: version

    /** Bytes still to download for the model [id]. */
    fun toDownload(id: String): Long = card(id)?.let { c -> parts(c).filter { it.to.length() == 0L && twin(it) == null }.sumOf { it.want.size } } ?: 0L
    /** What the model [id] weighs, all of it, as shown in the list: also where part of it is here already and less comes down. */
    fun size(id: String): Long = card(id)?.size ?: 0L

    /** The models on offer for [lang], the recommended one first; and those on the device, on offer or not. */
    fun offered(lang: String): List<String> = cards.value.filter { it.lang == code(lang) }.map { it.id }
    fun installed(): List<String> = dir.listFiles()?.filter { it.isDirectory && ready(it.name) }?.map { it.name }?.sorted().orEmpty()
    fun installed(lang: String): List<String> = installed().filter { family(it) == code(lang) }.sortedByDescending { version(it) }

    /** The model the user ticked for a language, kept beside the models. */
    private fun chosen(lang: String): String? = File(dir, "chosen-$lang").runCatching { readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
    fun choose(id: String) { runCatching { dir.mkdirs(); File(dir, "chosen-${family(id)}").writeText(id) } }

    /**
     * The user ticked [id]: it is downloaded and translates its language from then on; the language's other
     * versions leave the device once it is there. Goes on when the caller leaves, as [download].
     */
    suspend fun install(id: String) {
        val lang = family(id)
        choose(id)
        scope.async {
            download(id)
            // Another one ticked meanwhile: that one decides
            if (chosen(lang) == id) installed(lang).filter { it != id }.forEach { delete(it) }
        }.await()
    }

    /** A model to use whatever the list says (the test bench). */
    @Volatile var forced: String? = null

    /**
     * The model that translates [lang] now: the one the user ticked, else one on the device, on offer or not
     * (never replaced by itself), else the recommended one, to download.
     */
    fun model(lang: String): String {
        forced?.takeIf { family(it) == code(lang) }?.let { return it }
        chosen(code(lang))?.takeIf { ready(it) && family(it) == code(lang) }?.let { return it }
        val offered = offered(lang)
        return offered.firstOrNull { ready(it) } ?: installed(lang).firstOrNull() ?: offered.firstOrNull() ?: code(lang)
    }

    fun supports(lang: String) = offered(lang).isNotEmpty() || installed(lang).isNotEmpty()

    /** All the files of the model [id] are on the device: those its card names, the four every model has without one. */
    fun ready(id: String) = (held(id)?.files?.keys ?: FILES).all { File(File(dir, id), it).length() > 0 } &&
        held(id)?.tagger.let { t -> t == null || t.files.keys.all { File(tagDir(t), it).length() > 0 } }

    /** Downloads live as long as the app, not the screen that started them; one per language at a time. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = HashMap<String, Deferred<Unit>>()
    private val _downloading = MutableStateFlow<Map<String, Int>>(emptyMap())
    /** Model id -> percent, while it downloads. */
    val downloading: StateFlow<Map<String, Int>> = _downloading

    /**
     * All files of the model [id]. A second call while one runs waits for the same download; leaving the caller
     * (e.g. the Settings screen) does not stop it. Throws if it fails, and leaves no part files.
     */
    suspend fun download(id: String) {
        val c = card(id) ?: error("opus $id: not on offer")
        val job = synchronized(jobs) {
            jobs[id] ?: scope.async { fetch(c) }.also { j ->
                jobs[id] = j
                j.invokeOnCompletion { synchronized(jobs) { jobs.remove(id) }; _changes.update { it + 1 }; _downloading.update { it - id } }
            }
        }
        job.await()
    }

    /** One file of a model: where it goes, the name it is published (or put with adb) under, and its address. */
    private class Part(val to: File, val name: String, val url: String, val want: ModelCard.Part, val tags: Boolean)
    private fun parts(c: ModelCard) = c.files.map { (n, p) -> Part(File(File(dir, c.id), n), "${c.id}-$n", ModelLibrary.url(c, n), p, false) } +
        c.tagger?.let { t -> t.files.map { (n, p) -> Part(File(tagDir(t), n), "${t.id}-$n", ModelLibrary.url(t.release, t.id, n), p, true) } }.orEmpty()

    /** The same file of another model on this device (Loki's encoder is Odin's): copied, not downloaded again, and checked as a download is. */
    private fun twin(p: Part): File? = if (p.tags) null else dir.listFiles().orEmpty().map { File(it, p.to.name) }
        .firstOrNull { it != p.to && it.length() == p.want.size && read(File(it.parentFile, CARD))?.files?.get(p.to.name)?.sha256 == p.want.sha256 }

    /** The device has no room for a model. */
    class NoSpace : Exception("no space for the model")

    /** Two languages' models may share one tag step: the second download waits, and finds it there. */
    private val tagging = Mutex()

    /** All the files of [card] that are not here yet; progress in [downloading] when the percent changes. */
    private suspend fun fetch(card: ModelCard) {
        val c = card.id
        val d = File(dir, c).apply { mkdirs() }
        val parts = parts(card)
        val total = parts.sumOf { it.want.size }
        var done = parts.filter { it.to.length() > 0 }.sumOf { it.want.size }
        if (dir.usableSpace < total - done + SPARE) throw NoSpace()
        // First: what is here belongs to this card, also half way
        File(d, CARD).writeText(card.json); forget()
        var shown = -1
        fun moved(n: Int) {
            done += n
            val pc = (done * 100 / total).toInt().coerceAtMost(100)
            if (pc != shown) { shown = pc; _downloading.update { it + (c to pc) } }
        }
        moved(0)
        val (tags, own) = parts.partition { it.tags }
        for (p in own) if (p.to.length() == 0L) fetch(p, isOwn(c), ::moved)
        if (tags.isNotEmpty()) tagging.withLock { for (p in tags) if (p.to.length() == 0L) fetch(p, isOwn(c), ::moved) }
    }

    /**
     * Through a .part file. One put with adb in [local] under the same name is taken from there (and removed) instead of
     * downloaded; else the same file of another model here ([twin]), and if that one is not as its card says, the download.
     * Size and SHA-256 must match the card, or the file is thrown away. [own]: a model put here by hand.
     */
    private suspend fun fetch(p: Part, own: Boolean, moved: (Int) -> Unit) {
        val put = local?.let { File(it, p.name) }?.takeIf { it.length() > 0 }
        val twin = if (put == null) twin(p) else null
        if (twin != null) {
            var n = 0
            // One that is not as its card says, or can't be read (removed meanwhile): downloaded
            val ok = try { copy(p, twin) { n += it; moved(it) } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: java.io.IOException) { false }
            if (ok) return
            moved(-n) // it counts again as it comes
        }
        if (!copy(p, put, moved)) {
            if (!own) put?.delete() // a bad side file would fail every time
            error("opus ${p.name}: wrong size or checksum")
        }
        // An own model's can't be downloaded again; the tag step's are too big to keep twice
        if (!own || p.tags) put?.delete()
    }

    /** [p] from the file [from], or downloaded when null; false when it is not as its card says (nothing is left of it then). */
    private suspend fun copy(p: Part, from: File?, moved: (Int) -> Unit): Boolean {
        val part = File(p.to.apply { parentFile!!.mkdirs() }.path + ".part")
        try {
            val md = MessageDigest.getInstance("SHA-256")
            val call = if (from != null) null else http.newCall(Request.Builder().url(p.url).build()).execute()
            (call ?: java.io.Closeable {}).use {
                check(call == null || call.isSuccessful) { "opus download ${call?.code}" }
                part.outputStream().use { out ->
                    (from?.inputStream() ?: call!!.body!!.byteStream()).use { inp ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = inp.read(buf); if (n < 0) break
                            out.write(buf, 0, n); md.update(buf, 0, n); moved(n)
                        }
                    }
                }
            }
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            if (part.length() != p.want.size || hex != p.want.sha256) return false
            check(part.renameTo(p.to)) { "opus rename ${p.name}" }
            return true
        } finally { part.delete() }
    }

    /** Stops a running download of the model [id] too. The tag step's models leave with the last one that needs them. */
    fun delete(id: String) {
        synchronized(jobs) { jobs[id]?.cancel() }
        File(dir, id).deleteRecursively(); forget()
        val needed = held().values.mapNotNull { it.tagger?.id }
        File(dir, TAGS).listFiles()?.filter { it.name !in needed }?.forEach { it.deleteRecursively() }
        _changes.update { it + 1 }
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

    /** The model that translates [lang] ([model]), loaded for batches one after another (a buffer filled while it plays).
     * [lora]: with its card's LoRA adapter on, for that step alone. */
    fun open(lang: String, lora: Boolean = false): Session {
        check(!lora || running(lang)?.lora != null) { "opus: no LoRA step" }
        return Session(File(dir, model(lang)), lora)
    }

    inner class Session internal constructor(private val d: File, withLora: Boolean) : AutoCloseable {
        private val sp = File(d, "src.vocab").useLines { SentencePiece.load(it, UNK.toInt()) }
        private val prefix = File(d, "src.vocab").useLines { SentencePiece.prefix(it) } // e.g. >>pt_BR<< for en-ROMANCE
        private val tgt = File(d, "tgt.vocab").readLines()
        private val env = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
        private val maps = ArrayList<MappedByteBuffer>() // ORT reads weights from these for the sessions' lifetime
        private val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            // Weights used in place from the mapped file: clean pages the system can drop
            addConfigEntry("session.use_ort_model_bytes_directly", "1")
            addConfigEntry("session.use_ort_model_bytes_for_initializers", "1")
        }
        private fun load(name: String): OrtSession = RandomAccessFile(File(d, name), "r").use { f ->
            val buf = f.channel.map(FileChannel.MapMode.READ_ONLY, 0, f.length()); maps += buf
            env.createSession(buf, opts)
        }
        // A LoRA step's decoder takes the adapter at run time; with none active its lines are the plain decoder's. Read before the
        // models: one that fails leaves nothing open (a session the constructor gave up on is never closed)
        private val adapter = if (withLora) OrtLoraAdapter.create(File(d, ModelCard.ADAPTER).path) else null
        private val loraRun = adapter?.let { a -> runCatching { OrtSession.RunOptions().apply { addActiveLoraAdapter(a) } }.onFailure { a.close() }.getOrThrow() }
        private val enc = load("encoder_model.ort")
        private val dec = load("decoder_model_merged.ort")
        private val rows = Rows(env, opts, dec.inputNames.toList())

        private fun ids(text: String) = listOfNotNull(prefix) + sp.encode(text).take(MAX_IN - 2) + EOS.toInt()

        /** Tokens of [text]: batches of alike sizes pad less. */
        fun size(text: String) = ids(text).size

        /** One batch ([BATCH] at most is what was measured); blank texts give "". With the adapter when the session was opened with it. */
        fun run(texts: List<String>): List<String> {
            val live = texts.indices.filter { texts[it].isNotBlank() }
            val out = MutableList(texts.size) { "" }
            if (live.isEmpty()) return out
            val res = greedy(env, enc, dec, rows, live.map { ids(texts[it]) }, loraRun)
            live.forEachIndexed { k, i -> out[i] = SentencePiece.decode(res[k].filter { it > PAD }.map { tgt[it.toInt()] }) }
            return out
        }

        override fun close() {
            loraRun?.close(); adapter?.close()
            rows.close(); enc.close(); dec.close(); opts.close()
            maps.clear() // also what keeps R8 from deleting the field, and the files mapped until here (see Tagger.Model)
        }
    }

    /** The encoder's states for [batch], a row a sentence: run on groups of alike lengths, as padding costs as much as words. */
    private fun encode(env: OrtEnvironment, enc: OrtSession, batch: List<List<Int>>, len: Int): OnnxTensor {
        val left = batch.indices.sortedByDescending { batch[it].size }.toMutableList()
        var all: FloatBuffer? = null; var width = 0
        while (left.isNotEmpty()) {
            val l = batch[left[0]].size
            val group = left.takeWhile { batch[it].size >= l * 3 / 4 }
            repeat(group.size) { left.removeAt(0) }
            val ids = LongArray(group.size * l) { PAD }; val mask = LongArray(group.size * l)
            group.forEachIndexed { k, i -> batch[i].forEachIndexed { j, v -> ids[k * l + j] = v.toLong(); mask[k * l + j] = 1 } }
            val shape = longArrayOf(group.size.toLong(), l.toLong())
            OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape).use { i -> OnnxTensor.createTensor(env, LongBuffer.wrap(mask), shape).use { m ->
                enc.run(mapOf("input_ids" to i, "attention_mask" to m)).use { r ->
                    val t = r.get(0) as OnnxTensor; val from = t.floatBuffer
                    val to = all ?: run { width = t.info.shape[2].toInt()
                        ByteBuffer.allocateDirect(batch.size * len * width * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().also { all = it } }
                    group.forEachIndexed { k, row -> from.limit((k + 1) * l * width); from.position(k * l * width); to.position(row * len * width); to.put(from) }
                }
            } }
        }
        return OnnxTensor.createTensor(env, all!!.apply { rewind() }, longArrayOf(batch.size.toLong(), len.toLong(), width.toLong()))
    }

    /**
     * Greedy decoding with the key/value cache; the graph returns the next id per row (am_idx). A sentence that ended
     * leaves the batch (with a quarter of the rows gone, [Rows]): on a TV nearly all the time is the rows'.
     */
    private fun greedy(env: OrtEnvironment, enc: OrtSession, dec: OrtSession, rows: Rows, batch: List<List<Int>>, ro: OrtSession.RunOptions?): List<List<Long>> {
        val n = batch.size; val len = batch.maxOf { it.size }
        val mask = LongArray(n * len); batch.forEachIndexed { i, x -> mask.fill(1, i * len, i * len + x.size) }
        val outNames = dec.outputNames.toList()
        val outs = List(n) { ArrayList<Long>() }
        val own = HashMap<String, OnnxTensor>() // the decoder's inputs, a row a sentence
        fun put(name: String, t: OnnxTensor) { own.put(name, t)?.close() }
        try {
            put(MASK, OnnxTensor.createTensor(env, LongBuffer.wrap(mask), longArrayOf(n.toLong(), len.toLong())))
            dec.inputNames.filter { it.startsWith("past_key_values") }.forEach {
                put(it, OnnxTensor.createTensor(env, FloatBuffer.allocate(0), longArrayOf(n.toLong(), 8, 0, 64))) }
            put(STATES, encode(env, enc, batch, len))
            var at = IntArray(n) { it } // the sentence of each row
            var cur = LongArray(n) { PAD }
            for (step in 0 until minOf(MAX_OUT, 2 * len + 10)) {
                val next = LongArray(at.size)
                OnnxTensor.createTensor(env, LongBuffer.wrap(cur), longArrayOf(at.size.toLong(), 1)).use { ids ->
                    OnnxTensor.createTensor(env, booleanArrayOf(step > 0)).use { cached ->
                        val inputs = own + mapOf("input_ids" to ids, "use_cache_branch" to cached)
                        val res = if (ro != null) dec.run(inputs, ro) else dec.run(inputs)
                        (res.get(0) as OnnxTensor).use { it.longBuffer.get(next) }
                        // After step 0 only the decoder's own keys/values change
                        for (k in 1 until res.size()) {
                            val t = res.get(k) as OnnxTensor
                            if (step == 0 || ".decoder." in outNames[k]) put(outNames[k].replace("present", "past_key_values"), t) else t.close()
                        }
                    }
                }
                // Read at step 0 only, but still an input: one empty row
                if (step == 0) own.getValue(STATES).info.shape[2].let { w -> put(STATES, OnnxTensor.createTensor(env, FloatBuffer.allocate(w.toInt()), longArrayOf(1, 1, w))) }
                val live = at.indices.filter { next[it] != EOS }
                live.forEach { outs[at[it]] += next[it] }
                if (live.isEmpty()) break
                if (live.size <= at.size * 3 / 4) {
                    rows.keep(own, live)
                    at = IntArray(live.size) { at[live[it]] }; cur = LongArray(live.size) { next[live[it]] }
                } else cur = next
            }
        } finally { own.values.forEach { it.close() } }
        return outs
    }

    /**
     * Drops the ended sentences' rows from the decoder's inputs, inside ONNX Runtime (Java would copy each tensor twice,
     * on its own heap): a graph with a Gather for each, written here as the few protobuf fields it takes.
     */
    private class Rows(private val env: OrtEnvironment, private val opts: OrtSession.SessionOptions, names: List<String>) : AutoCloseable {
        private val names = names.filter { it == MASK || it.startsWith("past_key_values") }
        private val s = env.createSession(graph(), opts)

        fun keep(own: MutableMap<String, OnnxTensor>, live: List<Int>) {
            OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(live.size) { live[it].toLong() }), longArrayOf(live.size.toLong())).use { rows ->
                val res = s.run(names.associateWith { own.getValue(it) } + (LIVE to rows))
                names.forEachIndexed { k, name -> own.put(name, res.get(k) as OnnxTensor)?.close() }
            }
        }

        /** ModelProto: 1 ir_version, 8 opset_import, 7 graph (1 node, 2 name, 11 input, 12 output). */
        private fun graph(): ByteArray {
            fun value(name: String, type: Int) = message(1 to name, 2 to message(1 to message(1 to type)))
            fun type(name: String) = if (name == MASK) INT64 else FLOAT
            return message(1 to 8, 8 to message(2 to 13), 7 to message(*(
                names.map { 1 to message(1 to it, 1 to LIVE, 2 to "$it.$LIVE", 4 to "Gather") } + (2 to "rows") +
                    names.map { 11 to value(it, type(it)) } + (11 to value(LIVE, INT64)) + names.map { 12 to value("$it.$LIVE", type(it)) }).toTypedArray()))
        }

        /** Fields by number: a whole number, a text or another message. */
        private fun message(vararg fields: Pair<Int, Any>): ByteArray = ByteArrayOutputStream().apply {
            fun number(v: Int) { var x = v; while (x > 127) { write(x and 127 or 128); x = x ushr 7 }; write(x) }
            for ((n, v) in fields) if (v is Int) { number(n shl 3); number(v) } else {
                val b = v as? ByteArray ?: v.toString().toByteArray()
                number(n shl 3 or 2); number(b.size); write(b)
            }
        }.toByteArray()

        override fun close() = s.close()
        private companion object { const val LIVE = "live"; const val FLOAT = 1; const val INT64 = 7 }
    }

    companion object {
        val FILES = ModelCard.FILES

        /** Cards put with adb in [dir] as <id>.json, their files beside them as <id>-<file> (debug builds: a model on trial). */
        fun ownCards(dir: File?): List<ModelCard> = dir?.listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
            .mapNotNull { f -> read(f)?.takeIf { it.id == f.nameWithoutExtension } }
        private fun read(f: File) = runCatching { ModelCard.of(kotlinx.serialization.json.Json.parseToJsonElement(f.readText())) }.getOrNull()

        /** A model's card, kept beside it. */
        private const val CARD = "card.json"
        /** The folder of the tag steps' models: no model's id looks like it. */
        private const val TAGS = "_tags"
        /** Room left on the device after a download. */
        private const val SPARE = 200_000_000L

        private const val MASK = "encoder_attention_mask"
        private const val STATES = "encoder_hidden_states"
        // Token ids of the cut vocabulary (both sides)
        private const val EOS = 0L
        private const val UNK = 1L
        private const val PAD = 2L // also the decoder's start
        /** One core left for playback. Changed only by a debug build's test. */
        @Volatile var threads = 3
        const val BATCH = 16 // measured: same quality as 1, 2.8x faster
        private const val MAX_IN = 256
        private const val MAX_OUT = 256
    }
}
