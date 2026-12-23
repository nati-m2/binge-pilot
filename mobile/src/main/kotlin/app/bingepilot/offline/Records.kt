package app.bingepilot.offline

import app.bingepilot.core.Chapter
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.Marker
import app.bingepilot.core.MarkerType
import app.bingepilot.core.MediaVersion
import app.bingepilot.core.Tag
import app.bingepilot.core.Track
import app.bingepilot.core.TrackType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** A film or an episode on this phone, or on its way here. */
data class Saved(
    /** Whose: "<server id>/<profile id>", as the library choices ([app.bingepilot.libraryScope]). */
    val scope: String,
    /** As the server had it, with how far it was watched kept up to date here. */
    val item: Item,
    /** Asked for by the user: only the user removes it. False: a show's rule brought it, and takes it away ([Kept]). */
    val byHand: Boolean,
    val addedAt: Long,
    /** Its name in the files folder; the extension is the server file's (the player goes by it for .ts). */
    val file: String,
    val size: Long,
    val done: Boolean = false,
    /** Why it can't be downloaded; null: it can. */
    val error: String? = null,
    val subs: List<SavedSub> = emptyList(),
    /** The subtitle language it was last prepared for; null: not yet. */
    val subsFor: String? = null,
    /** The subtitle chosen while away from the server: a track id, or "" for none. */
    val subPick: String? = null,
) {
    val id get() = item.id
}

/** A subtitle file beside it: one of the server's, or [OWN]: made for this phone (a translation, or one put in sync). */
data class SavedSub(val track: Track, val file: String) {
    val own get() = track.id.startsWith(OWN)
    companion object { const val OWN = "phone:" }
}

/** A show with episodes on this phone. */
data class Kept(
    val scope: String,
    val show: Item,
    val seasons: List<Item>,
    /** Every episode, in order and without its files: what comes next, also with no server. */
    val order: List<Item>,
    /** Offline mode: so many unwatched episodes are always here, the next ones to watch. [BY_SETTING]: as many as the setting says; 0: off. */
    val keep: Int,
    /** Offline mode of this season only; null: of the whole show. */
    val season: String? = null,
) {
    val id get() = show.id
    val on get() = keep != 0
    /** The episodes offline mode goes through. */
    val follows get() = if (season == null) order else seasons.firstOrNull { it.id == season }?.let { ofSeason(order, it) }.orEmpty()
    companion object { const val BY_SETTING = -1 }
}

/** Watched without the server: told to it when it is back. */
data class Owed(
    val scope: String,
    val id: String,
    val posMs: Long = 0,
    val durMs: Long = 0,
    /** Watched to its end. */
    val over: Boolean = false,
    /** Marked watched or unwatched by hand; null: not. */
    val mark: Boolean? = null,
)

// JSON by hand: the models are the core's, which knows nothing of files. False, 0 and empty are left out.

private fun obj(vararg f: Pair<String, Any?>) = JsonObject(buildMap {
    for ((k, v) in f) when (v) {
        null, false -> {}
        is List<*> -> if (v.isNotEmpty()) put(k, JsonArray(v.map { it as JsonElement }))
        is JsonElement -> put(k, v)
        is String -> put(k, JsonPrimitive(v))
        is Number -> put(k, JsonPrimitive(v))
        is Boolean -> put(k, JsonPrimitive(v))
        is Enum<*> -> put(k, JsonPrimitive(v.name))
        else -> error("$k: ${v::class}")
    }
})

private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
private fun JsonObject.must(k: String) = s(k) ?: error("No $k")
private fun JsonObject.i(k: String) = this[k]?.jsonPrimitive?.intOrNull
private fun JsonObject.n(k: String) = this[k]?.jsonPrimitive?.longOrNull
private fun JsonObject.d(k: String) = this[k]?.jsonPrimitive?.doubleOrNull
private fun JsonObject.b(k: String) = s(k) == "true"
private fun <T> JsonObject.l(k: String, of: (JsonObject) -> T): List<T> = this[k]?.jsonArray?.map { of(it.jsonObject) }.orEmpty()

private fun Tag.json() = obj("id" to id, "name" to name, "role" to role, "thumb" to thumb)
private fun tag(o: JsonObject) = Tag(o.s("id"), o.must("name"), o.s("role"), o.s("thumb"))

private fun Track.json() = obj("id" to id, "type" to type, "codec" to codec, "language" to language, "languageCode" to languageCode, "title" to title,
    "label" to label, "channels" to channels, "profile" to profile, "selected" to selected, "default" to default, "forced" to forced, "external" to external,
    "temporary" to temporary, "sourceKey" to sourceKey, "streamIndex" to streamIndex, "dolbyVision" to dolbyVision, "dvProfile" to dolbyVisionProfile,
    "dvCompat" to dolbyVisionCompat, "colorTransfer" to colorTransfer, "bitDepth" to bitDepth, "frameRate" to frameRate)
private fun track(o: JsonObject) = Track(o.must("id"), TrackType.valueOf(o.must("type")), o.s("codec"), o.s("language"), o.s("languageCode"), o.s("title"),
    o.s("label"), o.i("channels"), o.s("profile"), o.b("selected"), o.b("default"), o.b("forced"), o.b("external"),
    o.b("temporary"), o.s("sourceKey"), o.i("streamIndex"), o.b("dolbyVision"), o.i("dvProfile"),
    o.i("dvCompat"), o.s("colorTransfer"), o.i("bitDepth"), o.d("frameRate"))

private fun MediaVersion.json() = obj("id" to id, "ref" to ref, "durationMs" to durationMs, "bitrate" to bitrate, "width" to width, "height" to height,
    "container" to container, "videoCodec" to videoCodec, "videoResolution" to videoResolution, "audioCodec" to audioCodec, "audioChannels" to audioChannels,
    "file" to file, "sizeBytes" to sizeBytes, "tracks" to tracks.map { it.json() }, "hasPreviews" to hasPreviews)
private fun version(o: JsonObject) = MediaVersion(o.must("id"), o.s("ref"), o.n("durationMs"), o.i("bitrate"), o.i("width"), o.i("height"),
    o.s("container"), o.s("videoCodec"), o.s("videoResolution"), o.s("audioCodec"), o.i("audioChannels"),
    o.s("file"), o.n("sizeBytes"), o.l("tracks", ::track), o.b("hasPreviews"))

internal fun Item.json() = obj("id" to id, "type" to type, "title" to title, "externalId" to externalId, "originalTitle" to originalTitle, "imdbId" to imdbId,
    "summary" to summary, "tagline" to tagline, "year" to year, "thumb" to thumb, "art" to art, "parentId" to parentId, "parentTitle" to parentTitle,
    "parentThumb" to parentThumb, "parentIndex" to parentIndex, "showId" to showId, "showTitle" to showTitle, "showThumb" to showThumb, "showArt" to showArt,
    "index" to index, "durationMs" to durationMs, "resumeMs" to resumeMs, "playCount" to playCount, "leafCount" to leafCount, "viewedLeafCount" to viewedLeafCount,
    "childCount" to childCount, "releaseDate" to releaseDate, "contentRating" to contentRating, "audienceRating" to audienceRating, "rating" to rating,
    "studio" to studio, "addedAt" to addedAt, "libraryId" to libraryId, "libraryTitle" to libraryTitle, "theme" to theme,
    "markers" to markers.map { obj("type" to it.type, "start" to it.startMs, "end" to it.endMs) },
    "chapters" to chapters.map { obj("index" to it.index, "title" to it.title, "start" to it.startMs, "end" to it.endMs, "thumb" to it.thumb) },
    "versions" to versions.map { it.json() }, "genres" to genres.map { it.json() }, "directors" to directors.map { it.json() },
    "writers" to writers.map { it.json() }, "cast" to cast.map { it.json() })
internal fun item(o: JsonObject) = Item(o.must("id"), ItemType.valueOf(o.must("type")), o.must("title"), o.s("externalId"), o.s("originalTitle"), o.s("imdbId"),
    o.s("summary"), o.s("tagline"), o.i("year"), o.s("thumb"), o.s("art"), o.s("parentId"), o.s("parentTitle"),
    o.s("parentThumb"), o.i("parentIndex"), o.s("showId"), o.s("showTitle"), o.s("showThumb"), o.s("showArt"),
    o.i("index"), o.n("durationMs"), o.n("resumeMs"), o.i("playCount"), o.i("leafCount"), o.i("viewedLeafCount"),
    o.i("childCount"), o.s("releaseDate"), o.s("contentRating"), o.d("audienceRating"), o.d("rating"),
    o.s("studio"), o.n("addedAt"), o.s("libraryId"), o.s("libraryTitle"), o.s("theme"),
    o.l("markers") { Marker(MarkerType.valueOf(it.must("type")), it.n("start") ?: 0, it.n("end") ?: 0) },
    o.l("chapters") { Chapter(it.i("index") ?: 0, it.s("title"), it.n("start") ?: 0, it.n("end") ?: 0, it.s("thumb")) },
    o.l("versions", ::version), o.l("genres", ::tag), o.l("directors", ::tag), o.l("writers", ::tag), o.l("cast", ::tag))

internal fun Saved.json() = obj("scope" to scope, "item" to item.json(), "byHand" to byHand, "addedAt" to addedAt, "file" to file, "size" to size, "done" to done,
    "error" to error, "subs" to subs.map { obj("track" to it.track.json(), "file" to it.file) }, "subsFor" to subsFor, "subPick" to subPick)
internal fun saved(o: JsonObject) = Saved(o.must("scope"), item(o["item"]!!.jsonObject), o.b("byHand"), o.n("addedAt") ?: 0, o.must("file"), o.n("size") ?: 0, o.b("done"),
    o.s("error"), o.l("subs") { SavedSub(track(it["track"]!!.jsonObject), it.must("file")) }, o.s("subsFor"), o.s("subPick"))

internal fun Kept.json() = obj("scope" to scope, "show" to show.json(), "seasons" to seasons.map { it.json() }, "order" to order.map { it.json() }, "keep" to keep, "season" to season)
internal fun kept(o: JsonObject) = Kept(o.must("scope"), item(o["show"]!!.jsonObject), o.l("seasons", ::item), o.l("order", ::item), o.i("keep") ?: 0, o.s("season"))

internal fun Owed.json() = obj("scope" to scope, "id" to id, "pos" to posMs, "dur" to durMs, "over" to over, "mark" to mark?.toString())
internal fun owed(o: JsonObject) = Owed(o.must("scope"), o.must("id"), o.n("pos") ?: 0, o.n("dur") ?: 0, o.b("over"), o.s("mark")?.toBoolean())
