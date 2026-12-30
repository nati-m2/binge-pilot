package app.bingepilot.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import app.bingepilot.core.LineTags
import app.bingepilot.core.ModelCard
import app.bingepilot.core.TagBase
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.lang.ref.Reference
import java.nio.LongBuffer
import java.nio.channels.FileChannel

/**
 * The tag step ([LineTags]) with its models in [dir] and their thresholds [from] ([OpusMt.tagger]). One model at a time, each let go before the next,
 * so with the translator the memory needed is the largest of them, not the sum. [one]: a single model gives both the tags and the word guesses; [base]: how it is read.
 */
class Tagger(private val dir: File, private val from: List<Float>, private val one: Boolean = false, private val base: TagBase = TagBase.ModernBert) {
    private val guesses get() = if (one) ModelCard.ONE else "mlm.ort"
    private val tagging get() = if (one) ModelCard.ONE else "tag.ort"

    /** One episode's work: its show's own words ([terms]) first, they change what is on screen most; then the [tags]. */
    inner class Episode internal constructor(private val d: File, private val tags: LineTags, private val lines: List<LineTags.Line>,
                                             private val who: Map<String, Char>, private val log: (String) -> Unit) {
        suspend fun terms(step: (Float) -> Unit = {}): Map<String, String> {
            val t0 = System.currentTimeMillis()
            return using(guesses) { tags.terms(lines.map { it.text }, who, it, log, step) }.also { log("terms $it in ${System.currentTimeMillis() - t0} ms") }
        }

        /** A tag per line, and the scores it was read from. */
        suspend fun tags(step: (Float) -> Unit = {}): Tagged {
            val t0 = System.currentTimeMillis()
            val scores = using(tagging) { tags.scores(lines, who, it, step) }
            return Tagged(scores.map { tags.tag(it) }, scores, from).also { (out) ->
                log("she speaks ${out.count { it.she }}, to a woman ${out.count { it.to == LineTags.To.Woman }}, " +
                    "to several ${out.count { it.to == LineTags.To.Several }} of ${lines.size} lines in ${System.currentTimeMillis() - t0} ms")
            }
        }

        /**
         * [work] with the model of the file [name]. Cancelled, it stops inside a run: one of a whole scene is about a minute long
         * on a TV, and until it ends its memory and the processor are taken from what the viewer went to.
         */
        private suspend fun <T> using(name: String, work: (LineTags.Scorer) -> T): T = withContext(Dispatchers.Default) {
            val job = coroutineContext.job
            Model(File(d, name)).use { m ->
                // Resumed on a thread of its own: this one is inside the run
                val watch = launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { if (job.isCancelled) m.stop() } }
                try { work(m.scorer { job.ensureActive() }) }
                catch (e: OrtException) { job.ensureActive(); throw e }
                finally { withContext(NonCancellable) { watch.cancelAndJoin() } } // before the model is let go
            }
        }
    }

    /** [tags], a tag per line; [scores]: what each was read from (she speaks, to a woman, to several), against the thresholds [from]. */
    data class Tagged(val tags: List<LineTags.Tag>, val scores: List<FloatArray>, val from: List<Float>)

    suspend fun episode(lines: List<LineTags.Line>, cast: List<LineTags.Tag2>, log: (String) -> Unit): Episode = withContext(Dispatchers.Default) {
        val d = dir
        val t0 = System.currentTimeMillis()
        val tags = File(d, "bpe.txt").bufferedReader().use { b ->
            File(d, "names.txt").useLines { n -> File(d, "words.txt").useLines { w -> LineTags.load(b.lineSequence().iterator(), n, w, from, base) } } }
        val who = tags.cast(cast)
        log("cast $who; words ${System.currentTimeMillis() - t0} ms")
        Episode(d, tags, lines, who, log)
    }

    private class Model(f: File) : AutoCloseable {
        private val env = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
        private val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(OpusMt.threads)
            // The least memory: weights used from the mapped file, nothing packed again or kept between runs
            addConfigEntry("session.use_ort_model_bytes_directly", "1")
            addConfigEntry("session.use_ort_model_bytes_for_initializers", "1")
            addConfigEntry("session.disable_prepacking", "1")
            setCPUArenaAllocator(false); setMemoryPatternOptimization(false)
        }
        // The session reads its weights here and keeps no hold on it itself ([close])
        private val map = RandomAccessFile(f, "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) }
        private val s = env.createSession(map, opts)
        private val run = OrtSession.RunOptions()
        /** The run under way, on another thread, ends with an [OrtException]. */
        fun stop() = run.setTerminate(true)

        fun scorer(check: () -> Unit) = object : LineTags.Scorer {
            private fun <T> on(rows: List<LongArray>, names: Set<String>, read: (OrtSession.Result) -> T): T {
                check()
                val ids = LongBuffer.allocate(rows.sumOf { it.size }).apply { rows.forEach { put(it) }; flip() }
                return OnnxTensor.createTensor(env, ids, longArrayOf(rows.size.toLong(), rows[0].size.toLong())).use { t -> s.run(mapOf("t" to t), names, run).use(read) }
            }
            // By name: a model of both has all three outputs (o, then p and i)
            override fun tag(ids: LongArray) = on(listOf(ids), setOf("o")) { r ->
                val b = (r.get("o").get() as OnnxTensor).floatBuffer
                val n = b.remaining() / ids.size
                Array(ids.size) { i -> FloatArray(n) { b.get(i * n + it) } }
            }
            override fun fits(rows: List<LongArray>) = on(rows, setOf("p", "i")) { r ->
                val p = (r.get("p").get() as OnnxTensor).floatBuffer; val i = (r.get("i").get() as OnnxTensor).longBuffer
                val n = p.remaining() / rows.size
                List(rows.size) { k -> List(n) { i.get(k * n + it).toInt() to p.get(k * n + it) } }
            }
        }
        // The fence reads [map]: a field nothing reads is deleted by R8 (release builds only), and the next garbage
        // collection then unmaps the file under a running session: a crash in libonnxruntime.so
        override fun close() { s.close(); run.close(); opts.close(); Reference.reachabilityFence(map) }
    }
}
