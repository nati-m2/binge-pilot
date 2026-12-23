package app.bingepilot.mobile

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.bingepilot.LocalContextApp
import app.bingepilot.R
import app.bingepilot.core.Library
import app.bingepilot.core.LibraryType
import app.bingepilot.libraryScope
import app.bingepilot.ui.Downloads as OnPhone
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.LocalServer
import app.bingepilot.ui.Nav
import app.bingepilot.ui.Screen
import app.bingepilot.ui.listRes
import app.bingepilot.ui.signingIn

/** What a page holds while it is on the back stack: its lists and where they were scrolled to, so Back returns to it as it was. */
class PageStore {
    private val held = HashMap<String, Any?>()
    @Suppress("UNCHECKED_CAST")
    fun <T> get(name: String, make: () -> T): T = held.getOrPut(name, make) as T
}

val LocalPage = staticCompositionLocalOf { PageStore() }

/** Held by the page ([PageStore]), not only while it is on screen. */
@Composable
fun <T> kept(name: String, make: () -> T): T {
    val page = LocalPage.current
    return remember(page, name) { page.get(name, make) }
}

/**
 * The page's data, as the TV's load(): null until the first result. A page returned to shows what it had and
 * refreshes behind it; a refresh that fails keeps what is shown.
 */
@Composable
fun <T> keptLoad(name: String, vararg keys: Any?, block: suspend () -> T): State<Result<T>?> {
    val state = kept(name) { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(name, *keys) {
        val r = try { Result.success(block()) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Throwable) { Result.failure(e) }
        if (r.isSuccess || state.value?.isSuccess != true) state.value = r
    }
    return state
}

/** Goes up each time the app comes back to this page (from the player, or another app); not when it first opens. */
@Composable
fun backTick(): Int {
    var tick by remember { mutableIntStateOf(0) }
    val opened = remember { booleanArrayOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (opened[0]) tick++ else opened[0] = true }
    return tick
}

/** The Libraries tab before a library was picked in it. */
val AnyLibrary = Library("", "", LibraryType.Movies)

private enum class Tab(val screen: Screen) { Home(Screen.Home), Libraries(Screen.Library(AnyLibrary)), Search(Screen.Search), Watchlist(Screen.Watchlist), Downloads(OnPhone) }

private fun tabOf(s: Screen) = when (s) {
    Screen.Home -> Tab.Home
    is Screen.Library -> Tab.Libraries
    Screen.Search -> Tab.Search
    Screen.Watchlist -> Tab.Watchlist
    OnPhone -> Tab.Downloads
    else -> null
}

/** Goes up when the tab on screen is pressed again: its page returns to the top. */
val LocalToTop = compositionLocalOf { 0 }

private data class Page(val key: String, val screen: Screen)

@Composable
fun PhoneShell(nav: Nav) {
    val scope = rememberCoroutineScope()
    val app = LocalContextApp()
    val stores = remember { HashMap<String, PageStore>() }
    val saver = rememberSaveableStateHolder()
    var toTop by remember { mutableIntStateOf(0) }
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }

    // Another profile or server: other pages. The tabs are kept all along, other pages while they can be gone back to
    val who = app.libraryScope().orEmpty()
    fun keyOf(i: Int, s: Screen) = if (Tab.entries.any { it.screen == s }) "$who|tab|$s" else "$who|$i|$s"
    val pages = nav.stack.mapIndexed { i, s -> Page(keyOf(i, s), s) }
    val page = pages.last()
    LaunchedEffect(pages) {
        val live = pages.map { it.key }.toSet()
        stores.keys.filter { it !in live && !it.startsWith("$who|tab|") }.forEach { stores.remove(it); saver.removeState(it) }
    }
    // A theme belongs to a show and its episodes
    LaunchedEffect(page.screen) { if (page.screen !is Screen.Show && page.screen !is Screen.Detail) app.theme.stop() }

    CompositionLocalProvider(LocalNav provides nav, LocalServer provides app.server, LocalToTop provides toTop, LocalContextScope provides scope) {
        Column(Modifier.fillMaxSize().background(P.Bg)) {
            AnimatedContent(page, Modifier.weight(1f).fillMaxWidth(), contentKey = { it.key }, label = "page",
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) }) { p ->
                CompositionLocalProvider(LocalPage provides stores.getOrPut(p.key) { PageStore() }) {
                    saver.SaveableStateProvider(p.key) { Box(Modifier.fillMaxSize()) { PageOf(p.screen) } }
                }
            }
            tabOf(page.screen)?.let { on ->
                BottomTabs(on) { t ->
                    when {
                        t.screen == page.screen -> toTop++
                        t == Tab.Home -> nav.replaceAll(Screen.Home)
                        else -> { nav.replaceAll(Screen.Home); nav.push(t.screen) }
                    }
                }
            }
        }
        if (!page.screen.signingIn && app.server != null) PhoneUpdates()
    }
}

@Composable
private fun PageOf(s: Screen) = when (s) {
    is Screen.Welcome -> WelcomePage(s.firstRun)
    Screen.Login -> PlexPage()
    Screen.Servers -> ServersPage()
    Screen.Jellyfin -> JellyfinPage()
    is Screen.Profiles -> ProfilesPage(s.fromMenu)
    is Screen.Libraries -> ChooseLibrariesPage(s.firstRun)
    Screen.Home -> HomePage()
    is Screen.Library -> LibraryPage(s.section)
    Screen.Search -> SearchPage()
    Screen.Watchlist -> WatchlistPage()
    is Screen.Show -> ShowPage(s.id)
    is Screen.Detail -> TitlePage(s.id)
    is Screen.Person -> PersonPage(s)
    Screen.Settings -> SettingsPage()
    OnPhone -> DownloadsPage()
}

@Composable
private fun BottomTabs(on: Tab, onPick: (Tab) -> Unit) {
    val app = LocalContextApp()
    val hasList = app.server?.personalList != null
    Column(Modifier.background(P.Bg)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(P.Line))
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp).height(61.dp)) {
            Tab.entries.filter { it != Tab.Watchlist || hasList }.forEach { t ->
                val (icon, label) = when (t) {
                    Tab.Home -> Lu.Home to R.string.home
                    Tab.Libraries -> Lu.Library to R.string.choose_libraries
                    Tab.Search -> Lu.Search to R.string.m_search
                    Tab.Watchlist -> Lu.Bookmark to listRes(app.server, R.string.watchlist)
                    Tab.Downloads -> Lu.Download to R.string.m_tab_downloads
                }
                Column(Modifier.weight(1f).fillMaxHeight().tap(androidx.compose.foundation.shape.RoundedCornerShape(14.dp), role = Role.Tab) { onPick(t) }.padding(top = 9.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Ico(icon, 24.dp, if (t == on) P.Accent else P.Dim)
                    // Long names on a narrow phone get smaller, not cut
                    BasicText(stringResource(label), style = type(12f, if (t == on) 600 else 500, if (t == on) P.Text else P.Dim, 1.2f), maxLines = 1, softWrap = false,
                        autoSize = TextAutoSize.StepBased(8.5.sp, 12.sp, 0.5.sp))
                }
            }
        }
        Spacer(Modifier.height(bottomBar()))
    }
}
