package app.bingepilot.mobile

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.Library
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.ProfileAvatar
import app.bingepilot.ui.Screen
import app.bingepilot.ui.ServerImage
import app.bingepilot.ui.cardTitle
import app.bingepilot.ui.screens.openItem
import app.bingepilot.visibleSections
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import app.bingepilot.ui.Spinner

private class HomeRows(val deck: List<Item>, val added: List<Pair<Library, List<Item>>>)

/** What was being watched, to go on with a press, then what is new in each library. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomePage() {
    val app = LocalContextApp()
    var reload by remember { mutableIntStateOf(0) }
    val tick = backTick()
    var pulled by remember { mutableStateOf(false) }
    val state by keptLoad("home", reload, tick) {
        try {
            val server = app.requireServer()
            val libs = app.visibleSections(server.libraries())
            val ids = libs.map { it.id }.toSet()
            coroutineScope {
                // The server's own list has every library: hidden ones out
                val deck = async { server.continueWatching().filter { it.libraryId == null || it.libraryId in ids } }
                val added = libs.map { l -> async { l to server.recentlyAdded(l) } }
                HomeRows(deck.await(), added.awaitAll().filter { it.second.isNotEmpty() })
            }
        } finally { pulled = false }
    }
    var menu by remember { mutableStateOf<Item?>(null) }
    val list = rememberLazyListState()
    val top = LocalToTop.current
    LaunchedEffect(top) { if (top > 0) list.animateScrollToItem(0) }

    val r = state
    if (r?.isFailure == true) { Problem(r.exceptionOrNull()!!, Modifier.fillMaxSize(), bar = true) { reload++ }; return }
    val rows = r?.getOrNull()
    val first = rows?.deck?.firstOrNull()
    PullToRefreshBox(pulled, { pulled = true; reload++ }, Modifier.fillMaxSize()) {
        // The first card's picture lights the top of the page, and scrolls away with it
        Box(Modifier.graphicsLayer {
            if (list.firstVisibleItemIndex > 0) alpha = 0f else translationY = -list.firstVisibleItemScrollOffset.toFloat()
        }) { Glow((first ?: rows?.added?.firstOrNull()?.second?.firstOrNull())?.wide(), 520.dp, 0.55f) }
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(top = topBar(), bottom = 24.dp)) {
            item(key = "bar") { val nav = LocalNav.current; BrandBar { nav.push(Screen.Settings) } }
            if (rows == null) item(key = "wait") { Box(Modifier.fillParentMaxHeight(0.7f).fillMaxWidth(), contentAlignment = Alignment.Center) { Spinner() } }
            if (first != null) {
                item(key = "deck") {
                    Spacer(Modifier.height(10.dp))
                    RowHead(stringResource(R.string.continue_watching))
                    Spacer(Modifier.height(4.dp))
                    GoOnCard(first) { menu = first }
                    val rest = rows.deck.drop(1)
                    if (rest.isNotEmpty()) {
                        val nav = LocalNav.current
                        Spacer(Modifier.height(14.dp))
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(rest, key = { it.id }) { m -> Thumb(m, { openItem(nav, m) }, { menu = m }) }
                        }
                    }
                }
            }
            rows?.added?.let { added -> items(added, key = { it.first.id }) { (lib, new) ->
                val nav = LocalNav.current
                Spacer(Modifier.height(if (first == null && lib == added.first().first) 10.dp else 18.dp))
                RowHead(stringResource(R.string.recently_added_in, lib.title), onAll = { nav.push(Screen.Library(lib)) })
                Spacer(Modifier.height(4.dp))
                Posters(new, { menu = it })
            } }
        }
    }
    menu?.let { ItemSheet(it, { menu = null }) { reload++ } }
}

/** The app's icon, as the launcher shows it. */
@Composable
fun Mark(size: Dp, corner: Dp, modifier: Modifier = Modifier) = Box(modifier.size(size).clip(RoundedCornerShape(corner)).background(Color(0xFF22242A))) {
    // The picture leaves room for any launcher's shape, and sits right of the middle to look centered in a circle
    Image(painterResource(R.drawable.ic_launcher_fg), null, Modifier.fillMaxSize().graphicsLayer { scaleX = 1.5f; scaleY = 1.5f; translationX = this.size.width * -0.088f })
}

/** The app's mark, and who is watching. */
@Composable
fun BrandBar(modifier: Modifier = Modifier, onFace: () -> Unit) {
    val app = LocalContextApp()
    Row(modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Mark(36.dp, 10.dp)
        Txt(stringResource(R.string.app_name), 20f, 700, modifier = Modifier.padding(horizontal = 10.dp).weight(1f), ltr = true, lines = 1)
        var profile by remember { mutableStateOf(app.prefs.profileName?.let { it to app.prefs.profileThumb }) }
        LaunchedEffect(Unit) { if (profile == null) profile = app.ensureProfile() }
        val name = profile?.first ?: app.prefs.serverName ?: return@Row
        Box(Modifier.size(44.dp).tap(CircleShape, onClick = onFace), contentAlignment = Alignment.Center) {
            ProfileAvatar(name, profile?.second, Modifier.size(38.dp), 16.sp, px = 128)
        }
    }
}

/** The last thing watched, big: the button plays on, the card opens its page. */
@Composable
private fun GoOnCard(m: Item, onLong: () -> Unit) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(196.dp).tap(RoundedCornerShape(18.dp), onLong) { openItem(nav, m) }) {
        ServerImage(m.wide(), 960, 540, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color(0xE008090C))))
        Row(Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Txt(cardTitle(m), 24f, 800, lines = 2, line = 1.1f, content = true, modifier = Modifier.fillMaxWidth())
                val sub = listOfNotNull(if (m.type == ItemType.Episode) episodeText(m) else null, leftText(m)).joinToString(" · ")
                if (sub.isNotEmpty()) Txt(sub, 14f, color = P.Body, lines = 1, modifier = Modifier.padding(top = 5.dp))
            }
            IconBtn(Lu.Play, stringResource(R.string.play), { playItem(ctx, m) }, size = 56.dp, iconSize = 25.dp, tint = P.OnAccent, back = P.Accent)
        }
        Watched(m.progress, 5.dp)
    }
}
