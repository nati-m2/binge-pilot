package app.bingepilot.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.SubMatch
import app.bingepilot.core.SubtitleResult
import app.bingepilot.core.Track
import app.bingepilot.data.SubLangs
import app.bingepilot.ui.Spinner
import app.bingepilot.ui.streamLabel
import kotlinx.coroutines.launch

/** Which audio and subtitles it starts with, remembered on the server. */
@Composable
fun TracksSheet(item: Item, audio: Boolean = true, subs: Boolean = true, onDismiss: () -> Unit, onChanged: () -> Unit) {
    val app = LocalContextApp()
    val server = app.requireServer()
    val scope = LocalContextScope.current
    var search by remember { mutableStateOf(false) }
    // Lists come without streams
    val full by produceState(item.takeIf { it.version?.tracks?.isNotEmpty() == true }) {
        if (value == null) value = runCatching { server.item(item.id) }.getOrNull() ?: item
    }
    val part = full?.version
    if (search) { SubSearchSheet(full ?: item, onDismiss) { onDismiss(); onChanged() }; return }
    Sheet(onDismiss) {
        if (full == null) Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) { Spinner() }
        else LazyColumn(Modifier.weight(1f, fill = false)) {
            if (audio) {
                item { SheetTitle(stringResource(R.string.audio)) }
                val on = part?.audio.orEmpty().let { a -> a.firstOrNull { it.selected } ?: a.firstOrNull() }
                items(part?.audio.orEmpty(), key = { "a" + it.id }) { t ->
                    SheetRow(null, streamLabel(t), {
                        scope.launch { runCatching { server.rememberAudio(part!!, t) }; onChanged() }
                        onDismiss()
                    }, on = t.id == on?.id, content = true)
                }
            }
            if (audio && subs) item { SheetLine(); Spacer(Modifier.height(8.dp)) }
            if (subs) {
                item { SheetTitle(stringResource(R.string.subtitles)) }
                val on = part?.subtitles.orEmpty().firstOrNull { it.selected }
                fun pick(t: Track?) {
                    if (part != null) scope.launch { runCatching { server.rememberSubtitle(part, t) }; onChanged() }
                    onDismiss()
                }
                item { SheetRow(null, stringResource(R.string.player_subs_off), { pick(null) }, on = on == null) }
                items(part?.subtitles.orEmpty(), key = { "s" + it.id }) { t -> SheetRow(null, streamLabel(t), { pick(t) }, on = t.id == on?.id, content = true) }
                if (server.features.subtitleSearch) item { SheetLine(); SheetRow(Lu.Search, stringResource(R.string.search_subs), { search = true }) }
            }
        }
    }
}

/** Subtitles to download, a language at a time, the likeliest first. The one picked is saved by the server and selected. */
@Composable
fun SubSearchSheet(item: Item, onDismiss: () -> Unit, onDone: () -> Unit) {
    val app = LocalContextApp()
    val server = app.requireServer()
    val scope = rememberCoroutineScope()
    var lang by remember { mutableStateOf(app.prefs.subLang) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val results by produceState<List<SubtitleResult>?>(null, lang) {
        value = null
        value = runCatching { server.searchSubtitles(item, lang) }.getOrDefault(emptyList())
    }
    Sheet({ if (!busy) onDismiss() }) {
        SheetTitle(stringResource(R.string.search_subs).trimEnd('…'))
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(app.prefs.subLangs, key = { it }) { c -> Pill(SubLangs.name(c), { if (!busy) { lang = c; failed = false } }, selected = c == lang, content = true) }
        }
        val list = results
        val shown = remember(list) { list?.let { SubMatch.arrange(item, it, app.prefs.otherSubs) }.orEmpty() }
        Txt(when {
            busy -> stringResource(R.string.sub_downloading)
            list == null -> stringResource(R.string.sub_searching)
            failed -> stringResource(R.string.sub_failed)
            shown.isEmpty() -> stringResource(if (item.type == ItemType.Movie) R.string.sub_none_movie else R.string.sub_none_found)
            else -> stringResource(R.string.sub_results_hint)
        }, 13.5f, color = if (failed) P.Bad else P.Dim, modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp))
        if (busy || list == null) Box(Modifier.fillMaxWidth().height(140.dp), contentAlignment = Alignment.Center) { Spinner() }
        else LazyColumn(Modifier.weight(1f, fill = false)) {
            items(shown, key = { it.first.id }) { (r, other) ->
                Column(Modifier.fillMaxWidth().tap {
                    busy = true; failed = false
                    scope.launch {
                        val t = runCatching { server.downloadSubtitle(item, r) }.getOrNull()
                        busy = false
                        if (t != null) onDone() else failed = true
                    }
                }.graphicsLayer { alpha = if (other) 0.5f else 1f }.padding(horizontal = 22.dp, vertical = 9.dp)) {
                    Txt(r.name, 14.5f, 500, lines = 2, ltr = true, modifier = Modifier.fillMaxWidth())
                    Txt(listOfNotNull(r.provider, if (r.hearingImpaired) "SDH" else null, "★ ${r.score}",
                        if (other) stringResource(R.string.sub_other_title) else null).joinToString(" · "), 12.5f, color = P.Dim, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}
