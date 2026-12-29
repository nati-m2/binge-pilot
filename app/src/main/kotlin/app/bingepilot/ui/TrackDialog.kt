package app.bingepilot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.text.style.TextDirection
import app.bingepilot.core.SubtitleResult
import app.bingepilot.data.SubLangs
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import app.bingepilot.core.SubMatch
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.*
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.Track
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

fun streamLabel(s: Track) = s.displayName

/**
 * Playback settings: audio and subtitle track saved on the server,
 * so the player (and other apps of that server) start with them.
 */
@Composable
fun TrackDialog(item: Item, onDismiss: () -> Unit, onChanged: () -> Unit) {
    val app = LocalContextApp()
    val server = app.requireServer()
    val scope = rememberCoroutineScope()
    // List items come without streams: fetch the full item when needed
    var reload by remember { mutableIntStateOf(0) }
    var search by remember { mutableStateOf(false) }
    val full by produceState(item.takeIf { it.version?.tracks?.isNotEmpty() == true }, reload) {
        if (value == null || reload > 0) value = runCatching { server.item(item.id) }.getOrNull() ?: value ?: item
    }
    val part = full?.version
    var audioSel by remember(part) { mutableStateOf(part?.audio?.firstOrNull { it.selected }?.id) }
    var subSel by remember(part) { mutableStateOf(part?.subtitles?.firstOrNull { it.selected }?.id ?: OFF) }

    Dialog(onDismissRequest = onDismiss) {
        val first = remember { FocusRequester() }
        LazyColumn(
            Modifier.width(420.dp).heightIn(max = 480.dp).background(Pal.Surface, RoundedCornerShape(10.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item { Text(stringResource(R.string.playback_settings), style = Type.H2, modifier = Modifier.padding(bottom = 6.dp)) }
            if (part == null) return@LazyColumn
            item { Label(stringResource(R.string.audio)) }
            part.audio.forEachIndexed { i, s ->
                item(key = "a${s.id}") {
                    TrackRow(streamLabel(s), audioSel == s.id, if (i == 0) Modifier.focusRequester(first) else Modifier) {
                        audioSel = s.id
                        scope.launch { runCatching { server.rememberAudio(part, s) }; onChanged() }
                    }
                }
            }
            // Choosing here is remembered on the server; Plex then deletes a downloaded subtitle that was selected
            item { Label(stringResource(R.string.subtitles)) }
            item(key = "s0") {
                TrackRow(stringResource(R.string.player_subs_off), subSel == OFF) {
                    subSel = OFF
                    scope.launch { runCatching { server.rememberSubtitle(part, null) }; onChanged() }
                }
            }
            part.subtitles.forEach { s ->
                item(key = "s${s.id}") {
                    TrackRow(streamLabel(s), subSel == s.id) {
                        subSel = s.id
                        scope.launch { runCatching { server.rememberSubtitle(part, s) }; onChanged() }
                    }
                }
            }
            if (server.features.subtitleSearch) item(key = "search") {
                TrackRow(stringResource(R.string.search_subs), false) { search = true }
            }
        }
        if (search) SubtitleSearchDialog(full ?: item, onDismiss = { search = false }) { t ->
            search = false
            if (t != null) subSel = t.id
            reload++
            onChanged()
        }
        LaunchedEffect(part) { delay(50); runCatching { first.requestFocus() } }
    }
}

private const val OFF = ""

/**
 * Online subtitle search through the server: language chips, then results best first.
 * Picking one saves it next to the file (the server selects it) and returns the new track.
 */
@Composable
fun SubtitleSearchDialog(item: Item, onDismiss: () -> Unit, onDone: (Track?) -> Unit) {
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
    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        val first = remember { FocusRequester() }
        LazyColumn(
            Modifier.width(560.dp).heightIn(max = 520.dp).background(Pal.Surface, RoundedCornerShape(10.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item { Text(stringResource(R.string.search_subs).trimEnd('…'), style = Type.H2, modifier = Modifier.padding(bottom = 6.dp)) }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(app.prefs.subLangs, key = { it }) { code ->
                        Chip(SubLangs.name(code), code == lang, if (code == app.prefs.subLang) Modifier.focusRequester(first) else Modifier) {
                            if (!busy) { lang = code; failed = false }
                        }
                    }
                }
            }
            val list = results
            when {
                busy -> item { Label(stringResource(R.string.sub_downloading)) }
                list == null -> item { Label(stringResource(R.string.sub_searching)) }
                list.isEmpty() -> item { Label(stringResource(if (item.type == ItemType.Movie) R.string.sub_none_movie else R.string.sub_none_found)) }
                else -> {
                    val shown = SubMatch.arrange(item, list, app.prefs.otherSubs)
                    item { Label(when {
                        failed -> stringResource(R.string.sub_failed)
                        shown.isEmpty() -> stringResource(if (item.type == ItemType.Movie) R.string.sub_none_movie else R.string.sub_none_found)
                        else -> stringResource(R.string.sub_results_hint)
                    }) }
                    items(shown, key = { it.first.id }) { (r, other) ->
                        ResultRow(r, other) {
                            if (busy) return@ResultRow
                            busy = true; failed = false
                            scope.launch {
                                val t = runCatching { server.downloadSubtitle(item, r) }.getOrNull()
                                busy = false
                                if (t != null) onDone(t) else failed = true
                            }
                        }
                    }
                }
            }
        }
        LaunchedEffect(Unit) { delay(50); runCatching { first.requestFocus() } }
    }
}

@Composable
private fun Chip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick, modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Color(0x33FFFFFF) else Color(0x14FFFFFF),
            focusedContainerColor = Pal.Accent, contentColor = Pal.Text, focusedContentColor = Pal.Bg,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Text(text, style = ContentText.merge(Type.Body.copy(color = Color.Unspecified)),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
    }
}

@Composable
private fun ResultRow(r: SubtitleResult, other: Boolean = false, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick, modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
            // Another show's or episode's result: grey until focused
            .graphicsLayer { alpha = if (other && !focused) 0.4f else 1f },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(6.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            focusedContainerColor = Pal.Accent, contentColor = Pal.Text, focusedContentColor = Pal.Bg,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            // Release names are Latin: keep them left-to-right in RTL too
            Text(r.name, style = ContentText.merge(Type.Body.copy(color = Color.Unspecified, textDirection = TextDirection.Ltr)), maxLines = 2)
            Text(listOfNotNull(r.provider, if (r.hearingImpaired) "SDH" else null, "★ ${r.score}",
                if (other) stringResource(R.string.sub_other_title) else null).joinToString(" · "),
                style = ContentText.merge(Type.Meta.copy(color = Color.Unspecified)))
        }
    }
}

@Composable
private fun Label(text: String) =
    Text(text, style = Type.Meta, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))

@Composable
fun TrackRow(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(6.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Color(0x14FFFFFF) else Color.Transparent,
            focusedContainerColor = Pal.Accent, contentColor = Pal.Text, focusedContentColor = Pal.Bg,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = ContentText.merge(Type.Body.copy(color = Color.Unspecified)), modifier = Modifier.weight(1f))
            if (selected) Icon(Ic.Check, null, Modifier.size(14.dp))
        }
    }
}
