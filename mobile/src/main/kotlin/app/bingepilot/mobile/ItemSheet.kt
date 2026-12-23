package app.bingepilot.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.Screen
import app.bingepilot.ui.ServerImage
import app.bingepilot.ui.cardTitle
import app.bingepilot.ui.menuItems
import app.bingepilot.ui.streamLabel
import kotlinx.coroutines.launch
import app.bingepilot.ui.listRes

private fun iconOf(label: Int): ImageVector = when (label) {
    R.string.menu_mark_watched, R.string.menu_season_watched -> Lu.CheckCircle
    R.string.menu_mark_unwatched, R.string.menu_season_unwatched -> Lu.EyeOff
    R.string.playback_settings -> Lu.Sliders
    R.string.watchlist_add, R.string.favorites_add -> Lu.Bookmark
    R.string.watchlist_remove, R.string.favorites_remove -> Lu.BookmarkOn
    R.string.subs_on_season, R.string.subs_on_show -> Lu.Captions
    R.string.subs_off_season, R.string.subs_off_show -> Lu.CaptionsOff
    R.string.sub_forget -> Lu.Rewind
    R.string.mt_on_season, R.string.mt_off_season, R.string.mt_on_show, R.string.mt_off_show -> Lu.Languages
    R.string.menu_go_show -> Lu.Tv
    R.string.menu_go_library -> Lu.Library
    R.string.menu_refresh -> Lu.Refresh
    R.string.menu_delete -> Lu.Trash
    else -> Lu.Info
}

/** What can be done with [item] (the TV's menu, as a sheet). [onInfo]: the file's details, on the title's own page; [season]: the one a show's page is at. */
@Composable
fun ItemSheet(item: Item, onDismiss: () -> Unit, onInfo: (() -> Unit)? = null, season: Item? = null, onChanged: () -> Unit) {
    val app = LocalContextApp()
    val nav = LocalNav.current
    val server = app.requireServer()
    // Not the sheet's own scope: a choice closes the sheet, and the request goes on
    val scope = LocalContextScope.current
    var tracks by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { app.watchlist.ensureKeys() }
    app.watchlist.keys.value // again once the list is known
    var phone by remember { mutableStateOf<String?>(null) }
    val off = rememberOffline()
    var part by remember { mutableStateOf<Item?>(null) }
    if (phone == "keep") { KeepOf(item, part, onDismiss); return }
    if (phone == "remove") { ConfirmSheet(item.title, stringResource(R.string.m_dl_remove_note), stringResource(R.string.menu_delete), onDismiss) { off.remove(item.id); onChanged() }; return }
    if (tracks) { TracksSheet(item, onDismiss = onDismiss, onChanged = onChanged); return }
    val rows = menuItems(app, nav, server, item, onChanged, onTracks = { tracks = true }, onDelete = { delete = true })
    Sheet(onDismiss) {
        Row(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(112.dp, 63.dp).clip(RoundedCornerShape(9.dp))) {
                ServerImage(item.wide(), 300, 169, Modifier.fillMaxSize())
                Watched(item.progress)
            }
            Column(Modifier.weight(1f)) {
                Txt(cardTitle(item), 18f, 700, lines = 2, line = 1.2f, content = true, modifier = Modifier.fillMaxWidth())
                val sub = listOfNotNull(underText(item), leftText(item)).joinToString(" · ")
                if (sub.isNotEmpty()) Txt(sub, 14f, color = P.Dim, lines = 1, modifier = Modifier.fillMaxWidth())
            }
        }
        SheetLine()
        if (delete) {
            Txt(stringResource(R.string.delete_confirm, item.title), 15f, color = P.Body, line = 1.5f,
                modifier = Modifier.padding(horizontal = 22.dp, vertical = 10.dp))
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MainBtn(stringResource(R.string.cancel), { delete = false }, Modifier.weight(1f), second = true)
                MainBtn(stringResource(R.string.menu_delete), {
                    onDismiss()
                    scope.launch {
                        val gone = runCatching { server.delete(item.id) }.isSuccess
                        if (gone && nav.current == Screen.Detail(item.id)) nav.pop() else onChanged()
                    }
                }, Modifier.weight(1f), danger = true)
            }
        } else Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            PhoneRows(item, season, { part = it; phone = "keep" }, { phone = "remove" }, onDismiss)
            rows.forEach { r ->
                if (r.danger) SheetLine()
                SheetRow(iconOf(r.label), stringResource(r.label), {
                    scope.launch { runCatching { r.run() } }
                    if (r.label != R.string.menu_delete && r.label != R.string.playback_settings) onDismiss()
                }, danger = r.danger)
                if (onInfo != null && r.label == R.string.menu_refresh) SheetRow(Lu.Info, stringResource(R.string.m_file_info), { onDismiss(); onInfo() })
            }
            if (onInfo != null && rows.none { it.label == R.string.menu_refresh })
                SheetRow(Lu.Info, stringResource(R.string.m_file_info), { onDismiss(); onInfo() })
        }
    }
}

/** The file and its streams. */
@Composable
fun FileSheet(m: Item, onDismiss: () -> Unit) = Sheet(onDismiss) {
    val v = m.version
    SheetTitle(m.title, content = true)
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 22.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        v?.file?.let { Txt(it, 13.5f, color = P.Body, ltr = true, modifier = Modifier.fillMaxWidth()) }
        listOfNotNull(v?.container?.uppercase(), v?.sizeBytes?.let { "%.2f GB".format(it / 1e9) },
            v?.bitrate?.let { "%.1f Mb/s".format(it / 1000f) }).joinToString(" · ").takeIf { it.isNotEmpty() }
            ?.let { Txt(it, 13.5f, color = P.Dim, ltr = true, modifier = Modifier.fillMaxWidth()) }
        val tracks = listOfNotNull(v?.video?.let { Lu.Film to it }) + v?.audio.orEmpty().map { Lu.Audio to it } + v?.subtitles.orEmpty().map { Lu.Captions to it }
        tracks.forEach { (icon, t) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Ico(icon, 18.dp, P.Dim)
                Txt(streamLabel(t), 14.5f, content = true, modifier = Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** An entry of the personal list that the server doesn't have: what it is, and off the list. */
@Composable
fun NotHereSheet(m: Item, onDismiss: () -> Unit, onRemoved: () -> Unit) {
    val app = LocalContextApp()
    val scope = LocalContextScope.current
    Sheet(onDismiss) {
        Row(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            ServerImage(m.posterPath, 300, 450, Modifier.size(92.dp, 138.dp).clip(RoundedCornerShape(10.dp)))
            Column(Modifier.weight(1f)) {
                Txt(m.title, 18f, 700, content = true, modifier = Modifier.fillMaxWidth())
                Txt(listOfNotNull(m.year?.toString(), stringResource(R.string.not_in_library)).joinToString(" · "), 14f, color = P.Dim)
                Txt(m.summary.orEmpty(), 14f, color = P.Body, lines = 5, content = true, modifier = Modifier.padding(top = 6.dp).fillMaxWidth())
            }
        }
        SheetLine()
        val remove = listRes(app.server, R.string.watchlist_remove)
        SheetRow(Lu.BookmarkOn, stringResource(remove), {
            onDismiss()
            scope.launch { runCatching { app.watchlist.setByKey(m.id, false) }; onRemoved() }
        })
    }
}
