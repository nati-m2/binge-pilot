package app.bingepilot.data

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.media.tv.TvContract
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import app.bingepilot.AppContainer
import app.bingepilot.MainActivity
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import app.bingepilot.visibleSections
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

/**
 * "Play Next" on the Android TV home screen: Continue watching, written to the system's Watch Next list.
 * Our rows are replaced as a whole on every sync. Pictures are copied here and served by [ArtProvider],
 * so no server address with a token lands in the system's database.
 */
object WatchNext {
    private const val TAG = "WatchNext"
    private const val MAX = 10
    /** MainActivity extras: play this item from this point. */
    const val EXTRA_PLAY = "play"
    const val EXTRA_OFFSET = "offset"

    suspend fun sync(app: AppContainer, ctx: Context, items: List<Item>) = withContext(Dispatchers.IO) {
        runCatching {
            val server = app.server ?: return@runCatching
            val cr = ctx.contentResolver
            val prefs = ctx.getSharedPreferences("watchnext", Context.MODE_PRIVATE)
            // Ours only: the ids we inserted last time
            prefs.getStringSet("ids", emptySet()).orEmpty().forEach { id ->
                runCatching { cr.delete(TvContract.buildWatchNextProgramUri(id.toLong()), null, null) }
            }
            val dir = File(ctx.cacheDir, ArtProvider.DIR).apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val now = System.currentTimeMillis()
            val ids = mutableSetOf<String>()
            items.take(MAX).forEachIndexed { i, m ->
                val art = picture(app, server.imageUrl(m.thumb ?: m.art, 480, 270), File(dir, "${m.id.filter(Char::isLetterOrDigit)}.jpg"))
                val play = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    .putExtra(EXTRA_PLAY, m.id).putExtra(EXTRA_OFFSET, m.resumeMs ?: 0L)
                val v = ContentValues().apply {
                    val episode = m.type == ItemType.Episode
                    put(TvContract.WatchNextPrograms.COLUMN_TYPE,
                        if (episode) TvContract.WatchNextPrograms.TYPE_TV_EPISODE else TvContract.WatchNextPrograms.TYPE_MOVIE)
                    put(TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE,
                        if ((m.resumeMs ?: 0) > 0) TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE else TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_NEXT)
                    put(TvContract.WatchNextPrograms.COLUMN_TITLE, if (episode) m.showTitle ?: m.title else m.title)
                    if (episode) {
                        put(TvContract.WatchNextPrograms.COLUMN_EPISODE_TITLE, m.title)
                        m.parentIndex?.let { put(TvContract.WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER, it.toString()) }
                        m.index?.let { put(TvContract.WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER, it.toString()) }
                    }
                    m.summary?.let { put(TvContract.WatchNextPrograms.COLUMN_SHORT_DESCRIPTION, it.take(200)) }
                    art?.let {
                        put(TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI, ArtProvider.uri(ctx, it.name).toString())
                        put(TvContract.WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, TvContract.WatchNextPrograms.ASPECT_RATIO_16_9)
                    }
                    m.durationMs?.let { put(TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS, it.toInt()) }
                    m.resumeMs?.let { put(TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, it.toInt()) }
                    // Newest first, in the server's order
                    put(TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, now - i * 1000L)
                    put(TvContract.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, m.id)
                    put(TvContract.WatchNextPrograms.COLUMN_INTENT_URI, play.toUri(Intent.URI_INTENT_SCHEME))
                }
                cr.insert(TvContract.WatchNextPrograms.CONTENT_URI, v)?.let { ids += ContentUris.parseId(it).toString() }
            }
            prefs.edit().putStringSet("ids", ids).apply()
            Log.d(TAG, "${ids.size} rows")
        }.onFailure { Log.w(TAG, "sync failed: $it") }
    }

    /** Continue watching from the server (shown libraries only), then [sync]. In the background. */
    fun refresh(app: AppContainer, ctx: Context) {
        @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
            runCatching {
                val server = app.server ?: return@launch
                val shown = app.visibleSections(server.libraries()).map { it.id }.toSet()
                sync(app, ctx.applicationContext, server.continueWatching().filter { it.libraryId == null || it.libraryId in shown })
            }
        }
    }

    /** [sync] in the background (pictures take a moment; nobody waits for them). */
    fun post(app: AppContainer, ctx: Context, items: List<Item>) {
        @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) { sync(app, ctx.applicationContext, items) }
    }

    /** Removes our rows (sign out). */
    fun clear(ctx: Context) {
        val prefs = ctx.getSharedPreferences("watchnext", Context.MODE_PRIVATE)
        prefs.getStringSet("ids", emptySet()).orEmpty().forEach { id ->
            runCatching { ctx.contentResolver.delete(TvContract.buildWatchNextProgramUri(id.toLong()), null, null) }
        }
        prefs.edit().remove("ids").apply()
    }

    private fun picture(app: AppContainer, url: String?, to: File): File? {
        url ?: return null
        return runCatching {
            app.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) return null
                to.outputStream().use { out -> r.body!!.byteStream().copyTo(out) }
            }
            to
        }.getOrNull()
    }
}

/** Read-only pictures for the home screen's Play Next row, from one cache folder. */
class ArtProvider : ContentProvider() {
    companion object {
        const val DIR = "watchnext"
        fun uri(ctx: Context, name: String): Uri = Uri.parse("content://${ctx.packageName}.art/$name")
    }

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") return null
        val ctx = context ?: return null
        val name = uri.lastPathSegment ?: return null
        // A bare file name from our folder, nothing else
        if (!name.matches(Regex("[A-Za-z0-9]+\\.jpg"))) return null
        val f = File(File(ctx.cacheDir, DIR), name)
        return if (f.exists()) ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY) else null
    }

    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
