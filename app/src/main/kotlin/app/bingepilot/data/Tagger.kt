package app.bingepilot.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import app.bingepilot.core.LineTags
import app.bingepilot.core.ModelCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.lang.ref.Reference
import java.nio.LongBuffer
import java.nio.channels.FileChannel
import kotlin.coroutines.coroutineContext

/**
 * The tag step ([LineTags]) with its models in [dir] and their thresholds [from] ([OpusMt.tagger]). One model at a time, each let go before the next,
 * so with the translator the memory needed is the largest of them, not the sum. [one]: a single model gives both the tags and the word guesses.
 */
class Tagger(private val dir: File, private val from: List<Float>, private val one: Boolean = false) {
    private val guesses get() = if (one) ModelCard.ONE else "mlm.ort"
    private val tagging get() = if (one) ModelCard.ONE else "tag.ort"

    /** One episode's work: its show's own words ([terms]) first, they change what is on screen most; then the [tags]. */
    inner class Episode internal constructor(private val d: File, private val tags: LineTags, private val lines: List<LineTags.Line>,
                                             private val who: Map<String, Char>, private val log: (String) -> Unit) {
        /** Stops between runs when cancelled. */
        suspend fun terms(step: (Float) -> Unit = {}): Map<String, String> = withContext(Dispatchers.Default) {
            val t0 = System.currentTimeMillis(); val job = coroutineContext
            Model(File(d, guesses)).use { m -> tags.terms(lines.map { it.text }, who, m.scorer { job.ensureActive() }, log, step) }
                .also { log("terms $it in ${System.currentTimeMillis() - t0} ms") }
        }

        /** A tag per line. */
        suspend fun tags(step: (Float) -> Unit = {}): List<LineTags.Tag> = withContext(Dispatchers.Default) {
            val t0 = System.currentTimeMillis(); val job = coroutineContext
            Model(File(d, tagging)).use { m -> tags.scores(lines, who, m.scorer { job.ensureActive() }, step) }.map { tags.tag(it) }.also { out ->
                log("she speaks ${out.count { it.she }}, to a woman ${out.count { it.to == LineTags.To.Woman }}, " +
                    "to several ${out.count { it.to == LineTags.To.Several }} of ${lines.size} lines in ${System.currentTimeMillis() - t0} ms")
            }
        }
    }

    suspend fun episode(lines: List<LineTags.Line>, cast: List<LineTags.Tag2>, log: (String) -> Unit): Episode = withContext(Dispatchers.Default) {
        val d = dir
        val t0 = System.currentTimeMillis()
        val tags = File(d, "bpe.txt").bufferedReader().use { b ->
            File(d, "names.txt").useLines { n -> File(d, "words.txt").useLines { w -> LineTags.load(b.lineSequence().iterator(), n, w, from) } } }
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

        fun scorer(check: () -> Unit) = object : LineTags.Scorer {
            private fun <T> on(rows: List<LongArray>, names: Set<String>, read: (OrtSession.Result) -> T): T {
                check()
                val ids = LongBuffer.allocate(rows.sumOf { it.size }).apply { rows.forEach { put(it) }; flip() }
                return OnnxTensor.createTensor(env, ids, longArrayOf(rows.size.toLong(), rows[0].size.toLong())).use { t -> s.run(mapOf("t" to t), names).use(read) }
            }
            // By name: a model of both has all three outputs (o, then p and i)
            override fun tag(ids: LongArray) = on(listOf(ids), setOf("o")) { r ->
                val b = (r.get("o").get() as OnnxTensor).floatBuffer
                Array(ids.size) { i -> FloatArray(9) { b.get(i * 9 + it) } }
            }
            override fun fits(rows: List<LongArray>) = on(rows, setOf("p", "i")) { r ->
                val p = (r.get("p").get() as OnnxTensor).floatBuffer; val i = (r.get("i").get() as OnnxTensor).longBuffer
                val n = p.remaining() / rows.size
                List(rows.size) { k -> List(n) { i.get(k * n + it).toInt() to p.get(k * n + it) } }
            }
        }
        // The fence reads [map]: a field nothing reads is deleted by R8 (release builds only), and the next garbage
        // collection then unmaps the file under a running session: a crash in libonnxruntime.so
        override fun close() { s.close(); opts.close(); Reference.reachabilityFence(map) }
    }
}
