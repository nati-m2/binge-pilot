package app.bingepilot.data

import android.content.Context
import java.util.UUID

/** Small key/value settings; secrets go through TokenStore. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("bingepilot", Context.MODE_PRIVATE)

    val clientId: String
        get() = sp.getString("clientId", null) ?: UUID.randomUUID().toString().also {
            sp.edit().putString("clientId", it).apply()
        }

    /** This install's own code, made at random. It is in every report ([Reports]), and the developer's list for [DevTools] goes by it. Not [clientId], which the server knows. */
    /** Made once: two threads that both find none (the settings screen, a report) must not make two. One already made stays. */
    val installCode: String
        get() = sp.getString("installCode", null) ?: synchronized(CODE_LOCK) {
            sp.getString("installCode", null) ?: app.bingepilot.core.Testers.newCode().also { sp.edit().putString("installCode", it).apply() }
        }
    var devTools: Boolean
        get() = sp.getBoolean("devTools", false)
        set(v) = sp.edit().putBoolean("devTools", v).apply()
    var devPaintTags: Boolean
        get() = sp.getBoolean("devPaintTags", false)
        set(v) = sp.edit().putBoolean("devPaintTags", v).apply()

    /** Language code from [Languages] ("en" default). Independent of the system language. */
    var language: String
        get() = sp.getString("lang", "en") ?: "en"
        set(v) = sp.edit().putString("lang", v).apply()

    /** Accent color id (ui/Theme.kt Accents): "teal" (default), "orange" or "blue". */
    var accent: String
        get() = sp.getString("accent", "teal") ?: "teal"
        set(v) = sp.edit().putString("accent", v).apply()

    var serverId: String?
        get() = sp.getString("serverId", null)
        set(v) = sp.edit().putString("serverId", v).apply()

    var serverName: String?
        get() = sp.getString("serverName", null)
        set(v) = sp.edit().putString("serverName", v).apply()

    /** "plex" (also when unset: saved before Jellyfin) or "jellyfin". */
    var serverKind: String
        get() = sp.getString("serverKind", null) ?: "plex"
        set(v) = sp.edit().putString("serverKind", v).apply()

    /** The signed-in Jellyfin user (Jellyfin has no account apart from the server). */
    var jellyfinUser: String?
        get() = sp.getString("jellyfinUser", null)
        set(v) = sp.edit().putString("jellyfinUser", v).apply()

    /** Last connection that worked; re-checked on start. */
    var serverUri: String?
        get() = sp.getString("serverUri", null)
        set(v) = sp.edit().putString("serverUri", v).apply()

    /** The address the user typed for this server ([Connection.address]); null: found by itself. */
    var serverAddress: String?
        get() = sp.getString("serverAddress", null)
        set(v) = sp.edit().putString("serverAddress", v).apply()

    /** auto | dolby | dolby_dts | ac3 | pcm */
    var audioMode: String
        get() = sp.getString("audioMode", "auto") ?: "auto"
        set(v) = sp.edit().putString("audioMode", v).apply()

    /** 2 = stereo speakers (surround is decoded and downmixed on device), 6 = 5.1 system. */
    var speakers: Int
        get() = sp.getInt("speakers", 6)
        set(v) = sp.edit().putInt("speakers", v).apply()

    /** 5.1 only: non-Dolby surround via "server" (AC3 conversion) or "device" (decoded here, no server work). */
    var surroundVia: String
        get() = sp.getString("surroundVia", "server") ?: "server"
        set(v) = sp.edit().putString("surroundVia", v).apply()

    /** System click/focus sounds while browsing. */
    /** Rows of cards wrap: past the last card to the first, and back. */
    var wrapRows: Boolean
        get() = sp.getBoolean("wrapRows", true)
        set(v) = sp.edit().putBoolean("wrapRows", v).apply()

    /** An update the user put off with "Later": not offered again on start, only newer ones. */
    var updateSkipped: Long
        get() = sp.getLong("updateSkipped", 0)
        set(v) = sp.edit().putLong("updateSkipped", v).apply()

    /** Beta versions (pre-releases on GitHub) are offered as updates too. */
    var betaUpdates: Boolean
        get() = sp.getBoolean("betaUpdates", false)
        set(v) = sp.edit().putBoolean("betaUpdates", v).apply()

    var uiSounds: Boolean
        get() = sp.getBoolean("uiSounds", true)
        set(v) = sp.edit().putBoolean("uiSounds", v).apply()

    /** Show theme song on the show page (like PM4K). */
    var themeMusic: Boolean
        get() = sp.getBoolean("themeMusic", true)
        set(v) = sp.edit().putBoolean("themeMusic", v).apply()

    /** Theme gain (linear). The Shield's Dolby chain makes small cuts inaudible, so steps are wide. */
    var themeVolume: Float
        get() = sp.getFloat("themeVolume", 0.03f)
        set(v) = sp.edit().putFloat("themeVolume", v).apply()

    /** Intro marker: "button" | "auto" | "off". */
    var skipIntro: String
        get() = sp.getString("skipIntro", "button") ?: "button"
        set(v) = sp.edit().putString("skipIntro", v).apply()

    /** Credits marker: "button" | "auto" | "off". Skipping credits goes to the next episode. */
    var skipCredits: String
        get() = sp.getString("skipCredits", "button") ?: "button"
        set(v) = sp.edit().putString("skipCredits", v).apply()

    /** Seek previews: "all" (server images, else made on the device), "server", "off". */
    var seekPreviews: String
        get() = sp.getString("seekPreviews", "all") ?: "all"
        set(v) = sp.edit().putString("seekPreviews", v).apply()

    /** Auto skip waits this many seconds (0 at once, 5, 7, 10 or 15), counting down on the button. */
    var skipCountdown: Int
        get() = sp.getInt("skipCountdown", 5)
        set(v) = sp.edit().putInt("skipCountdown", v).apply()

    /** When the last report was sent: it lists the crashes (Android's ApplicationExitInfo) after this time. */
    var lastExitSeen: Long
        get() = sp.getLong("lastExitSeen", 0L)
        set(v) = sp.edit().putLong("lastExitSeen", v).apply()

    /** Show the skip button this many seconds before the intro/credits start (0 off, 2, 5 or 10); the old on/off was 2. */
    var skipEarlySec: Int
        get() = sp.getInt("skipEarlySec", if (sp.getBoolean("skipEarly", false)) 2 else 0)
        set(v) = sp.edit().putInt("skipEarlySec", v).remove("skipEarly").apply()

    /** Player options shown in the audio & subtitles panel (Settings > Playback); off hides them. */
    var sleepTimerOption: Boolean
        get() = sp.getBoolean("sleepTimerOption", false)
        set(v) = sp.edit().putBoolean("sleepTimerOption", v).apply()
    var nightOption: Boolean
        get() = sp.getBoolean("nightOption", false)
        set(v) = sp.edit().putBoolean("nightOption", v).apply()

    /** Debug builds: add made-up profiles to "Who is watching?" to try the screen (test_prefs demoProfiles=true). */
    var demoProfiles: Boolean
        get() = sp.getBoolean("demoProfiles", false)
        set(v) = sp.edit().putBoolean("demoProfiles", v).apply()

    /** Start in the last Plex Home profile; off: ask who is watching (when there are several). */
    var autoProfile: Boolean
        get() = sp.getBoolean("autoProfile", true)
        set(v) = sp.edit().putBoolean("autoProfile", v).apply()

    /** Night mode: loud parts softer, dialogue up (only when the device decodes the audio). */
    var nightMode: Boolean
        get() = sp.getBoolean("nightMode", false)
        set(v) = sp.edit().putBoolean("nightMode", v).apply()

    /** Start the next episode when one ends. */
    var autoNext: Boolean
        get() = sp.getBoolean("autoNext", true)
        set(v) = sp.edit().putBoolean("autoNext", v).apply()

    /** Player options: the stats panel stays on screen (for odd files). */
    var statsOverlay: Boolean
        get() = sp.getBoolean("statsOverlay", false)
        set(v) = sp.edit().putBoolean("statsOverlay", v).apply()

    /** Automatic subtitles: a human one that passes the sync check, else machine translation (SubPilot). */
    var autoDownloadSub: Boolean
        get() = sp.getBoolean("autoDownloadSub", false)
        set(v) = sp.edit().putBoolean("autoDownloadSub", v).apply()

    /** The Hebrew model chosen in versions before the model library, once: it moves to OpusMt.choose. */
    fun takeOldHebrewModel(): String? = sp.getString("mtHebrewModel", null)?.also { sp.edit().remove("mtHebrewModel").apply() }

    /** While an AI translation is made and shown (SubPilot): lines not ready yet in English, not missing. Off by default. */
    var mtShowEnglish: Boolean
        get() = sp.getBoolean("mtShowEnglish", false)
        set(v) = sp.edit().putBoolean("mtShowEnglish", v).apply()

    /**
     * AI translations are shared through the server (one that takes them: [app.bingepilot.core.Features.subtitleUpload]):
     * a finished one goes up, and those of other devices are used. Off: neither ([app.bingepilot.core.NoSharedTranslations]).
     */
    var subUpload: Boolean
        get() = sp.getBoolean("subUpload", true)
        set(v) = sp.edit().putBoolean("subUpload", v).apply()

    /** Subtitle results whose name says another show or episode: "hide" (default) or "dim" (grey, at the end). */
    var otherSubs: String
        get() = sp.getString("otherSubs", "hide") ?: "hide"
        set(v) = sp.edit().putString("otherSubs", v).apply()

    /** Cap of the data kept on the device ([LocalStore]), in MB. */
    var storeLimitMb: Int
        get() = sp.getInt("storeLimitMb", 20)
        set(v) = sp.edit().putInt("storeLimitMb", v).apply()

    /**
     * Smart sync: at the start of playback and after each download, a subtitle file is synced by itself:
     * to the text subtitle inside the video, else to the recommended English one. Replaces "check after a
     * download" and "sync to English automatically"; the old "off" of the first is kept.
     */
    var smartSync: Boolean
        get() = sp.getBoolean("smartSync", sp.getBoolean("syncAfterDownload", true))
        set(v) = sp.edit().putBoolean("smartSync", v).apply()

    /** Subtitle size, percent of the default (60 small, 80 medium, 100 large, 130 extra large). */
    var subScale: Int
        get() = sp.getInt("subScale", 80)
        set(v) = sp.edit().putInt("subScale", v).apply()

    /** Subtitle look: names of SubFont / SubColor / SubEdge. */
    var subFont: String
        get() = sp.getString("subFont", null) ?: "Sans"
        set(v) = sp.edit().putString("subFont", v).apply()
    var subColor: String
        get() = sp.getString("subColor", null) ?: "White"
        set(v) = sp.edit().putString("subColor", v).apply()
    var subEdge: String
        get() = sp.getString("subEdge", null) ?: "Outline"
        set(v) = sp.edit().putString("subEdge", v).apply()

    /**
     * Subtitle languages (ISO 639-1), the default first: search and download order, automatic subtitles,
     * machine translation target. Defaults to the UI language, then English or Hebrew.
     */
    var subLangs: List<String>
        get() = sp.getString("subLangs", null)?.split(',')?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }
            ?: (sp.getString("subLang", null) ?: Languages.byCode(language).tag).let { d -> listOf(d) + listOf("en", "he").filter { it != d }.take(1) }
        set(v) = sp.edit().putString("subLangs", v.distinct().joinToString(",")).apply()

    /** The default subtitle language; setting it moves it to the top of [subLangs]. */
    var subLang: String
        get() = subLangs.first()
        set(v) { subLangs = listOf(v) + subLangs.filter { it != v } }

    var av1Convert: Boolean
        get() = sp.getBoolean("av1Convert", true)
        set(v) = sp.edit().putBoolean("av1Convert", v).apply()

    /** Per-library sort and filter, remembered between visits. */
    fun libSort(key: String, def: String): String = sp.getString("sort_$key", def) ?: def
    fun setLibSort(key: String, v: String) = sp.edit().putString("sort_$key", v).apply()
    fun libFilter(key: String): String = sp.getString("filter_$key", "all") ?: "all"
    fun setLibFilter(key: String, v: String) = sp.edit().putString("filter_$key", v).apply()

    /**
     * Library keys shown in the app, per [scope] (a profile on a server, see AppContainer.libraryScope; before
     * older versions a server id); null = not chosen yet.
     */
    fun visibleSections(scope: String?): Set<String>? =
        scope?.let { sp.getStringSet("sections_$it", null) }

    fun setVisibleSections(scope: String?, keys: Set<String>) {
        if (scope != null) sp.edit().putStringSet("sections_$scope", keys).apply()
    }

    /** Library keys in the user's order, per [scope]; null = server order. */
    fun sectionOrder(scope: String?): List<String>? =
        scope?.let { sp.getString("order_$it", null) }?.split(',')?.filter { it.isNotEmpty() }

    fun setSectionOrder(scope: String?, keys: List<String>) {
        if (scope != null) sp.edit().putString("order_$scope", keys.joinToString(",")).apply()
    }

    /** The profile watching now (Plex Home member or Jellyfin user), shown in the Home header. */
    var profileName: String?
        get() = sp.getString("profileName", null)
        set(v) = sp.edit().putString("profileName", v).apply()

    /** Plex: its plex.tv uuid (Jellyfin's is [jellyfinUser]); scopes the library choices. */
    var profileId: String?
        get() = sp.getString("profileId", null)
        set(v) = sp.edit().putString("profileId", v).apply()

    /** Its picture, when it has one. */
    var profileThumb: String?
        get() = sp.getString("profileThumb", null)
        set(v) = sp.edit().putString("profileThumb", v).apply()

    /** Shows and seasons played with subtitles off (per server; the server's own choice is left alone). */
    fun subsOff(id: String?): Boolean = id != null && "$serverId:$id" in (sp.getStringSet("subsOff", null) ?: emptySet())

    fun setSubsOff(id: String, off: Boolean) {
        val all = (sp.getStringSet("subsOff", null) ?: emptySet()).toMutableSet()
        if (off) all += "$serverId:$id" else all -= "$serverId:$id"
        sp.edit().putStringSet("subsOff", all).apply()
    }

    /** Libraries, shows and seasons where SubPilot never translates by itself (per server, on the device). */
    fun mtOff(id: String?): Boolean = id != null && "$serverId:$id" in (sp.getStringSet("mtOff", null) ?: emptySet())

    fun setMtOff(id: String, off: Boolean) {
        val all = (sp.getStringSet("mtOff", null) ?: emptySet()).toMutableSet()
        if (off) all += "$serverId:$id" else all -= "$serverId:$id"
        sp.edit().putStringSet("mtOff", all).apply()
    }

    /** Debug only: the server gets no positions or watched marks (test_prefs testQuiet=true; core/QuietServer). */
    val testQuiet get() = sp.getBoolean("testQuiet", false)

    /** Debug test hook: sets a stored value by its key, typed like the value already there. */
    fun debugSet(key: String, value: String) {
        val e = sp.edit()
        when (val old = sp.all[key]) {
            is Int -> e.putInt(key, value.toInt())
            is Boolean -> e.putBoolean(key, value.toBoolean())
            is Long -> e.putLong(key, value.toLong())
            else -> when {
                old == null && value.toIntOrNull() != null -> e.putInt(key, value.toInt())
                old == null && (value == "true" || value == "false") -> e.putBoolean(key, value.toBoolean())
                else -> e.putString(key, value)
            }
        }
        e.commit()
    }

    private companion object {
        /** One for every Prefs of this process: they share the one file. */
        val CODE_LOCK = Any()
    }
}
