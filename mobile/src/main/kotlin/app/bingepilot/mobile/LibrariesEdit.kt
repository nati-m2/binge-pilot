package app.bingepilot.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.LibraryType
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.Screen
import app.bingepilot.ui.screens.LibraryEdit
import app.bingepilot.ui.screens.rememberLibraryEdit
import app.bingepilot.ui.screens.save

/** Which libraries show, and their order: a switch, and a grip to drag by. */
@Composable
fun LibraryRows(ed: LibraryEdit, onChange: () -> Unit) {
    val buzz = LocalHapticFeedback.current
    var held by remember { mutableStateOf<String?>(null) }
    var shift by remember { mutableFloatStateOf(0f) }
    val step = with(LocalDensity.current) { 63.dp.toPx() }
    Group {
        ed.order.forEach { d ->
            key(d.id) {
                val on = d.id in ed.chosen
                Row(Modifier.zIndex(if (held == d.id) 1f else 0f).graphicsLayer { if (held == d.id) { translationY = shift; shadowElevation = 12f } }
                    .fillMaxWidth().height(62.dp).background(if (held == d.id) P.Hi else P.Surface).tap { ed.toggle(d.id); onChange() }.padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Ico(when (d.type) { LibraryType.Movies -> Lu.Film; LibraryType.Shows -> Lu.Tv; LibraryType.PersonalList -> Lu.Bookmark }, 22.dp, if (on) P.Accent else P.Dim)
                    Txt(d.title, 16.5f, 500, if (on) P.Text else P.Dim, lines = 1, content = true, modifier = Modifier.padding(horizontal = 16.dp).weight(1f))
                    Toggle(on)
                    Box(Modifier.size(52.dp).pointerInput(d.id) {
                        detectDragGestures(onDragStart = { held = d.id; shift = 0f; buzz.performHapticFeedback(HapticFeedbackType.LongPress) },
                            onDragEnd = { held = null; onChange() }, onDragCancel = { held = null; onChange() }) { c, move ->
                            c.consume(); shift += move.y
                            val i = ed.order.indexOfFirst { it.id == d.id }
                            val j = if (shift > step / 2) i + 1 else if (shift < -step / 2) i - 1 else i
                            if (j != i && j in ed.order.indices) { ed.order.add(j, ed.order.removeAt(i)); shift += (i - j) * step }
                        }
                    }, contentAlignment = Alignment.Center) { Ico(Lu.Grip, 22.dp, P.Dim, desc = stringResource(R.string.m_reorder)) }
                }
            }
        }
    }
}

@Composable
fun LibraryNote(ed: LibraryEdit) = Txt(stringResource(if (ed.refused) R.string.libraries_pick_one else R.string.libraries_hint), 14f,
    color = if (ed.refused) P.Bad else P.Dim, line = 1.5f, modifier = Modifier.fillMaxWidth())

/** After a new connection: what this profile sees. */
@Composable
fun ChooseLibrariesPage(firstRun: Boolean) {
    val app = LocalContextApp()
    val nav = LocalNav.current
    var reload by remember { mutableIntStateOf(0) }
    val ed = rememberLibraryEdit(reload)
    val r = ed.result
    if (r?.isFailure == true) { Problem(r.exceptionOrNull()!!, Modifier.fillMaxSize()) { reload++ }; return }
    if (r == null) { Waiting(); return }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = topBar() + 36.dp, start = 16.dp, end = 16.dp, bottom = dockSpace())) {
            Txt(stringResource(R.string.libraries_title), 28f, 800, line = 1.2f, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            LibraryNote(ed)
            Spacer(Modifier.height(20.dp))
            LibraryRows(ed) {}
        }
        Dock { MainBtn(stringResource(if (firstRun) R.string.libraries_continue else R.string.save), { app.save(ed); nav.replaceAll(Screen.Home) }, Modifier.weight(1f)) }
    }
}

/** Rows on one card, a hairline between them. */
@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color(0xFF2C2F34)), verticalArrangement = Arrangement.spacedBy(1.dp), content = content)
