package app.bingepilot.data

import android.content.Context
import app.bingepilot.AppContainer
import app.bingepilot.core.Item

/** A phone has no Play Next row: the calls the shared code makes do nothing here. */
@Suppress("UNUSED_PARAMETER")
object WatchNext {
    fun refresh(app: AppContainer, ctx: Context) {}
    fun post(app: AppContainer, ctx: Context, items: List<Item>) {}
    fun clear(ctx: Context) {}
}
