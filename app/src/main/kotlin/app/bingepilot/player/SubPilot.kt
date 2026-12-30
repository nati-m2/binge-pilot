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
import app.bingepilot.core.SubTries
import app.bingepilot.core.SubtitleResult
import app.bingepilot.core.Track
import app.bingepilot.core.TrackMatcher
import app.bingepilot.data.LocalStore
import app.bingepilot.data.MachineTranslator
import app.bingepilot.data.SubLangs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * Automatic subtitles in a language ("subtitle autopilot"): a human
 * subtitle, else a machine translation of English. Either way, the one whose times fit the film best.
 * Works on any item, with or without a player (the next episode is prepared while this one plays).
 *
 * Times are confirmed by evidence ([Run.confirmed]): a reference for the film's times (a subtitle in the
 * file, or English that was itself confirmed), a hash match, two releases with the same times, or the
 * audio referee. The server keeps one download per item, so tries replace each other ([Run]); the
 * user's is put back unless a human subtitle was chosen (it stays, selected).
 * [upload]: finished translations go to the server too ([publish]).
 */
class SubPilot(private val server: MediaServer, private val store: LocalStore, private val tr: MachineTranslator,
               private val audio: ServerAudio? = null, private val upload: () -> Boolean = { false }) {

    /** The film's line times: [image] for an image subtitle (starts only). */
    class Ref(val times: List<LongRange>, val image: Boolean = false)

    /** A downloaded subtitle: the result, the server's track for it, its text and line times. */
    class Sub(val result: SubtitleResult, val track: Track, val text: String, val cues: List<LongRange>) {
        val name get() = result.name
    }

    /**
     * English to translate from; [srt] on the film's times when [checked]. Unchecked: nothing confirmed it,
     * and [tried] holds every English downloaded (they may still confirm a human subtitle).
     */
    class English(val name: String, val srt: String, val checked: Boolean = true, val tried: List<Sub> = emptyList())

    enum class Stage { Reference, English, Judge, Human, Model, Translate, Restore }

    sealed interface Outcome {
        /**
         * Downloaded and selected on the server; [offsets] to apply (null or in sync: as it is). [checked]: its
         * times were confirmed; false: nothing could (yellow ring).
         */
        class Human(val track: Track, val name: String, val text: String, val cues: List<LongRange>, val offsets: LongArray?,
                    val checked: Boolean = offsets != null) : Outcome
        /** [checked] false: from English nothing could confirm (yellow ring). */
        class Machine(val srt: String, val from: String, val checked: Boolean = true) : Outcome
        /** No human one, and no translation into this language. */
        data object NoHuman : Outcome
        /** No English that fits the film: nothing to translate. */
        data object NoEnglish : Outcome
        /** The server downloaded none of the tries (its subtitle service is down or its daily limit used up; it doesn't say which): nothing was judged. [name]: the first it refused. */
        data class Refused(val name: String) : Outcome
    }

    fun interface Step { fun on(stage: Stage, f: Float, i: Int, n: Int) }

    // ---- Stored per item and per show ----

    private fun mtKey(m: Item, lang: String) = "${m.id}-$lang"

    /** A translation kept for [m]: text, the English it came from ("" when it was made on another device, [takeUpload]), and when it was made. */
    class Saved(val srt: String, val from: String, val at: Long, val checked: Boolean, /** Made with what the tag step changed in colour (there may be nothing). */ val painted: Boolean) {
        fun outcome() = Outcome.Machine(srt, from, checked)

        /** What made it, from its own credit line: the model may have been switched since. */
        val by: String get() = SubText.creditedTo(srt)
    }

    fun savedMachine(m: Item, lang: String): Saved? = store.read("mt", mtKey(m, lang))?.let { s ->
        val head = s.substringBefore('\n').split('\t')
        // Made with colours, and shown so only while they are on
        Saved(s.substringAfter('\n').let { if (tr.paint()) it else MachineTranslator.plain(it) }, head[0], head.getOrNull(1)?.toLongOrNull() ?: 0L, head.getOrNull(2) != "unchecked", head.getOrNull(3) == "painted")
            // One kept by an older version gets its name now
            .also { store.name("mt", mtKey(m, lang), SubText.signed(m, it.by)) }
    }

    /** The translation kept for [m] when the model on this device is stronger than the one that made it: to be made again. */
    fun weaker(m: Item, lang: String): Saved? = savedMachine(m, lang)?.takeIf { again(it, lang) }

    /** Also one without the colours asked for now. */
    private fun again(s: Saved, lang: String) = tr.betterThan(s.by, lang) || (!s.painted && tr.paints(s.by, lang))

    private fun saveMachine(m: Item, lang: String, en: English, srt: String) {
        val by = SubText.creditedTo(srt)
        val marks = (if (en.checked) "" else "unchecked") + (if (tr.paints(by, lang)) "\tpainted" else "")
        store.write("mt", mtKey(m, lang), oneLine(en.name) + "\t" + System.currentTimeMillis() + (if (marks.isEmpty()) "" else "\t$marks") + "\n" + srt, SubText.signed(m, by))
    }

    fun dropMachine(m: Item, lang: String) = MT_KINDS.forEach { store.delete(it, mtKey(m, lang)) }

    // ---- Our translations on the server ----

    private fun uploads(all: List<Track>, lang: String) =
        all.filter { ours(it) != null && TrackMatcher.language(it.languageCode ?: it.language) == TrackMatcher.language(lang) }

    /** Every translation of [m] goes, made from an English the user replaced; those on the server are not taken from now on. */
    private suspend fun dropAll(m: Item) {
        SubLangs.codes.forEach { dropMachine(m, it) }
        val there = attempt { server.item(m.id) }?.versions.orEmpty().flatMap { it.subtitles }.filter { ours(it) != null }
        if (there.isNotEmpty()) store.write("mtold", m.id, there.joinToString("\n") { it.id })
    }

    /** The server's translation of ours into [lang] that is better than the one kept here (or there is none here); not where the user asked for one by hand. */
    private fun better(m: Item, p: MediaVersion, lang: String): Track? {
        val here = savedMachine(m, lang)
        val old = store.read("mtold", m.id)?.lines().orEmpty()
        val best = uploads(p.subtitles, lang).filter { it.id !in old }.maxByOrNull { tr.strength(ours(it)!!, lang) } ?: return null
        return best.takeIf { !machinePicked(m, lang) && (here == null || tr.strength(ours(it)!!, lang) > tr.strength(here.by, lang)) }
    }

    fun hasBetterUpload(m: Item, p: MediaVersion, lang: String) = better(m, p, lang) != null

    /** Takes [better]: it is kept here from now on, as one made here. False: there is none, or it can't be read. */
    suspend fun takeUpload(m: Item, p: MediaVersion, lang: String): Boolean {
        val t = better(m, p, lang) ?: return false
        val srt = server.subtitleUrl(t)?.let { u -> withContext(Dispatchers.IO) { readUrl(u) } }?.takeIf { RefSync.cueTimes(it).size >= 20 } ?: return false
        store.write("mt", mtKey(m, lang), "\t" + System.currentTimeMillis() + "\n" + srt, SubText.signed(m, SubText.creditedTo(srt)))
        store.write("mtup", mtKey(m, lang), ours(t)!!)
        return true
    }

    /**
     * Puts the translation kept for [m] on the server, in place of our weaker ones there: another device, or this one with
     * the app gone, has it at once. Only one whose times were checked. [made]: just now, so it replaces its equal too; else
     * it goes up once (deleted there by the user, it does not come back). Fails in silence: a shared server may not allow it.
     */
    suspend fun publish(m: Item, lang: String, made: Boolean = false) {
        if (!upload() || !server.features.subtitleUpload) return
        val mine = savedMachine(m, lang)?.takeIf { it.checked } ?: return
        if (!made && store.read("mtup", mtKey(m, lang)) == mine.by) return
        val there = uploads((attempt { server.item(m.id) } ?: return).versions.flatMap { it.subtitles }, lang)
        val best = there.maxOfOrNull { tr.strength(ours(it)!!, lang) }
        val own = tr.strength(mine.by, lang)
        // The user's own choice of what it was made from goes before a stronger model's
        if (best != null && if (made) best > own && !machinePicked(m, lang) else best >= own) {
            if (best == own) store.write("mtup", mtKey(m, lang), mine.by)
            return
        }
        if (attempt { server.uploadSubtitle(m, SubText.signed(m, mine.by), lang, MachineTranslator.plain(mine.srt)) } != true) return
        store.write("mtup", mtKey(m, lang), mine.by)
        there.forEach { attempt { server.removeSubtitle(m, it) } }
    }

    /** The user chose a translation of [m] into [lang] by hand: no automatic run replaces it with a human subtitle. */
    fun pickMachine(m: Item, lang: String) = store.write("mtpick", mtKey(m, lang), "1")
    fun machinePicked(m: Item, lang: String) = store.has("mtpick", mtKey(m, lang))

    /** The English that [m]'s translations are made from (null: none kept yet). */
    fun englishName(m: Item): String? = store.read("entext", m.id)?.substringBefore('\n')

    /** Checked English, already on the film's times. */
    private fun keptEnglish(m: Item): English? = store.read("entext", m.id)?.let { English(it.substringBefore('\n'), it.substringAfter('\n')) }

    /** The name and line times of [m]'s checked English, to sync by with no download (null: none kept). */
    fun keptEnglishTimes(m: Item): Pair<String, List<LongRange>>? =
        keptEnglish(m)?.let { it.name to RefSync.cueTimes(it.srt) }?.takeIf { it.second.size >= 20 }

    /** Keeps [text] as [m]'s checked English, shifted by [offs] when it is off; the show's family follows it. */
    private fun keepEnglish(m: Item, name: String, text: String, offs: LongArray?, src: String = "auto", verified: Boolean = true): English {
        val srt = if (offs != null && !RefSync.inSync(offs)) RefSync.shift(text, RefSync.cueTimes(text), offs) else text
        store.write("entext", m.id, oneLine(name) + "\n" + srt)
        val shift = offs?.takeIf { !RefSync.inSync(it) }?.let { it.sorted()[it.size / 2] }
        store.write("ensrc", m.id, src + "\t" + (shift ?: "") + (if (verified) "" else "\tunverified"))
        noteFamily(m, name)
        return English(name, srt)
    }

    /**
     * The user picked [text] as the English to translate from: it replaces the kept one (put on the film's
     * times when the file has a subtitle to check by), and translations made from another English go.
     * False: the file has a subtitle to check by and [text] does not fit it (another episode or cut); nothing changes.
     */
    suspend fun useEnglish(m: Item, p: MediaVersion, name: String, text: String): Boolean {
        val ref = reference(p)
        val offs = ref?.let { match(RefSync.cueTimes(text), it) }
        if (ref != null && offs == null) return false
        keepEnglish(m, name, text, offs, "hand", verified = ref != null)
        dropAll(m)
        return true
    }


    /** Our score (percent) of the English the translations come from; null: not a download, or none yet. */
    fun englishScore(m: Item): Int? = store.read("enscore", m.id)?.split('\t')?.getOrNull(1)?.toIntOrNull()

    /** The English [englishScore] is about. */
    fun englishScoreName(m: Item): String? = store.read("enscore", m.id)?.substringBefore('\t')

    /** The English the audio referee chose for [m], if it chose. */
    fun judgedName(m: Item): String? = store.read("enjudge", m.id)?.trim()

    /** Anything kept on the device for [m]: translations, their English, the sync choice, the manual delay. */
    fun hasLocal(m: Item) = SubLangs.codes.any { store.has("mt", mtKey(m, it)) } || ITEM_KINDS.any { store.has(it, m.id) }

    fun forget(m: Item) = forget(store, m)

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

    // ---- The film's times ----

    /** An English image subtitle in the file (PGS/VobSub), not forced. */
    private fun imageRef(p: MediaVersion): Track? = p.subtitles.firstOrNull {
        !it.external && !it.forced && it.streamIndex != null && it.codec?.lowercase() in setOf("pgs", "vobsub") &&
            TrackMatcher.language(it.languageCode ?: it.language) == "eng"
    }

    private fun fullEnglish(t: Track) = !t.external && !t.forced && TrackMatcher.language(t.languageCode ?: t.language) == "eng" &&
        !SIGNS.containsMatchIn(t.title.orEmpty() + " " + t.label.orEmpty())

    /** English text subtitles in the file to translate from: not forced, not signs only; SDH last. */
    private fun embeddedEnglish(p: MediaVersion): List<Track> = RefSync.references(p, "eng").filter { fullEnglish(it) }

    /** The text of [t] inside the file, 20 lines or more. Never asked twice: it may take reading the whole file. */
    private suspend fun insideText(p: MediaVersion, t: Track): String? =
        attempt { server.subtitleText(p, t) }?.takeIf { RefSync.cueTimes(it).size >= 20 }

    private fun insideName(t: Track) = t.title ?: t.label ?: "English"

    /** The kept English is a download SubPilot chose on its own: English inside the file goes before it. */
    private fun keptIsAuto(m: Item) = keptSrc(m) in setOf("auto", "side") && !keptPicked(m)

    /** The user chose the kept English from the list ("auto+"): English inside the file no longer goes before it. */
    fun pickKept(m: Item) {
        val s = store.read("ensrc", m.id) ?: return
        if (keptIsAuto(m)) store.write("ensrc", m.id, s.replaceFirst("\t", "+\t"))
    }
    private fun keptPicked(m: Item) = store.read("ensrc", m.id)?.substringBefore('\t')?.endsWith("+") == true

    /** Where the kept English came from: inside, side (a file next to the video), auto (a download of ours), hand (the user's). */
    private fun keptSrc(m: Item) = store.read("ensrc", m.id)?.trim()?.substringBefore('\t')?.removeSuffix("+")

    enum class From { Inside, Side, Download }

    /** Where the English called [name], which [m] is translated from, came from. */
    fun englishFrom(m: Item, p: MediaVersion, name: String): From = when {
        name != englishName(m) -> From.Download // unchecked ones are not kept, and are always downloads
        keptSrc(m) == "inside" -> From.Inside
        keptSrc(m) == "side" -> From.Side
        keptSrc(m) == null && embeddedEnglish(p).any { insideName(it) == name } -> From.Inside
        else -> From.Download
    }

    /** How far (ms, the middle line) the kept English was moved onto the film; null: it was in time. */
    fun englishShift(m: Item): Long? = store.read("ensrc", m.id)?.split('\t')?.getOrNull(1)?.trim()?.toLongOrNull()

    /** The kept English was taken with nothing to check its times by (the user's pick, a file next to the video). */
    fun englishUnverified(m: Item) = store.read("ensrc", m.id)?.trim()?.endsWith("unverified") == true

    /** [t] is English inside the file whose text can be read, to translate from. */
    fun canUseInside(p: MediaVersion, t: Track) = embeddedEnglish(p).any { it.id == t.id }

    /** The user chose [t], inside the file, to translate from: as [useEnglish], over a download kept before. False: not readable. */
    suspend fun useInside(m: Item, p: MediaVersion, t: Track): Boolean {
        val text = insideText(p, t) ?: run { unreadable += m.id; return false }
        unreadable -= m.id
        keepEnglish(m, insideName(t), text, null, "inside")
        store.delete("enscore", m.id); store.delete("enjudge", m.id)
        dropAll(m)
        return true
    }

    /** Why English inside the file can't be translated from. */
    enum class InsideIssue { Container, Image, Unreadable }

    /** Items whose English inside the file could not be read, this session. */
    private val unreadable = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Null: the file has no English inside, or it can be used. */
    fun insideIssue(m: Item, p: MediaVersion): InsideIssue? = when {
        p.subtitles.none { fullEnglish(it) } -> null
        p.container?.lowercase() != "mkv" -> InsideIssue.Container
        embeddedEnglish(p).isEmpty() -> InsideIssue.Image
        m.id in unreadable -> InsideIssue.Unreadable
        else -> null
    }

    /** The film's line times from a subtitle inside the file, or null. */
    suspend fun reference(p: MediaVersion): Ref? {
        val audioLang = p.audio.firstOrNull { it.selected }?.languageCode ?: p.audio.firstOrNull()?.languageCode
        for (t in RefSync.references(p, audioLang).take(3)) {
            val times = attempt { server.subtitleTimes(p, t) } ?: continue
            if (times.size >= 100) return Ref(times)
        }
        return imageRef(p)?.let { t -> attempt { server.subtitleTimes(p, t) }?.takeIf { it.size >= 100 }?.let { Ref(it, true) } }
    }

    /** Offsets that put [cues] on the film, or null when they do not fit it. Off the main thread: seconds of FFTs. */
    suspend fun match(cues: List<LongRange>, ref: Ref): LongArray? = withContext(Dispatchers.Default) {
        if (ref.image) RefSync.align(RefSync.starts(cues), RefSync.starts(ref.times))?.offsets
        else RefSync.align(cues, ref.times)?.offsets
    }

    // ---- English to translate from ----

    /** Our ranking of [m]'s English results (no download), our score (percent) of each by name, and how many were found. */
    private suspend fun rankedEnglish(m: Item, p: MediaVersion): Triple<List<SubtitleResult>, Map<String, Int>, Int> {
        // The generic names: the server's, and what the file's path says (SubMatch.names)
        val names = SubMatch.names(m, p.file)
        val family = showFamily(m)
        val all = attempt { server.searchSubtitles(m, "en") }.orEmpty()
        val ranked = SubMatch.others(m, all, p.file).let { o -> all.filter { it !in o && !SubScore.partial(it.name) } }
            .let { RefPick.rank(it, p.file, names, family) }
        // Scored among all the results, as the window scores them: popularity is against the most downloaded
        val scored = SubScore.score(all, p.file, names, family)
        if (DEBUG) scored.forEach { log("english score ${SubScore.percent(it.p)}% ${it.result.name} ${it.why}") }
        return Triple(ranked, scored.associate { it.result.name to SubScore.percent(it.p) }, all.size)
    }

    // ---- What SubPilot will try, and what it did with each (the window's SubPilot page) ----

    /** What a run did with one candidate. */
    enum class Mark { Trying, Refused, BadTiming, Unconfirmed, Skipped, Chosen, ChosenUnchecked }

    /** Marks of the last run per item, this session only: item id → [markKey] → mark. */
    private val marks = java.util.concurrent.ConcurrentHashMap<String, MutableMap<String, Mark>>()

    /** Called (on any thread) when a mark changes. */
    @Volatile var onMark: (() -> Unit)? = null

    /** A run on [m] happened this session. */
    fun ran(m: Item) = marks.containsKey(m.id)

    /** What the last run on [m] did with [r]. */
    fun mark(m: Item, r: SubtitleResult): Mark? = marks[m.id]?.get(markKey(r))

    /** The user chose [r] by hand: [k] is what came of it; what was chosen before is not any more. */
    fun markPicked(m: Item, r: SubtitleResult, k: Mark) {
        val all = marks.getOrPut(m.id) { java.util.concurrent.ConcurrentHashMap() }
        if (k == Mark.Chosen || k == Mark.ChosenUnchecked)
            all.filterValues { it == Mark.Chosen || it == Mark.ChosenUnchecked }.keys.forEach { all[it] = Mark.Unconfirmed }
        all[markKey(r)] = k
        onMark?.invoke()
    }

    /** Plex gives a result a new id on every search: its file's number (OpenSubtitles) stays. */
    private fun markKey(r: SubtitleResult) = r.sourceKey ?: r.name

    /** One candidate in SubPilot's order: [human] in the language, else English to translate; [pct] our name score. */
    class Cand(val result: SubtitleResult, val human: Boolean, val pct: Int?)

    /**
     * What a run will try, in its order, without downloading: human ones in [lang] (not another show's), then
     * [ready], English it needs no download for (kept, inside the file, next to the video), then English to
     * download ([mt]). [others]: results in [lang] of other titles, not tried.
     */
    class Plan(val cands: List<Cand>, val ready: List<Ready>, val others: Int, val found: Int) {
        /** The place in the list (from 1) of [cands]' [i]: [ready] comes after the human ones. */
        fun number(i: Int) = i + 1 + if (cands[i].human) 0 else ready.size
    }

    /** English that needs no download; [inside]: its track in the file. */
    class Ready(val name: String, val inside: Track?)

    suspend fun plan(m: Item, p: MediaVersion, lang: String, mt: Boolean): Plan {
        val all = attempt { server.searchSubtitles(m, lang) }.orEmpty()
        val hp = humanScores(m, p, all)
        val (tries, _) = humanOrder(m, all, hp)
        val humans = tries.map { Cand(it, true, hp[it]) }
        val other = SubMatch.others(m, all).size
        if (!mt || !tr.supports(lang)) return Plan(humans, emptyList(), other, all.size)
        val inside = embeddedEnglish(p).firstOrNull()?.takeIf { m.id !in unreadable }?.let { Ready(insideName(it), it) }
        val kept = keptEnglish(m)?.name?.let { Ready(it, null) }
        // The order of [Run.english]: a download it chose on its own goes after English inside the file
        val ready = (if (keptIsAuto(m)) listOfNotNull(inside, kept) else listOfNotNull(kept, inside))
            .let { l -> if (kept != null && keptSrc(m) == "inside" && inside != null) listOf(Ready(kept.name, inside.inside)) else l }
            .distinctBy { it.name }.ifEmpty {
                listOfNotNull(p.subtitles.firstOrNull { it.external && !it.temporary && TrackMatcher.language(it.languageCode ?: it.language) == "eng" }
                    ?.let { Ready(insideName(it), null) })
            }
        val (ranked, pct) = rankedEnglish(m, p)
        val saved = store.read("enref", m.id)?.substringBefore('\n')
        val en = (ranked.filter { it.name == saved } + ranked.filter { it.name != saved }).take(RefPick.MAX_TRIES)
        return Plan(humans + en.filter { r -> ready.none { it.name == r.name } }.map { Cand(it, false, pct[it.name]) }, ready, other, all.size)
    }

    /** Our score (percent) of each, among all the results, as the language page scores them. */
    private fun humanScores(m: Item, p: MediaVersion, all: List<SubtitleResult>): Map<SubtitleResult, Int> =
        SubScore.score(all, p.file, SubMatch.names(m, p.file), showFamily(m)).associate { it.result to SubScore.percent(it.p) }

    /**
     * Human results to try, not another show's, nor one scored under [SubScore.TRY] (unless a hash match):
     * hash matches, then sure names, then the rest; and each one's fit.
     */
    private fun humanOrder(m: Item, all: List<SubtitleResult>, scores: Map<SubtitleResult, Int>): Pair<List<SubtitleResult>, Map<SubtitleResult, SubMatch.Fit>> {
        val other = SubMatch.others(m, all)
        val fits = all.filter { it !in other && (it.perfectMatch || (scores[it] ?: 0) >= SubScore.TRY) }.associateWith { SubMatch.fit(m, it) }
        val tries = (fits.keys.filter { it.perfectMatch } + fits.filterValues { it == SubMatch.Fit.Yes }.keys + fits.keys)
            .distinct().take(RefPick.MAX_TRIES)
        return tries to fits
    }

    // ---- The audio referee ----

    /** [Run.judge] on texts by name (also the debug hook test_judge); the name it picked, or null. */
    suspend fun judgeTexts(m: Item, p: MediaVersion, tried: List<Pair<String, String>>): String? =
        judgeIndex(m, p, tried)?.let { tried[it].first }

    /**
     * The audio referee: three windows of 70 s of the film's sound, read from the server, between Plex intro
     * and credits; the index of the text that fits the speech clearly best ([AudioJudge.pick]), or null.
     * It only chooses, it never shifts.
     */
    private suspend fun judgeIndex(m: Item, p: MediaVersion, tried: List<Pair<String, String>>): Int? {
        if (tried.size < 2) return null
        val (levels, skip) = judgeLevels(m, p) ?: return null
        // Keyed by place: an English and a human result may share a name
        val fits = withContext(Dispatchers.Default) {
            tried.withIndex().mapNotNull { (i, nt) ->
                AudioJudge.fit(levels, RefSync.cueTimes(nt.second), skip, minFrames = 1000)?.let { "$i" to it }
            }.toMap()
        }
        if (DEBUG) fits.forEach { (i, f) -> log("judge ${m.id}: %s at0 %.3f (best %.3f at %+d ms) frames %d".format(tried[i.toInt()].first, f.at0, f.best, f.shiftMs, f.frames)) }
        val i = AudioJudge.pick(fits)?.toInt()
        if (DEBUG) log("judge ${m.id}: picked ${i?.let { tried[it].first }}")
        return i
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
        if (DEBUG) log("judge ${m.id}: audio ${if (levels == null) "none" else "read"} in ${System.currentTimeMillis() - t0}ms, windows ${windows.map { it.first / 1000 }}")
        levels ?: return null
        lastLevels = Triple(key, levels, skip)
        return levels to skip
    }

    /**
     * A translation shown while it is made: [posMs] is where the viewer is (any
     * thread), [english] shows the English of lines not ready yet, [show] gets the lines so far.
     */
    class Live(val posMs: () -> Long, val english: Boolean, val show: suspend (List<SubText.Cue>) -> Unit)

    // ---- The chain ----

    /**
     * [human]: try human subtitles first (off: translation only, the menu's choice). [useSaved]: a kept
     * translation answers at once; one by a weaker model than this device's is made again, and answers when that can't be.
     * The server is put back as it was unless a human subtitle was chosen; a translation then goes up to it ([publish]).
     * [ready] gets the outcome before that restore, so it can be shown without waiting for the server.
     * [force]: search for a human subtitle even where the show's record says to skip (the SubPilot button).
     * [mt] false: no translation, new or kept (translation is off for the library, show or season).
     * [preview] (a player): without a reference in the file, a human subtitle to show while it is checked.
     * [wrong]: the download the server holds is wrong (another title, or it does not fit the file): it is
     * not put back, whatever the outcome (no download spent to bring a mistake back).
     * [live] (a player): a translation is shown while it is made, from where the viewer is ([Live]).
     */
    suspend fun run(
        m: Item, p: MediaVersion, lang: String, step: Step, human: Boolean = true, useSaved: Boolean = true,
        force: Boolean = false, mt: Boolean = true, ready: suspend (Outcome) -> Unit = {},
        preview: (suspend (Outcome.Human) -> Unit)? = null, wrong: Boolean = false, live: Live? = null,
    ): Outcome {
        val run = Run(m, p, lang, step, wrong, live)
        run.tell("started, " + listOfNotNull(if (human) "a human subtitle first" else "translation only", "asked for by hand".takeIf { force },
            if (!mt) "translation is off here" else if (!tr.supports(lang)) "no translation into this language" else null,
            "the download on the server is wrong".takeIf { wrong }).joinToString())
        var out: Outcome? = null
        var error: Throwable? = null
        try {
            out = run.chain(human, useSaved, force, mt, preview)
            ready(out)
            return out
        } catch (e: Throwable) {
            error = e
            throw e
        } finally {
            run.tell(run.ending(out, error))
            // The server holds what is on screen: a human one chosen stays; else the user's again, unless it was
            // wrong (then none); with a translation on screen, no download (the English it came from is kept here)
            if (!run.keepServer && (run.touched || wrong)) withContext(NonCancellable) {
                step.on(Stage.Restore, 1f, 0, 0)
                restore(m, run.orig, redownload = out !is Outcome.Machine)
            }
            if (out is Outcome.Machine) withContext(NonCancellable) { publish(m, lang, run.made) }
        }
    }

    /** One run of the chain on one item: what it downloaded, and what the server holds now. */
    private inner class Run(val m: Item, val p: MediaVersion, val lang: String, outer: Step, wrong: Boolean, val live: Live?) {
        /** A translation runs beside the human search: only it moves the ring (the window's card still shows the tries). */
        var quiet = false
        val step = Step { s, f, i, n -> at = s; if (!quiet || s == Stage.Model || s == Stage.Translate) outer.on(s, f, i, n) }
        /** The stage it is in, for the report (a search shows none: it has no ring of its own). */
        @Volatile private var at: Stage? = null

        /** The user's selection before, to put back (any kind: an embedded choice too); not a wrong download. */
        val orig: Track? = p.subtitles.firstOrNull { it.selected }?.takeUnless { wrong && it.temporary }
        /** A download happened: the server must be put back, unless [keepServer]. */
        var touched = false
        /** A human subtitle was chosen: it stays selected on the server. */
        var keepServer = false
        /** The translation was made in this run. */
        var made = false
        /** The result the server holds now (one download per item). */
        private var onServer: SubtitleResult? = null

        init { marks[m.id] = java.util.concurrent.ConcurrentHashMap() }

        fun mark(r: SubtitleResult, k: Mark) {
            marks[m.id]?.put(markKey(r), k)
            synchronized(tried) { tried[r.name] = k }
            onMark?.invoke()
        }

        // ---- For the report ----

        /** What came of each result, in the order tried. */
        private val tried = linkedMapOf<String, Mark>()

        fun tell(text: String) = SubTries.note(m, "SubPilot $lang: $text")

        /** The results of a search in the order they are tried, with our score; the rest only counted. */
        private fun tellTries(what: String, tries: List<SubtitleResult>, all: Int, score: (SubtitleResult) -> Int?) =
            tell("$what: ${tries.size} of $all to try" + tries.joinToString("") { "\n${score(it) ?: "?"}%: ${SubTries.short(it.name)}" })

        /** How the run ended, at which step, and what came of each try. */
        fun ending(out: Outcome?, error: Throwable?): String {
            fun sure(yes: Boolean) = if (yes) "times confirmed" else "nothing could confirm its times"
            val how = when (out) {
                is Outcome.Human -> "human subtitle, ${sure(out.checked)}: ${SubTries.short(out.name)}"
                is Outcome.Machine -> "translation ${if (made) "made now" else "kept from before"}, ${sure(out.checked)}, from: ${SubTries.short(out.from)}"
                Outcome.NoHuman -> "no human subtitle, and no translation here"
                Outcome.NoEnglish -> "no English to translate from"
                is Outcome.Refused -> "the server gave none of the downloads"
                null -> if (error is CancellationException) "stopped from outside" else "failed, ${error?.let { SubTries.why(it) }}"
            }
            return "ended at ${at ?: "the start"}: $how" + synchronized(tried) { tried.toList() }.joinToString("") { (name, k) ->
                "\n" + when (k) {
                    Mark.Trying -> "not read"
                    Mark.Refused -> "not given by the server"
                    Mark.BadTiming -> "times do not fit the file"
                    Mark.Unconfirmed -> "nothing confirmed its times"
                    Mark.Skipped -> "not downloaded, the name is not surely this title's"
                    Mark.Chosen -> "chosen"
                    Mark.ChosenUnchecked -> "chosen, unconfirmed"
                } + ": " + SubTries.short(name)
            }
        }

        suspend fun chain(human: Boolean, useSaved: Boolean, force: Boolean, mt: Boolean,
                          preview: (suspend (Outcome.Human) -> Unit)?): Outcome = coroutineScope {
            val canMt = mt && tr.supports(lang)
            val search = human && (force || !skipHuman(m, lang))
            val saved = if (canMt && useSaved) savedMachine(m, lang) else null
            val good = saved?.takeUnless { again(it, lang) }
            if (!search) good?.let { return@coroutineScope it.outcome() }
            step.on(Stage.Reference, 0f, 0, 0)
            // In a player, English that needs no download (kept, or inside the file) is translated at once,
            // beside the human search: a human one that fits still wins, and replaces it.
            // Only with the model on the device or already on its way (no 95MB download for a run a human one
            // may win), and its failure does not stop the search (it is tried again the usual way after)
            val early = if (live != null && search && canMt && (tr.ready(lang) || tr.downloading(lang)) && good == null) readyEnglish() else null
            val mtJob = early?.let { e -> quiet = true; async { try { translate(e) } catch (c: CancellationException) { throw c } catch (x: Exception) { log("early translation failed: $x"); null } } }
            try {
                var ref = reference(p)
                tell(if (ref != null) "a subtitle in the file gives the film's times" else "no subtitle in the file to check times by")
                if (human && !search) tell("no search in $lang: none fit in this show's last episodes")
                val humans = if (search) humanTries() else emptyList()
                // No reference in the file: the checks take a while, so a human one is on screen meanwhile
                val shown = if (ref == null && preview != null && mtJob == null) preview(humans, preview) else null
                // A hash match is timed to this very file: nothing more to check
                if (shown?.result?.perfectMatch == true) found(shown, null, true)?.let { return@coroutineScope it }
                var en: English? = early
                var looked = early != null
                if (ref == null && en?.checked == true) ref = Ref(RefSync.cueTimes(en.srt))
                if (ref == null && (search || canMt) && !looked) {
                    en = english(null); looked = true
                    // Confirmed English is the reference; unchecked English only takes part in the checks below
                    en?.takeIf { it.checked }?.let { ref = Ref(RefSync.cueTimes(it.srt)) }
                }
                if (search) human(humans, ref, en?.tried.orEmpty(), shown)?.let { return@coroutineScope it }
                if (human) noteHuman(m, lang, false)
                quiet = false
                mtJob?.await()?.let { return@coroutineScope it }
                if (!canMt) return@coroutineScope Outcome.NoHuman
                good?.let { return@coroutineScope it.outcome() }
                // Looked for already and none: the same search again would find none
                val source = en ?: (if (looked) null else english(ref))
                    ?: return@coroutineScope saved?.outcome() ?: refused?.takeIf { downloaded == 0 }?.let { Outcome.Refused(it) } ?: Outcome.NoEnglish
                translate(source)
            } finally {
                // A human one won (or the run stopped): the translation beside it stops; what it did is thrown away
                mtJob?.cancel()
            }
        }

        /** English to translate from with no download: the kept one, or text inside the file. */
        suspend fun readyEnglish(): English? {
            val kept = keptEnglish(m)
            if (kept != null && !keptIsAuto(m)) return kept
            val all = embeddedEnglish(p).take(3)
            if (all.isEmpty() || kept != null && m.id in unreadable) return kept
            // A short one may be signs its name does not tell: a full one first (its lines are counted from the index)
            // Not in the index: the whole file is read for it, so only one such track
            val order = if (all.size == 1) all else {
                val lines = all.associateWith { attempt { server.subtitleTimes(p, it) }?.size ?: 0 }
                val (indexed, not) = all.partition { lines.getValue(it) > 0 }
                indexed.sortedBy { if (lines.getValue(it) >= 100) 0 else 1 } + not.take(1)
            }
            for (t in order) {
                val text = insideText(p, t) ?: continue
                unreadable -= m.id
                return keepEnglish(m, insideName(t), text, null, "inside")
            }
            log("english inside ${m.id}: none of ${order.size} could be used")
            unreadable += m.id
            return kept
        }

        // ---- Server ----

        /** Downloads [r] (it replaces what the server held) and reads it; null: failed, or under 20 lines. */
        /** The first download the server refused, and how many it made. */
        var refused: String? = null
        var downloaded = 0

        suspend fun download(r: SubtitleResult, stage: Stage, i: Int, n: Int): Sub? {
            step.on(stage, i.toFloat() / n, i + 1, n)
            touched = true
            mark(r, Mark.Trying)
            val t = attempt { server.downloadSubtitle(m, r) } ?: run { refused = refused ?: r.name; mark(r, Mark.Refused); return null }
            onServer = r; downloaded++
            val text = server.subtitleUrl(t)?.let { u -> withContext(Dispatchers.IO) { readUrl(u) } } ?: return null
            val cues = RefSync.cueTimes(text)
            if (cues.size < 20) { mark(r, Mark.BadTiming); return null }
            return Sub(r, t, text, cues)
        }

        /** [s] chosen: it stays on the server (downloaded again if a later try replaced it). */
        suspend fun found(s: Sub, offs: LongArray?, checked: Boolean): Outcome.Human? {
            val t = if (onServer == s.result) s.track else attempt { server.downloadSubtitle(m, s.result) }?.also { onServer = s.result } ?: return null
            keepServer = true
            mark(s.result, if (checked) Mark.Chosen else Mark.ChosenUnchecked)
            noteHuman(m, lang, true); dropMachine(m, lang)
            return Outcome.Human(t, s.name, s.text, s.cues, offs, checked)
        }

        // ---- Evidence ----

        /**
         * Times confirmed without a reference: a hash match, or the same times (within 500 ms) as one of
         * [others] from a different release. Two copies of one release prove nothing.
         */
        suspend fun confirmed(s: Sub, others: List<Sub>): Boolean = s.result.perfectMatch || withContext(Dispatchers.Default) {
            others.any {
                it !== s && RefPick.release(it.name) != RefPick.release(s.name) &&
                    RefSync.align(s.cues, it.cues)?.offsets?.let { o -> RefSync.inSync(o, 500) } == true
            }
        }

        /** The audio referee over [subs]: the one it picks, or null. */
        suspend fun judge(subs: List<Sub>): Sub? {
            if (subs.size < 2) return null
            step.on(Stage.Judge, 0f, 0, 0)
            return judgeIndex(m, p, subs.map { it.name to it.text })?.let { subs[it] }
        }

        // ---- Human ----

        /** Human results to try, not another show's: hash matches, then sure names, then the rest. */
        private var fits: Map<SubtitleResult, SubMatch.Fit> = emptyMap()

        suspend fun humanTries(): List<SubtitleResult> {
            at = Stage.Human
            val all = attempt { server.searchSubtitles(m, lang) }.orEmpty()
            val scores = humanScores(m, p, all)
            val (tries, f) = humanOrder(m, all, scores)
            tellTries("results in $lang", tries, all.size) { scores[it] }
            fits = f
            return tries
        }

        private fun sure(r: SubtitleResult) = r.perfectMatch || fits[r] == SubMatch.Fit.Yes

        /** The first sure one, downloaded and shown through [show] while the checks run. */
        suspend fun preview(tries: List<SubtitleResult>, show: suspend (Outcome.Human) -> Unit): Sub? {
            val i = tries.indexOfFirst { sure(it) }.takeIf { it >= 0 } ?: return null
            val s = download(tries[i], Stage.Human, i, tries.size) ?: return null
            show(Outcome.Human(s.track, s.name, s.text, s.cues, null, checked = s.result.perfectMatch))
            return s
        }

        /**
         * A human subtitle: always before a translation, but its times are checked too.
         * With [ref]: the first of [tries] that aligns, with its offsets; none: null (they do not fit this file).
         * Without: the first confirmed by a hash match or the same times as [english] or another human release;
         * else the audio referee over all of them (English it picks becomes the reference); else the first sure
         * name, unchecked. [shown]: already downloaded (the preview).
         */
        suspend fun human(tries: List<SubtitleResult>, ref: Ref?, english: List<Sub>, shown: Sub?): Outcome.Human? {
            if (DEBUG) log("human $lang: ${tries.size} to try, reference ${ref != null}, english ${english.size}")
            val got = listOfNotNull(shown).toMutableList()
            if (ref != null) {
                shown?.let { s -> match(s.cues, ref)?.let { return found(s, it, true) }; mark(s.result, Mark.BadTiming) }
                for ((i, r) in tries.withIndex()) {
                    if (r == shown?.result) continue
                    val s = download(r, Stage.Human, i, tries.size) ?: continue
                    match(s.cues, ref)?.let { return found(s, it, true) }
                    mark(r, Mark.BadTiming)
                }
                return null
            }
            shown?.takeIf { confirmed(it, english) }?.let { return found(it, null, true) }
            for ((i, r) in tries.withIndex()) {
                if (r == shown?.result) continue
                // A name that is not a sure fit only where something can check it
                if (!sure(r) && english.isEmpty() && got.isEmpty()) { mark(r, Mark.Skipped); continue }
                val s = download(r, Stage.Human, i, tries.size) ?: continue
                if (confirmed(s, english + got)) return found(s, null, true)
                got += s
                mark(r, Mark.Unconfirmed)
            }
            shown?.let { mark(it.result, Mark.Unconfirmed) }
            if (got.isEmpty()) return null
            when (val j = judge(got + english)) {
                null -> {}
                in got -> return found(j, null, true)
                // English that fits the speech checks the human ones by alignment
                else -> got.firstNotNullOfOrNull { s -> match(s.cues, Ref(j.cues))?.let { s to it } }?.let { (s, o) -> return found(s, o, true) }
            }
            return got.firstOrNull { sure(it.result) }?.let { found(it, null, false) }
        }

        // ---- English ----

        /**
         * English to translate from (kept per item when checked), in order: the kept one; English text inside
         * the file; an English file next to the video; downloaded results by [RefPick.rank] (the one English
         * sync chose first). With [ref] each is checked against the film; without, by [confirmed], then the
         * audio referee when in doubt; else the best ranked, unchecked.
         */
        suspend fun english(ref: Ref?): English? {
            // Only checked English is kept: an unchecked one is looked for again next time.
            // English text inside the file first: the best-timed English there is, and no download (none left some days)
            readyEnglish()?.let { return it }
            at = Stage.English
            tell("no English in the file to use" + (insideIssue(m, p)?.let { " (${it.name})" } ?: ""))
            p.subtitles.firstOrNull { it.external && !it.temporary && TrackMatcher.language(it.languageCode ?: it.language) == "eng" }?.let { t ->
                val text = server.subtitleUrl(t)?.let { u -> withContext(Dispatchers.IO) { readUrl(u) } }
                val cues = text?.let { RefSync.cueTimes(it) }.orEmpty()
                if (text != null && cues.size >= 20) {
                    val name = t.title ?: t.label ?: "English"
                    if (ref == null) return keepEnglish(m, name, text, null, "side", verified = false)
                    match(cues, ref)?.let { return keepEnglish(m, name, text, it, "side") }
                }
            }
            val (ranked, pct, all) = rankedEnglish(m, p)
            fun keep(s: Sub, offs: LongArray?): English {
                mark(s.result, Mark.Chosen)
                pct[s.name]?.let { store.write("enscore", m.id, oneLine(s.name) + "\t" + it) }
                return keepEnglish(m, s.name, s.text, offs)
            }
            // English sync's saved choice goes first, but only first: it may have been a guess (RefPick.choose falls back)
            val saved = store.read("enref", m.id)?.substringBefore('\n')
            val tries = (ranked.filter { it.name == saved } + ranked.filter { it.name != saved }).take(RefPick.MAX_TRIES)
            tellTries("English results", tries, all) { pct[it.name] }
            val seen = mutableListOf<Sub>()
            for ((i, r) in tries.withIndex()) {
                val s = download(r, Stage.English, i, tries.size) ?: continue
                if (ref != null) { match(s.cues, ref)?.let { return keep(s, it) }; mark(r, Mark.BadTiming); continue }
                if (s.result.perfectMatch) return keep(s, null)
                // Two releases with the same times both fit the film: the earlier one ranked higher
                seen.firstOrNull { confirmed(s, listOf(it)) }?.let { return keep(it, null) }
                seen += s
                mark(r, Mark.Unconfirmed)
            }
            // Nothing confirms any: the best ranked, marked unchecked.
            // The audio referee only when in doubt: two releases or more were tried, and
            // our score of the first is below SubScore.SURE
            val doubt = seen.map { RefPick.release(it.name) }.distinct().size >= 2 && (seen.firstOrNull()?.let { pct[it.name] } ?: 0) < SubScore.SURE
            if (doubt) judge(seen)?.let { s ->
                store.write("enjudge", m.id, oneLine(s.name))
                return keep(s, null)
            }
            val first = seen.firstOrNull() ?: return null
            mark(first.result, Mark.ChosenUnchecked)
            pct[first.name]?.let { store.write("enscore", m.id, oneLine(first.name) + "\t" + it) }
            return English(first.name, first.text, checked = false, tried = seen.toList())
        }

        // ---- Translation ----

        /** [en] in [lang], kept per item. */
        suspend fun translate(en: English): Outcome.Machine {
            val t0 = System.currentTimeMillis()
            if (!tr.ready(lang)) { step.on(Stage.Model, 0f, 0, 0); tr.download(lang) { f -> step.on(Stage.Model, f, 0, 0) } }
            val by = tr.creditName(lang) // the user may switch models meanwhile
            // Sounds and speaker names (SDH, common in English inside the file) are not translated
            val cues = SubText.withoutSdh(SubText.parse(en.srt))
            val t1 = System.currentTimeMillis()
            var first = 0L
            // A player: filled from where the viewer is, shown as it goes; the ring is the work done of all
            val cast = m.cast.mapNotNull { c -> c.role?.let { r -> app.bingepilot.core.LineTags.Tag2(r, c.name) } }
            val done = if (live != null) tr.stream(cues, lang, live.posMs, live.english, cast, { f -> step.on(Stage.Translate, f, 0, 0) }) { ready ->
                if (first == 0L) first = System.currentTimeMillis()
                if (ready.isNotEmpty()) live.show(ready)
            } else tr.translate(cues, lang, cast) { f -> step.on(Stage.Translate, f, 0, 0) }
            if (DEBUG) log("translate $lang: ${cues.size} lines, model ${t1 - t0}ms, " +
                (if (first > 0) "first lines ${first - t1}ms, " else "") + "all ${System.currentTimeMillis() - t1}ms${if (live != null) " (live)" else ""}")
            // The credit is added here, after the translation (which keeps one text per English cue)
            val out = SubText.withCredit(done, lang, by)
            val srt = SubText.toSrt(out)
            saveMachine(m, lang, en, srt); made = true
            return Outcome.Machine(srt, en.name, en.checked)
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
        /** What is kept for one item (besides its translations, "mt"). */
        private val ITEM_KINDS = listOf("entext", "enref", "subdelay", "enscore", "enjudge", "ensrc", "mtold")
        /** The same for a translation: its text, that the user asked for it, and that it went up to the server. */
        private val MT_KINDS = listOf("mt", "mtpick", "mtup")

        /** A translation this app put on the server ([publish]): what made it; null: any other subtitle. */
        fun ours(t: Track): String? = SubText.uploadedBy(t.title).takeIf { t.external && !t.temporary }

        /** On the server through this app: a download, or a translation of ours (a file beside the video is not). */
        fun added(t: Track) = t.external && (t.temporary || ours(t) != null)

        /** What is kept on the device for one item (the player, or an episode's menu in its season). */
        fun forget(store: LocalStore, m: Item) {
            SubLangs.codes.forEach { l -> MT_KINDS.forEach { store.delete(it, "${m.id}-$l") } }
            ITEM_KINDS.forEach { store.delete(it, m.id) }
        }

        /** Everything SubPilot keeps on the device, for every show and film (Settings > Subtitles). */
        fun forgetAll(store: LocalStore, cacheDir: java.io.File) {
            (ITEM_KINDS + MT_KINDS + listOf("showsubs", "showfam")).forEach { store.deleteKind(it) }
            SubTries.clear()
            // Translations and synced copies the player made (none is playing while Settings is open)
            listOf("mt", "synced", "preview").forEach { java.io.File(cacheDir, it).deleteRecursively() }
        }

        /** Files above this (kbps) get no audio referee. */
        const val MAX_JUDGE_KBPS = 15_000
        /** Signs/songs-only tracks, by name (same as the player's). */
        private val SIGNS = Regex("\\b(signs?|songs?|forced)\\b|שלטים", RegexOption.IGNORE_CASE)
        private val DEBUG = app.bingepilot.BuildConfig.DEBUG
        private fun log(s: String) = android.util.Log.d("BingePilot", s)
        /** A name on one line, with no tabs (the store's header lines). */
        private fun oneLine(s: String) = s.replace(Regex("[\t\n]"), " ")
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
