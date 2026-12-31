package app.bingepilot.data

import app.bingepilot.core.Crumbs
import app.bingepilot.core.LineTags
import app.bingepilot.core.ModelCard
import app.bingepilot.core.MtBuffer
import app.bingepilot.core.SubText
import app.bingepilot.core.TagHints
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * English -> another app language on the device, with [OpusMt] (~95 MB a language, more with a tag step, downloaded
 * once, from Settings › Subtitles or by SubPilot when it first needs one). No model ships inside the app.
 * ML Kit is not used: its sentences often made no sense to a reader without English.
 */
class MachineTranslator(val opus: OpusMt) {
    /** The lines the tag step changed are shown in colour ([Change]): a switch of [DevTools]. */
    var paint: () -> Boolean = { false }
    var log: (String) -> Unit = {}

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

    // No list ships inside the app: one that has none yet reads it at once, not only when Settings open
    init { if (opus.listing.value != OpusMt.Listing.Ready) refreshLater(0) }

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

    /**
     * How strong the model is that made a translation into [lang], by its credit ([SubText.creditedTo]). One this app
     * never heard of was made by a newer app or list: the strongest, so nothing here replaces it.
     */
    fun strength(by: String, lang: String): Int = by.removePrefix(SubText.CREDIT_NAME).trim().let { n ->
        val version = if (n.isEmpty()) 1 else n.toIntOrNull()
        opus.strength(lang, n.takeIf { version == null }, version) ?: Int.MAX_VALUE
    }

    /** This device can do better than the translation credited to [by]: its model is here, and stronger. */
    fun betterThan(by: String, lang: String): Boolean = ready(lang) && strength(by, lang) < opus.strength(opus.model(lang))

    /** Each cue's text in [lang], times kept; [progress] 0..1. The model must be [ready]. */
    suspend fun translate(cues: List<SubText.Cue>, lang: String, cast: List<LineTags.Tag2> = emptyList(), progress: (Float) -> Unit = {}): List<SubText.Cue> = busy.withLock {
        crumb(lang, cues.size) { translateNow(cues, lang, cast, progress) }
    }

    /** Marks a translation as running, for a crash report ([Crumbs]). */
    private inline fun <T> crumb(lang: String, lines: Int, run: () -> T): T {
        Crumbs.set("translate", "opus $lang, $lines lines, batch ${OpusMt.BATCH}")
        try { return run() } finally { Crumbs.set("translate", null) }
    }

    /** A translation by the model [by] would show what the tag step changes if it were made again now. Not one by a stronger model than this device has: it stays. */
    fun paints(by: String, lang: String) = paint() && ready(lang) && plan(lang).tags && strength(by, lang) <= opus.strength(opus.model(lang))

    /**
     * What runs for a translation: the steps of the model's card ([ModelCard.steps]) and nothing else; what a step needs is loaded
     * only when it runs. [tags]: the tag step (its hints are Hebrew, [TagHints]: in another language the translation runs alone).
     * [lora]: the LoRA step's threshold, after the tag step. Each step, as it runs, writes its own line for a report ([on]).
     */
    private class Plan(val tags: Boolean, val lora: Float?, val model: String, val tagger: String?)
    private fun plan(lang: String): Plan {
        val c = opus.running(lang)
        val tags = c?.tagger != null && opus.code(lang) == "he"
        val id = opus.model(lang)
        return Plan(tags, c?.lora?.from?.takeIf { tags }, c?.name?.let { "$it ($id)" } ?: id, c?.tagger?.id)
    }
    private fun begin(lang: String) = plan(lang).also { steps = emptyList(); on("Translate", it.model) }
    /** A step turned on: its line, once a translation, in the log and the next report ([steps]). */
    private fun on(step: String, what: String) { if (steps.none { it.first == step }) { steps = steps + (step to what); log("$step: $what") } }
    private fun tagger(lang: String) = opus.tagger(lang) ?: error("no tag models")

    /** The ring: the lines, the show's words and the tags, each its share of the time; only the lines without a tag step. */
    private class Ring(private val all: Boolean, private val show: (Float) -> Unit) {
        var lines = 0f; set(v) { field = v; push() }
        var words = 0f; set(v) { field = v; push() }
        var tags = 0f; set(v) { field = v; push() }
        private fun push() = show(if (all) 0.55f * lines + 0.1f * words + 0.35f * tags else lines)
    }

    private suspend fun translateNow(cues: List<SubText.Cue>, lang: String, cast: List<LineTags.Tag2>, progress: (Float) -> Unit): List<SubText.Cue> {
        val plan = begin(lang)
        val ring = Ring(plan.tags, progress)
        // Speakers apart, a sentence cut over cues whole (SubText.pieces), then back onto the cues
        val pieces = SubText.pieces(cues)
        // A credit or web address is kept as is: opus makes up credits for them; Japanese lyrics in Latin letters too
        val keep = pieces.map { SubText.isCredit(it.text) || SubText.isRomaji(it.text) }
        val todo = pieces.indices.filter { !keep[it] }
        // A line repeated (signs redrawn frame by frame) once
        val texts = todo.map { pieces[it].text }.distinct()
        // Sentence by sentence: given two, the model often drops one
        val got = texts.zip(SubText.bySentence(texts) { opus.translate(it, lang) { f -> ring.lines = f } }).toMap()
        val out = pieces.map { it.text }.toMutableList()
        todo.forEach { i -> out[i] = got.getValue(pieces[i].text) }
        val alone = out.toList(); var named = alone; var tagged = alone
        tagStep(plan) {
            val ep = tagger(lang).episode(pieces.map { LineTags.Line(it.text, it.dash) }, cast, log)
            val terms = ep.terms { ring.words = it }
            ring.words = 1f
            if (terms.isNotEmpty()) withContext(Dispatchers.Default) {
                opus.open(lang).use { s -> withTerms(pieces, todo, terms, literals(terms) { s.batched(it) }, { out[it] }) { s.batched(it) } }
            }.forEach { (i, t) -> out[i] = t }
            named = out.toList()
            val t = ep.tags { ring.tags = 0.9f * it }
            withTags(pieces, todo, terms, t.tags, out) { opus.translate(it, lang) }
            tagged = out.toList()
            plan.lora?.let { from -> withLora(lang, pieces, todo, terms, t, from, out) { i -> out[i] != alone[i] } }
            ring.tags = 1f
        }
        return painted(onto(cues, pieces, out, lang), onto(cues, pieces, tagged, lang), onto(cues, pieces, named, lang), onto(cues, pieces, alone, lang))
    }

    /**
     * [translate] filled like a player's buffer ([MtBuffer]): from [posMs] (the viewer, English times)
     * forward. After each batch [update] gets the cues ready so far (the others: English when [english],
     * else left out); [progress] how much of the work is done, 0..1 (after the last line is shown the tag step still
     * goes over them, and some may change). Returns the whole translation, as [translate] does.
     * Stopped half way, nothing is kept.
     */
    suspend fun stream(
        cues: List<SubText.Cue>, lang: String, posMs: () -> Long, english: Boolean, cast: List<LineTags.Tag2> = emptyList(),
        progress: (Float) -> Unit = {}, update: suspend (ready: List<SubText.Cue>) -> Unit,
    ): List<SubText.Cue> = busy.withLock { crumb(lang, cues.size) { streamNow(cues, lang, posMs, english, cast, progress, update) } }

    private suspend fun streamNow(
        cues: List<SubText.Cue>, lang: String, posMs: () -> Long, english: Boolean, cast: List<LineTags.Tag2>,
        progress: (Float) -> Unit, update: suspend (ready: List<SubText.Cue>) -> Unit,
    ): List<SubText.Cue> {
        val pieces = SubText.pieces(cues)
        val keep = pieces.map { SubText.isCredit(it.text) || SubText.isRomaji(it.text) }
        val todo = pieces.indices.filter { !keep[it] }
        val buf = MtBuffer(cues, pieces, keep)
        val plan = begin(lang)
        val ring = Ring(plan.tags, progress)
        /** What the translator wrote by itself, by the English. */
        val alone = HashMap<String, String>()
        suspend fun show() {
            val texts = onto(cues, pieces, buf.out.map { it ?: "" }, lang)
            update(cues.indices.mapNotNull { i -> if (buf.ready(i)) texts[i] else cues[i].takeIf { english } })
            ring.lines = buf.done.toFloat() / buf.total.coerceAtLeast(1)
        }
        // The tag step's; [terms] null: not looked for yet
        var ep: Tagger.Episode? = null
        var terms: Map<String, String>? = if (plan.tags) null else emptyMap()
        var literals = emptyMap<String, String>()
        var lead = TERMS_LEAD_MS
        // Not cancellable while it opens: a session dropped at that moment would keep ~100MB until the process ends
        suspend fun open() = withContext(Dispatchers.Default + NonCancellable) { opus.open(lang) }
        var s = if (buf.complete) null else open()
        try {
            while (s != null) {
                coroutineContext.ensureActive()
                val batch = buf.next(posMs())
                // The show's own words as soon as the viewer has lines for the time it takes: every line after that
                // comes with them, and those before are set right. One model at a time in memory
                if (terms == null && (batch.isEmpty() || buf.lead(posMs()) >= lead)) {
                    s.close(); s = null
                    var moved = false
                    val found = tagStep(plan) {
                        val e = ep ?: tagger(lang).episode(pieces.map { LineTags.Line(it.text, it.dash) }, cast, log).also { ep = it }
                        unlessMoved({ buf.lead(posMs()) < MtBuffer.COLD_MS }) { e.terms { ring.words = it } } ?: run { moved = true; null }
                    }
                    if (moved) lead *= 2 // a slow device needs more lines ahead, not the same try again
                    else if (found == null) { terms = emptyMap(); ep = null; ring.words = 1f; ring.tags = 1f } // it failed: the plain translation goes on
                    else ring.words = 1f // with nothing to look for it never moved
                    s = open()
                    if (found != null) {
                        terms = found
                        val run = s
                        val done = todo.filter { buf.out[it] != null }
                        val better = tagStep(plan) { withContext(Dispatchers.Default) {
                            literals = literals(found) { run.batched(it) }
                            withTerms(pieces, done, found, literals, { buf.out[it]!! }) { run.batched(it) }
                        } }.orEmpty()
                        better.forEach { (i, t) -> buf.out[i] = t }
                        if (better.isNotEmpty()) show()
                    }
                    continue
                }
                if (batch.isEmpty()) break
                val run = s
                withContext(Dispatchers.Default) {
                    val plain = SubText.bySentence(batch.map { pieces[it].text }) { run.batched(it) }
                    batch.forEachIndexed { k, i -> alone[pieces[i].text] = plain[k] }
                    val better = terms?.takeIf { it.isNotEmpty() }?.let { w -> withTerms(pieces, batch, w, literals, { plain[batch.indexOf(it)] }) { run.batched(it) } }.orEmpty()
                    batch.mapIndexed { k, i -> better[i] ?: plain[k] }
                }.forEachIndexed { k, t -> buf.put(batch[k], t) }
                show()
            }
        } finally { s?.close() }
        // The viewer has every line by now; the tags then go over them, and the better ones replace what is shown
        val out = buf.out.map { it ?: "" }.toMutableList()
        val before = out.toList()
        val own = pieces.mapIndexed { i, p -> alone[p.text] ?: before[i] }
        var tagged = before
        ep?.let { e -> tagStep(plan) {
            val t = e.tags { ring.tags = 0.9f * it }
            withTags(pieces, todo, terms.orEmpty(), t.tags, out) { opus.translate(it, lang) }
            tagged = out.toList()
            plan.lora?.let { from -> withLora(lang, pieces, todo, terms.orEmpty(), t, from, out) { i -> out[i] != own[i] } }
        }; ring.tags = 1f }
        val all = onto(cues, pieces, out, lang)
        if (out != before) update(all)
        // Lines from memory are drawn as they are; the colours come with the file made of these
        return painted(all, onto(cues, pieces, tagged, lang), onto(cues, pieces, before, lang), onto(cues, pieces, own, lang))
    }

    private fun OpusMt.Session.batched(texts: List<String>) = texts.chunked(OpusMt.BATCH).flatMap { run(it) }

    /** [work], given up (null) once [moved]: the viewer went where nothing is ready, and the translator is needed. */
    private suspend fun <T : Any> unlessMoved(moved: () -> Boolean, work: suspend () -> T): T? = coroutineScope {
        val job = async { work() }
        while (job.isActive) {
            if (moved()) { log("the viewer moved: later"); job.cancelAndJoin(); return@coroutineScope null }
            withTimeoutOrNull(1_000) { job.join() }
        }
        job.await()
    }

    /** The tag step ([Tagger]) only makes a translation better: when it fails, the plain one stays. */
    private suspend fun <T : Any> tagStep(plan: Plan, work: suspend () -> T?): T? = if (!plan.tags) null else try {
        on("Tags", plan.tagger.orEmpty())
        work()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Throwable) {
        log("tag step failed: $e"); null
    }

    /** What made a line other than the translator's own, and its colour with [paint]: a tag, one of the show's own words, the LoRA step. */
    enum class Change(val colour: String) { Tag("#8CF0A0"), Word("#7FC4FF"), Lora("#7FD8FF") }

    /** One sentence of a piece, to be tried in other words. */
    private class Again(val piece: Int, val at: Int, val now: String, val english: String, val ask: String)

    /** The sentences of [idx] for which [other] gives other English to ask with; [now]: a piece's translation so far. */
    private fun again(pieces: List<SubText.Piece>, idx: List<Int>, now: (Int) -> String, other: (piece: Int, sentence: String) -> String): List<Again> = idx.flatMap { i ->
        val en = SubText.sentences(pieces[i].text); val he = now(i).split(SubText.SENTENCE_SEP)
        if (en.size != he.size) emptyList() else en.indices.mapNotNull { k -> other(i, en[k]).takeIf { it != en[k] }?.let { Again(i, k, he[k], en[k], it) } }
    }

    private fun put(text: String, at: Int, sentence: String) =
        text.split(SubText.SENTENCE_SEP).toMutableList().also { it[at] = sentence }.joinToString(SubText.SENTENCE_SEP.toString())

    /** How the translator writes each of [terms] by its meaning -> the term ([TagHints.literal]). */
    private suspend fun literals(terms: Map<String, String>, run: suspend (List<String>) -> List<String>): Map<String, String> {
        val words = terms.keys.toList()
        if (words.isEmpty()) return emptyMap()
        return words.zip(run(words)).mapNotNull { (w, he) -> TagHints.literal(he, terms.getValue(w))?.let { it to terms.getValue(w) } }.toMap()
    }

    /**
     * The pieces of [idx] with one of the show's own words ([terms]), written by its sound: in place of its meaning
     * ([literals]) when the translation has it; only the other sentences are translated again, with a made-up name there.
     */
    private suspend fun withTerms(pieces: List<SubText.Piece>, idx: List<Int>, terms: Map<String, String>, literals: Map<String, String>,
                                  now: (Int) -> String, run: suspend (List<String>) -> List<String>): Map<Int, String> {
        val jobs = if (terms.isEmpty()) emptyList() else again(pieces, idx, now) { _, en -> TagHints.swap(en, terms) }
        val placed = jobs.map { TagHints.inPlace(it.now, literals) }
        val ask = jobs.filterIndexed { k, _ -> placed[k] == null }.map { it.ask }.distinct()
        val got = if (ask.isEmpty()) emptyMap() else ask.zip(run(ask)).toMap()
        val out = LinkedHashMap<Int, String>()
        jobs.forEachIndexed { k, j -> (placed[k] ?: TagHints.back(got.getValue(j.ask), j.english, terms))?.takeIf { it != j.now }?.let {
            out[j.piece] = put(out[j.piece] ?: now(j.piece), j.at, it)
            log("Term\t${j.english}\t${j.now}\t$it")
        } }
        return out
    }

    /**
     * Who speaks to whom ([tags], a tag per piece): only the sentences a tag can change ([TagHints.open]), translated again with a
     * hint. The new one counts only when it changed what its tag is about ([TagHints.better]). Not one with two of the show's
     * words, which could keep only one of them. Hebrew only.
     */
    private suspend fun withTags(pieces: List<SubText.Piece>, idx: List<Int>, terms: Map<String, String>, tags: List<LineTags.Tag>,
                                 out: MutableList<String>, run: suspend (List<String>) -> List<String>) {
        val jobs = again(pieces, idx, { out[it] }) { i, en -> if (TagHints.count(en, terms) > 1) en else TagHints.swap(en, terms).let { s -> TagHints.hint(tags[i], s).let { h -> if (h == s) en else h } } }
            .filter { TagHints.open(it.now, it.english, tags[it.piece]) }
        val texts = jobs.map { it.ask }.distinct()
        val got = if (texts.isEmpty()) emptyMap() else texts.zip(run(texts)).toMap()
        var changed = 0
        for (j in jobs) {
            val tag = tags[j.piece]
            val h = TagHints.cut(got.getValue(j.ask))?.let { if (TagHints.swap(j.english, terms) != j.english) TagHints.back(it, j.english, terms) else it }
            val better = h != null && TagHints.better(j.now, h, tag)
            // The tag as it is: she speaks, to whom (either, both or "none"); "Cut": what came back was thrown out (TagHints.cut)
            val about = listOfNotNull("She".takeIf { tag.she }, tag.to?.toString()).joinToString("+").ifEmpty { "none" }
            log("${if (h == null) "Cut" else if (better) "Tag" else if (h == j.now) "Same" else "Refused"}\t$about\t${j.english}\t${j.now}\t${h.orEmpty()}")
            if (h == null || !better) continue
            out[j.piece] = put(out[j.piece], j.at, h); changed++
        }
        log("tags: ${jobs.size} sentences tried again, $changed changed")
    }

    /**
     * The LoRA step ([ModelCard.Step.Lora]): a line the tag step left as it was ([changed] false: no tag, none of the show's words) with
     * a side unsure (scores from [from] up to its tag's threshold: she speaks, to a woman) and that side's gender showing in the
     * Hebrew ([TagHints.marks]) is translated again with the adapter on, its English marked with the side ("[I] ", "[YOU] ",
     * "[I+YOU] ", as it was trained); a whole line, as it was measured. What comes back is taken unless a mark came back or it is much
     * shorter ([sentences] cuts it for its cues). Hebrew only, as the tags.
     */
    private suspend fun withLora(lang: String, pieces: List<SubText.Piece>, idx: List<Int>, terms: Map<String, String>, t: Tagger.Tagged, from: Float,
                                 out: MutableList<String>, changed: (Int) -> Boolean) {
        val ask = idx.mapNotNull { i ->
            val s = t.scores[i]
            if (changed(i) || TagHints.count(pieces[i].text, terms) > 0 || s.indices.any { s[it] >= t.from[it] }) return@mapNotNull null
            val (to, me) = TagHints.marks(out[i])
            val i_ = s[0] >= from && me != null; val you = s[1] >= from && (to == 'm' || to == 'f')
            val side = if (i_ && you) "[I+YOU] " else if (i_) "[I] " else if (you) "[YOU] " else return@mapNotNull null
            i to side + pieces[i].text
        }
        on("LoRA", "from $from")
        if (ask.isEmpty()) { log("lora: no line"); return }
        val texts = ask.map { it.second }.distinct()
        val got = withContext(Dispatchers.Default) { opus.open(lang, lora = true).use { s -> texts.zip(s.batched(texts)).toMap() } }
        var n = 0
        for ((i, a) in ask) {
            // Not taken: a mark come back, or much shorter (a sentence left out), as the tag step's own rule
            val h = got.getValue(a).let { h -> sentences(pieces[i], h) }
            if (h.isBlank() || h == out[i] || '[' in h || h.length < out[i].length * 0.6) { if (h.isNotBlank() && h != out[i]) log("Lora not taken\t$a\t${out[i]}\t$h"); continue }
            log("Lora\t$a\t${out[i]}\t$h")
            out[i] = h; n++
        }
        log("lora: ${ask.size} lines tried, $n changed")
    }

    /** [h], a whole [piece] translated at once, cut into its sentences when it runs over cues and they match up ([SubText.SENTENCE_SEP]),
     * so each goes onto its own cue; else it stays one text, cut by share. */
    private fun sentences(piece: SubText.Piece, h: String): String {
        if (piece.cues.size < 2) return h
        val en = SubText.sentences(piece.text).size
        val he = SubText.sentences(h)
        return if (en > 1 && he.size == en) he.joinToString(SubText.SENTENCE_SEP.toString()) else h
    }

    /**
     * [cues], with [paint] those in colour that are not what the translator wrote [alone]; [named]: with the show's own words, before
     * the tags; [tagged]: after the tags, before the LoRA step. The same cues in all four.
     */
    internal fun painted(cues: List<SubText.Cue>, tagged: List<SubText.Cue>, named: List<SubText.Cue>, alone: List<SubText.Cue>): List<SubText.Cue> = if (!paint()) cues else cues.mapIndexed { i, c ->
        val by = if (c.text != tagged[i].text) Change.Lora else if (c.text != named[i].text) Change.Tag else if (c.text != alone[i].text) Change.Word else return@mapIndexed c
        c.copy(text = "<font color=\"${by.colour}\">${c.text}</font>")
    }

    /** The pieces' texts back onto [cues]; right-to-left lines in the order their subtitle files use. */
    private fun onto(cues: List<SubText.Cue>, pieces: List<SubText.Piece>, out: List<String>, lang: String): List<SubText.Cue> {
        val texts = SubText.assemble(cues, pieces, out)
        val rtl = lang in setOf("he", "iw", "ar", "fa", "ur")
        return cues.mapIndexed { i, c ->
            c.copy(text = if (rtl) texts[i].lines().joinToString("\n") { SubText.ltrOrder(it) } else texts[i])
        }
    }

    companion object {
        /** A line per step of the last translation on this device, each written as its step ran ("Translate" to "Loki (he6)",
         * "Tags" to "he-tags4", "LoRA" to "from 0.2"), for a report; empty: none yet. */
        @Volatile var steps: List<Pair<String, String>> = emptyList()
            private set

        /** Lines ready for this long ahead before the show's own words are looked for (28 s on a Shield while it plays). */
        private const val TERMS_LEAD_MS = 50_000L
        /** With those of the debug builds before 0.9.1. */
        private val PAINTED by lazy { Regex("<font color=\"(?:${(Change.entries.map { it.colour } + listOf("#FF9AD5", "#FFC4E6", "#FFE27A")).joinToString("|")})\">(.*?)</font>(?=\\n\\n|\\s*$)", RegexOption.DOT_MATCHES_ALL) }

        /** [srt] without the colours of [paint], which go around a whole cue; a file's own stay. */
        fun plain(srt: String) = srt.replace(PAINTED, "$1")
    }
}
