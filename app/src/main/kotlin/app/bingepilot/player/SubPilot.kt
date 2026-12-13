package app.bingepilot.player

import app.bingepilot.core.AudioJudge
import app.bingepilot.core.Item
import app.bingepilot.core.MarkerType
import app.bingepilot.core.MediaServer
import app.bingepilot.core.MediaVersion
import app.bingepilot.core.RefPick
import app.bingepilot.core.RefSync
import app.bingepilot.core.SubMatch
import app.bingepilot.core.SubScore
import app.bingepilot.core.SubText
import app.bingepilot.core.SubtitleResult
import app.bingepilot.core.Track
import app.bingepilot.core.TrackMatcher
import app.bingepilot.data.LocalStore
import app.bingepilot.data.MachineTranslator
import app.bingepilot.data.SubLangs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Automatic subtitles in a language ("subtitle autopilot", SPEC 1): a human subtitle that lines up with the
 * film, else a machine translation of English that does. Works on any item, with or without a player (the
 * next episode is prepared while this one plays).
 *
 * Checking needs a reference for the film's times: a text subtitle in the file, an English image one, or an
 * English subtitle that was itself checked (hash match, or two releases with the same times). The server
 * keeps one downloaded subtitle per item, so tries replace each other; the user's is put back unless a
 * human subtitle was chosen (it stays, selected).
 */
class SubPilot(private val server: MediaServer, private val store: LocalStore, private val tr: MachineTranslator,
               private val audio: ServerAudio? = null) {

    /** The film's line times: [image] for an image subtitle (starts only). */
    class Ref(val times: List<LongRange>, val image: Boolean)

    /** English checked against the film; [srt] already on the film's times. */
    class English(val name: String, val srt: String, val checked: Boolean = true,
                  val tried: List<Pair<String, String>> = emptyList())

    enum class Stage { Reference, English, Judge, Human, Model, Translate, Restore }

    sealed interface Outcome {
        /**
         * Downloaded and selected on the server; [offsets] to apply (null or in sync: as it is). [checked]: its
         * times were confirmed (a reference, a hash match, another release or English with the same times, or the
         * audio referee); false: nothing could confirm it (yellow, a delay may be needed).
         */
        class Human(val track: Track, val name: String, val text: String, val cues: List<LongRange>, val offsets: LongArray?,
                    val checked: Boolean = offsets != null) : Outcome
        /** [checked] false: from English nothing could confirm (yellow ring, a delay may be needed). */
        class Machine(val srt: String, val from: String, val checked: Boolean = true) : Outcome
        /** No human one, and no translation into this language. */
        data object NoHuman : Outcome
        /** No English that fits the film: nothing to translate. */
        data object NoEnglish : Outcome
    }

    fun interface Step { fun on(stage: Stage, f: Float, i: Int, n: Int) }

    // ---- Stored per item and per show ----

    private fun mtKey(m: Item, lang: String) = "${m.id}-$lang"

    /** A translation kept for [m]: text, the English it came from, and when it was made. */
    class Saved(val srt: String, val from: String, val at: Long, val checked: Boolean) {
        fun outcome() = Outcome.Machine(srt, from, checked)
    }

    fun savedMachine(m: Item, lang: String): Saved? = store.read("mt", mtKey(m, lang))?.let { s ->
        val head = s.substringBefore('\n').split('\t')
        Saved(s.substringAfter('\n'), head[0], head.getOrNull(1)?.toLongOrNull() ?: 0L, head.getOrNull(2) != "unchecked")
    }

    private fun saveMachine(m: Item, lang: String, en: English, srt: String) =
        store.write("mt", mtKey(m, lang), en.name.replace(Regex("[\t\n]"), " ") + "\t" + System.currentTimeMillis() +
            (if (en.checked) "" else "\tunchecked") + "\n" + srt)

    fun dropMachine(m: Item, lang: String) = store.delete("mt", mtKey(m, lang))

    /** The English that [m]'s translations are made from (null: none kept yet). */
    fun englishName(m: Item): String? = store.read("entext", m.id)?.substringBefore('\n')

    /**
     * The user picked [text] as the English to translate from: it replaces the kept one (put on the film's
     * times when the file has a subtitle to check by), and translations made from another English go.
     * False: the file has a subtitle to check by and [text] does not fit it (another episode or cut); nothing changes.
     */
    suspend fun useEnglish(m: Item, p: MediaVersion, name: String, text: String): Boolean {
        val cues = RefSync.cueTimes(text)
        val ref = reference(p)
        val offs = ref?.let { match(cues, it) }
        if (ref != null && offs == null) return false
        val srt = if (offs != null && !RefSync.inSync(offs)) RefSync.shift(text, cues, offs) else text
        store.write("entext", m.id, name.replace('\n', ' ') + "\n" + srt)
        SubLangs.codes.forEach { dropMachine(m, it) }
        noteFamily(m, name)
        return true
    }

    private val ITEM_KINDS = listOf("entext", "enref", "subdelay", "enscore", "enjudge")

    /** Our score (percent) of the English the translations come from; null: not a download, or none yet. */
    fun englishScore(m: Item): Int? = store.read("enscore", m.id)?.split('\t')?.getOrNull(1)?.toIntOrNull()

    /** The English [englishScore] is about. */
    fun englishScoreName(m: Item): String? = store.read("enscore", m.id)?.substringBefore('\t')

    /** The English the audio referee chose for [m], if it chose. */
    fun judgedName(m: Item): String? = store.read("enjudge", m.id)?.trim()

    /**
     * The audio referee: three windows of 70 s of the film's sound, read from the server, between Plex intro
     * and credits; the English that fits the speech clearly best ([AudioJudge.pick]), or null. It only chooses.
     */
    private suspend fun judge(m: Item, p: MediaVersion, tried: List<Pair<SubtitleResult, String>>): Pair<SubtitleResult, String>? =
        judgeTexts(m, p, tried.map { it.first.name to it.second })?.let { name -> tried.firstOrNull { it.first.name == name } }

    /** [judge] on texts by name (also the debug hook test_judge); the name it picked, or null. */
    suspend fun judgeTexts(m: Item, p: MediaVersion, tried: List<Pair<String, String>>): String? {
        if (tried.size < 2) return null
        val (levels, skip) = judgeLevels(m, p) ?: return null
        val log = app.bingepilot.BuildConfig.DEBUG
        val fits = tried.mapNotNull { (n, t) -> AudioJudge.fit(levels, RefSync.cueTimes(t), skip, minFrames = 1000)?.let { n to it } }.toMap()
        if (log) fits.forEach { (n, f) -> android.util.Log.d("BingePilot", "judge ${m.id}: %s at0 %.3f (best %.3f at %+d ms) frames %d".format(n, f.at0, f.best, f.shiftMs, f.frames)) }
        val name = AudioJudge.pick(fits)
        if (log) android.util.Log.d("BingePilot", "judge ${m.id}: picked $name")
        return name
    }

    /** The last item's sound levels: the English and the human check may both ask, and reading takes ~40 s. */
    @Volatile private var lastLevels: Triple<String, FloatArray, List<LongRange>>? = null

    /** The film's sound in three windows, and the parts to skip (intro, credits); null: cannot read it. */
    private suspend fun judgeLevels(m: Item, p: MediaVersion): Pair<FloatArray, List<LongRange>>? {
        val reader = audio ?: return null
        val url = server.fileUrl(p) ?: return null
        val key = "${m.id}|$url"
        lastLevels?.takeIf { it.first == key }?.let { return it.second to it.third }
        // The reader takes the picture's bytes too: 3.5 minutes of a 4K remux would be over 1 GB
        if ((p.bitrate ?: 0) > MAX_JUDGE_KBPS) return null
        val len = m.durationMs ?: p.durationMs ?: return null
        val skip = m.markers.filter { it.type == MarkerType.Intro || it.type == MarkerType.Credits }.map { it.startMs..it.endMs }
        val from = m.markers.filter { it.type == MarkerType.Intro && it.startMs < len / 3 }.maxOfOrNull { it.endMs } ?: 0L
        val to = m.markers.filter { it.type == MarkerType.Credits && it.startMs > len / 2 }.minOfOrNull { it.startMs } ?: len
        if (to - from < 5 * 60_000) return null
        val windows = listOf(0.2, 0.5, 0.8).map { f -> (from + (to - from) * f).toLong().let { it - 35_000..it + 35_000 } }
        val t0 = System.currentTimeMillis()
        val levels = reader.levels(url, windows, mpegTs = p.container?.lowercase() in setOf("mpegts", "ts", "m2ts"), durationMs = len)
        val log = app.bingepilot.BuildConfig.DEBUG
        if (log) android.util.Log.d("BingePilot", "judge ${m.id}: audio ${if (levels == null) "none" else "read"} in ${System.currentTimeMillis() - t0}ms, windows ${windows.map { it.first / 1000 }}")
        levels ?: return null
        lastLevels = Triple(key, levels, skip)
        return levels to skip
    }


    /** Anything kept on the device for [m]: translations, their English, the sync choice, the manual delay. */
    fun hasLocal(m: Item) = SubLangs.codes.any { store.has("mt", mtKey(m, it)) } || ITEM_KINDS.any { store.has(it, m.id) }

    fun forget(m: Item) {
        SubLangs.codes.forEach { dropMachine(m, it) }
        ITEM_KINDS.forEach { store.delete(it, m.id) }
    }

    /** All subtitle data on the device, every item and show. */
    fun forgetAll() = (ITEM_KINDS + listOf("mt", "showsubs", "showfam")).forEach { store.deleteKind(it) }

    private fun showKey(m: Item, lang: String) = m.showId?.let { "$it-$lang" }

    /** The release family (SubScore.family) an episode of this show confirmed: the English kept as checked, or the user's pick. */
    fun showFamily(m: Item): String? = m.showId?.let { store.read("showfam", it)?.trim()?.ifEmpty { null } }

    private fun noteFamily(m: Item, name: String) {
        val id = m.showId ?: return
        SubScore.family(name)?.let { store.write("showfam", id, it) }
    }


    /** Episodes in a row of this show with no human subtitle that fit. */
    private fun misses(m: Item, lang: String) = showKey(m, lang)?.let { store.read("showsubs", it)?.trim()?.toIntOrNull() } ?: 0

    /** After 2 misses in a row the search is skipped, but every 4th episode looks again. */
    fun skipHuman(m: Item, lang: String): Boolean = misses(m, lang).let { it >= 2 && it % 4 != 3 }

    private fun noteHuman(m: Item, lang: String, found: Boolean) {
        val k = showKey(m, lang) ?: return
        if (found) store.delete("showsubs", k) else store.write("showsubs", k, (misses(m, lang) + 1).toString())
    }

    // ---- Pieces ----

    private suspend fun fetch(t: Track): String? = server.subtitleUrl(t)?.let { u ->
        withContext(Dispatchers.IO) { readUrl(u) }
    }

    /** An English image subtitle in the file (PGS/VobSub), not forced. */
    private fun imageRef(p: MediaVersion): Track? = p.subtitles.firstOrNull {
        !it.external && !it.forced && it.streamIndex != null && it.codec?.lowercase() in setOf("pgs", "vobsub") &&
            TrackMatcher.language(it.languageCode ?: it.language) == "eng"
    }

    /** An English text subtitle in the file to translate from: not forced, not signs only; SDH last. */
    private fun embeddedEnglish(p: MediaVersion): Track? = RefSync.references(p, "eng").firstOrNull {
        TrackMatcher.language(it.languageCode ?: it.language) == "eng" &&
            !SIGNS.containsMatchIn(it.title.orEmpty() + " " + it.label.orEmpty())
    }

    /** The film's line times from a subtitle inside the file, or null. */
    suspend fun reference(p: MediaVersion): Ref? {
        val audioLang = p.audio.firstOrNull { it.selected }?.languageCode ?: p.audio.firstOrNull()?.languageCode
        for (t in RefSync.references(p, audioLang).take(3)) {
            val times = attempt { server.subtitleTimes(p, t) } ?: continue
            if (times.size >= 100) return Ref(times, false)
        }
        return imageRef(p)?.let { t -> attempt { server.subtitleTimes(p, t) }?.takeIf { it.size >= 100 }?.let { Ref(it, true) } }
    }

    /** Offsets that put [cues] on the film, or null when they do not fit it. */
    fun match(cues: List<LongRange>, ref: Ref): LongArray? =
        if (ref.image) RefSync.align(RefSync.starts(cues), RefSync.starts(ref.times))?.offsets
        else RefSync.align(cues, ref.times)?.offsets

    /**
     * English that fits the film (kept per item): a file next to the video, else downloaded results (the
     * one English sync chose first). With [ref] each is checked against the film; without, a hash match,
     * or two releases with the same times; else the best ranked, unchecked.
     */
    suspend fun english(m: Item, p: MediaVersion, ref: Ref?, step: Step): English? {
        // Only checked English is kept: an unchecked one is looked for again next time
        store.read("entext", m.id)?.let { s -> return English(s.substringBefore('\n'), s.substringAfter('\n')) }
        fun keep(name: String, text: String, offs: LongArray?): English {
            val srt = if (offs != null && !RefSync.inSync(offs)) RefSync.shift(text, RefSync.cueTimes(text), offs) else text
            store.write("entext", m.id, name.replace('\n', ' ') + "\n" + srt)
            noteFamily(m, name)
            return English(name, srt)
        }
        // English text inside the file first: the best-timed English there is, and no download (none left some days)
        embeddedEnglish(p)?.let { t ->
            val text = attempt { server.subtitleText(p, t) }
            if (text != null && RefSync.cueTimes(text).size >= 20) return keep(t.title ?: t.label ?: "English", text, null)
        }
        p.subtitles.firstOrNull { it.external && !it.temporary && TrackMatcher.language(it.languageCode ?: it.language) == "eng" }?.let { t ->
            val text = fetch(t)
            val cues = text?.let { RefSync.cueTimes(it) }.orEmpty()
            if (text != null && cues.size >= 20) {
                val name = t.title ?: t.label ?: "English"
                if (ref == null) return keep(name, text, null)
                match(cues, ref)?.let { return keep(name, text, it) }
            }
        }
        // The generic names: the server's, and what the file's path says (SubMatch.names)
        val names = SubMatch.names(m, p.file)
        val ranked = attempt { server.searchSubtitles(m, "en") }
            ?.let { rs -> SubMatch.others(m, rs, p.file).let { o -> rs.filter { it !in o && !SubScore.partial(it.name) } } }
            ?.let { RefPick.rank(it, p.file, names, showFamily(m)) }.orEmpty()
        val scored = SubScore.score(ranked, p.file, names, showFamily(m))
        if (app.bingepilot.BuildConfig.DEBUG)
            scored.forEach { android.util.Log.d("BingePilot", "english score ${SubScore.percent(it.p)}% ${it.result.name} ${it.why}") }
        val pct = scored.associate { it.result.name to SubScore.percent(it.p) }
        fun noteScore(name: String) = pct[name]?.let { store.write("enscore", m.id, name.replace(Regex("[\t\n]"), " ") + "\t" + it) }
        val saved = store.read("enref", m.id)?.substringBefore('\n')
        val cands = (ranked.filter { it.name == saved } + ranked.filter { it.name != saved }).take(RefPick.MAX_TRIES)
        val seen = mutableListOf<Pair<SubtitleResult, String>>()
        for ((i, c) in cands.withIndex()) {
            step.on(Stage.English, i.toFloat() / cands.size, i + 1, cands.size)
            val t = attempt { server.downloadSubtitle(m, c) } ?: continue
            val text = fetch(t) ?: continue
            val cues = RefSync.cueTimes(text)
            if (cues.size < 20) continue
            if (ref != null) { match(cues, ref)?.let { noteScore(c.name); return keep(c.name, text, it) }; continue }
            // English sync's saved choice only goes first: it may have been a guess (RefPick.choose falls back)
            if (c.perfectMatch) { noteScore(c.name); return keep(c.name, text, null) }
            if (app.bingepilot.BuildConfig.DEBUG) seen.forEach { (o, ot) ->
                val r = RefSync.align(cues, RefSync.cueTimes(ot))
                android.util.Log.d("BingePilot", "english agree? ${c.name} vs ${o.name}: " + (r?.let { x ->
                    val s = x.offsets.sorted(); "z %.1f median %d inSync %b".format(x.z, s[s.size / 2], RefSync.inSync(x.offsets, 500)) } ?: "no match"))
            }
            // Two releases with the same times both fit the film (English sync's agreement)
            seen.firstOrNull { (o, ot) -> RefPick.release(o.name) != RefPick.release(c.name) &&
                RefSync.align(cues, RefSync.cueTimes(ot))?.offsets?.let { RefSync.inSync(it, 500) } == true
            }?.let { (o, ot) -> noteScore(o.name); return keep(o.name, ot, null) }
            seen += c to text
        }
        // Nothing confirms any: the best ranked, marked unchecked (the user decided, 2026-12-10).
        // The audio referee only when in doubt (the user, 2026-12-13): two releases or more were tried, and
        // our score of the first is below SubScore.SURE. It reads a few minutes of sound from the server
        val doubt = seen.map { RefPick.release(it.first.name) }.distinct().size >= 2 &&
            (seen.firstOrNull()?.let { pct[it.first.name] } ?: 0) < SubScore.SURE
        if (doubt) {
            step.on(Stage.Judge, 0f, 0, 0)
            judge(m, p, seen)?.let { (c, text) ->
                noteScore(c.name); store.write("enjudge", m.id, c.name.replace('\n', ' '))
                return keep(c.name, text, null)
            }
        }
        return seen.firstOrNull()?.let { (c, text) ->
            noteScore(c.name); English(c.name, text, checked = false, tried = seen.map { it.first.name to it.second })
        }
    }

    /**
     * A human subtitle in [lang]: always before a translation, but its times are checked too (the user,
     * 2026-12-13). With [ref], up to [RefPick.MAX_TRIES] results and the first that aligns (none: null).
     * Without one, up to [RefPick.MAX_TRIES] downloads, and the first confirmed by a hash match, or the same
     * times as a different release or as English downloaded ([english]), or the audio referee. Nothing
     * confirms: the first whose name is a sure fit, unchecked.
     */
    private suspend fun human(m: Item, p: MediaVersion, lang: String, ref: Ref?, english: List<Pair<String, String>>, step: Step,
                              found: Found? = null): Outcome.Human? {
        val (fits, rs) = found ?: candidates(m, lang)
        if (app.bingepilot.BuildConfig.DEBUG) android.util.Log.d("BingePilot", "human $lang: ${rs.size} to try, reference ${ref != null}, english ${english.size}")
        class Got(val c: SubtitleResult, val t: Track, val text: String, val cues: List<LongRange>)
        val got = mutableListOf<Got>()
        var last: Got? = null
        // The server keeps one download: a choice that is not the last one is downloaded again
        suspend fun chosen(g: Got, offs: LongArray?, checked: Boolean): Outcome.Human? {
            val t = if (g === last) g.t else attempt { server.downloadSubtitle(m, g.c) } ?: return null
            return Outcome.Human(t, g.c.name, g.text, g.cues, offs, checked)
        }
        fun same(a: List<LongRange>, b: List<LongRange>) = RefSync.align(a, b)?.offsets?.let { RefSync.inSync(it, 500) } == true
        // The preview was downloaded before the English: on the server it was replaced since
        found?.first?.let { (c, t, text) ->
            val g = Got(c, t, text, RefSync.cueTimes(text))
            if (ref != null) { match(g.cues, ref)?.let { return chosen(g, it, true) } }
            got += g
        }
        for ((i, c) in rs.withIndex()) {
            if (got.any { it.c == c }) continue
            // Without a reference a name that is not a sure fit needs something to check it by
            if (ref == null && fits[c] != SubMatch.Fit.Yes && !c.perfectMatch && english.isEmpty() && got.isEmpty()) continue
            step.on(Stage.Human, i.toFloat() / rs.size, i + 1, rs.size)
            val t = attempt { server.downloadSubtitle(m, c) } ?: continue
            val text = fetch(t) ?: continue
            val cues = RefSync.cueTimes(text)
            if (cues.size < 20) continue
            val g = Got(c, t, text, cues).also { last = it }
            if (ref != null) { match(cues, ref)?.let { return chosen(g, it, true) }; continue }
            if (c.perfectMatch || english.any { same(cues, RefSync.cueTimes(it.second)) } ||
                got.any { RefPick.release(it.c.name) != RefPick.release(c.name) && same(cues, it.cues) }) return chosen(g, null, true)
            got += g
        }
        if (ref != null || got.isEmpty()) return null
        // A hash match downloaded first (the preview) needs nothing more
        got.firstOrNull { it.c.perfectMatch }?.let { return chosen(it, null, true) }
        if (english.isNotEmpty()) got.firstOrNull { g -> english.any { same(g.cues, RefSync.cueTimes(it.second)) } }?.let { return chosen(it, null, true) }
        // The audio referee, over these and the English: a human one it picks is checked; English it picks
        // checks the human ones by alignment
        step.on(Stage.Judge, 0f, 0, 0)
        val picked = judgeTexts(m, p, got.map { it.c.name to it.text } + english)
        got.firstOrNull { it.c.name == picked }?.let { return chosen(it, null, true) }
        english.firstOrNull { it.first == picked }?.let { (_, en) ->
            val r = Ref(RefSync.cueTimes(en), false)
            got.firstNotNullOfOrNull { g -> match(g.cues, r)?.let { g to it } }?.let { (g, offs) -> return chosen(g, offs, true) }
        }
        return got.firstOrNull { fits[it.c] == SubMatch.Fit.Yes }?.let { chosen(it, null, false) }
    }

    /** Human results in [lang] that are not another show's, and the ones to try (hash matches, sure names, the rest). */
    class Found(val fits: Map<SubtitleResult, SubMatch.Fit>, val tries: List<SubtitleResult>,
                val first: Triple<SubtitleResult, Track, String>? = null) {
        operator fun component1() = fits
        operator fun component2() = tries
    }

    private suspend fun candidates(m: Item, lang: String): Found {
        val all = attempt { server.searchSubtitles(m, lang) }.orEmpty()
        val other = SubMatch.others(m, all)
        val fits = all.filter { it !in other }.associateWith { SubMatch.fit(m, it) }
        // Sure names first; others only where something can check them
        val rs = (fits.keys.filter { it.perfectMatch } + fits.filterValues { it == SubMatch.Fit.Yes }.keys + fits.keys)
            .distinct().take(RefPick.MAX_TRIES)
        return Found(fits, rs)
    }

    /**
     * Without a reference the checks take a while (English downloads, the audio referee): the first human
     * result with a sure name is downloaded at once and shown through [preview] while they run (the user,
     * 2026-12-14). The chain's outcome then confirms it, shifts it or replaces it.
     */
    private suspend fun previewHuman(m: Item, lang: String, step: Step, preview: suspend (Outcome.Human) -> Unit): Found {
        val f = candidates(m, lang)
        val c = f.tries.firstOrNull { it.perfectMatch || f.fits[it] == SubMatch.Fit.Yes } ?: return f
        step.on(Stage.Human, 0f, 1, f.tries.size)
        val t = attempt { server.downloadSubtitle(m, c) } ?: return f
        val text = fetch(t) ?: return f
        val cues = RefSync.cueTimes(text)
        if (cues.size < 20) return f
        preview(Outcome.Human(t, c.name, text, cues, null, checked = c.perfectMatch))
        return Found(f.fits, f.tries, Triple(c, t, text))
    }

    /** English [en] in [lang], kept per item. */
    private suspend fun translate(m: Item, lang: String, en: English, step: Step): Outcome.Machine {
        if (!tr.ready(lang)) { step.on(Stage.Model, 0f, 0, 0); tr.download(lang) { f -> step.on(Stage.Model, f, 0, 0) } }
        // Sounds and speaker names (SDH, common in English inside the file) are not translated
        val cues = SubText.withoutSdh(SubText.parse(en.srt))
        // The credit is added here, after the translation (which keeps one text per English cue)
        val out = SubText.withCredit(tr.translate(cues, lang) { f -> step.on(Stage.Translate, f, 0, 0) }, lang)
        val srt = SubText.toSrt(out)
        saveMachine(m, lang, en, srt)
        return Outcome.Machine(srt, en.name, en.checked)
    }

    // ---- The chain ----

    /**
     * [human]: try human subtitles first (off: translation only, the menu's choice). [useSaved]: a kept
     * translation answers at once. The server is put back as it was unless a human subtitle was chosen.
     * [ready] gets the outcome before that restore, so it can be shown without waiting for the server.
     * [force]: search for a human subtitle even where the show's record says to skip (the SubPilot button).
     * [mt] false: no translation, new or kept (translation is off for the library, show or season).
     */
    suspend fun run(
        m: Item, p: MediaVersion, lang: String, step: Step, human: Boolean = true, useSaved: Boolean = true,
        force: Boolean = false, mt: Boolean = true, ready: suspend (Outcome) -> Unit = {},
        preview: (suspend (Outcome.Human) -> Unit)? = null,
    ): Outcome {
        // Any kind: an embedded choice must be put back too
        val orig = p.subtitles.firstOrNull { it.selected }
        var keepServer = false
        var touched = false
        var result: Outcome? = null
        val touching = Step { s, f, i, n -> if (s == Stage.English || s == Stage.Human) touched = true; step.on(s, f, i, n) }
        try {
            val out: Outcome = kotlin.run chain@{
                val canMt = mt && tr.supports(lang)
                val trySearch = human && (force || !skipHuman(m, lang))
                if (!trySearch && canMt && useSaved) savedMachine(m, lang)?.let { return@chain it.outcome() }
                step.on(Stage.Reference, 0f, 0, 0)
                var ref = reference(p)
                var en: English? = null
                // Without one in the file: a human one on screen at once, while the checks run
                val found = if (ref == null && trySearch && preview != null) previewHuman(m, lang, touching, preview) else null
                // A hash match is the file's own: nothing more to check
                found?.first?.takeIf { it.first.perfectMatch }?.let { (c, t, text) ->
                    keepServer = true; noteHuman(m, lang, true); dropMachine(m, lang)
                    return@chain Outcome.Human(t, c.name, text, RefSync.cueTimes(text), null, checked = true)
                }
                // Without one in the file, checked English is the reference (and the source for translation)
                if (ref == null && (trySearch || canMt)) {
                    en = english(m, p, null, touching)
                    // Unchecked English cannot check anything
                    en?.takeIf { it.checked }?.let { ref = Ref(RefSync.cueTimes(it.srt), false) }
                }
                if (trySearch) {
                    // With checked English as the reference the preview is aligned to it like any other
                    human(m, p, lang, ref, en?.tried.orEmpty(), touching, found)?.let { h ->
                        keepServer = true; noteHuman(m, lang, true); dropMachine(m, lang)
                        return@chain h
                    }
                }
                if (human) noteHuman(m, lang, false)
                if (!canMt) return@chain Outcome.NoHuman
                if (useSaved) savedMachine(m, lang)?.let { return@chain it.outcome() }
                val source = en ?: english(m, p, ref, touching) ?: return@chain Outcome.NoEnglish
                translate(m, lang, source, step)
            }
            result = out
            ready(out)
            return out
        } finally {
            if (!keepServer && touched) withContext(NonCancellable) {
                step.on(Stage.Restore, 1f, 0, 0)
                // A translation is what shows: a download the user had (the English it may come from) is not put back
                restore(m, orig, redownload = result !is Outcome.Machine)
            }
        }
    }

    /**
     * After tries: the user's downloaded subtitle again, or no leftover download. False: it could not be put back.
     * [redownload] false: a download the user had is removed too, and the server is left with no choice saved.
     */
    suspend fun restore(m: Item, orig: Track?, redownload: Boolean = true): Boolean {
        val key = orig?.sourceKey
        if (redownload && orig != null && orig.temporary && key != null) {
            val want = TrackMatcher.language(orig.languageCode ?: orig.language)
            val lang = (SubLangs.codes + java.util.Locale.getISOLanguages()).firstOrNull { TrackMatcher.language(it) == want } ?: return false
            val r = attempt { server.searchSubtitles(m, lang) }?.firstOrNull { it.sourceKey == key } ?: return false
            return attempt { server.downloadSubtitle(m, r) } != null
        }
        // A file next to the video (or an embedded track) stays on its own: remove the last download, select it again
        val fresh = attempt { server.item(m.id) }?.version ?: return false
        fresh.subtitles.filter { it.external && it.temporary }.forEach { attempt { server.removeSubtitle(m, it) } }
        // Nothing was selected before (or a download that is gone): saving "off" would overwrite the server's own default
        if (orig == null || orig.temporary) return true
        val again = fresh.subtitles.firstOrNull { it.id == orig.id }
        return attempt { server.rememberSubtitle(fresh, again); true } ?: false
    }

    /** runCatching that lets cancellation through: a cancelled search is no "nothing found". */
    private inline fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    companion object {
        /** Files above this (kbps) get no audio referee. */
        const val MAX_JUDGE_KBPS = 15_000
        /** Signs/songs-only tracks, by name (same as the player's). */
        private val SIGNS = Regex("\\b(signs?|songs?|forced)\\b|שלטים", RegexOption.IGNORE_CASE)
        /** A subtitle file's text, with timeouts: a stalled server must not hold the chain forever. */
        fun readUrl(url: String): String? = runCatching {
            // Our own files (translation, shifted copy) are on the device
            if (url.startsWith("file:")) return@runCatching java.net.URL(url).readText()
            val c = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 10_000; readTimeout = 15_000
            }
            try { c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) } } finally { c.disconnect() }
        }.getOrNull()
    }
}
