@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package app.bingepilot.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import android.content.Intent
import app.bingepilot.AppContainer
import app.bingepilot.BingePilotApp
import app.bingepilot.R
import app.bingepilot.RNames
import app.bingepilot.core.*
import app.bingepilot.ui.ModelDialog
import app.bingepilot.ui.Nav
import app.bingepilot.ui.Screen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/** The TV app's screens with the keyboard and the mouse, against a made-up server; drawn off screen. */
class BrowseTest {
    private val dir = Files.createTempDirectory("bp-browse-test").toFile()
    @After fun clean() { dir.deleteRecursively() }

    private inner class Server : MediaServer {
        val calls = CopyOnWriteArrayList<String>()
        val movies = ('A'..'Z').flatMap { c -> (1..6).map { Item("$c$it", ItemType.Movie, "$c movie $it", year = 2000 + it, libraryId = "1", libraryTitle = "Movies") } }.toMutableList()
        override val id = "s"; override val name = "Test"; override val kind = ServerKind.Plex
        override val features = Features(delete = true, refresh = true)
        override val personalList: PersonalList? = null
        override suspend fun libraries() = listOf(Library("1", "Movies", LibraryType.Movies), Library("2", "Shows", LibraryType.Shows))
        private fun filtered(f: Filter) = when (f) { Filter.Unwatched -> movies.filter { !it.isWatched }; else -> movies.toList() }
        override suspend fun browse(library: Library, start: Int, size: Int, sort: SortBy, filter: Filter): Page<Item> {
            calls += "browse $start $sort $filter"
            val all = filtered(filter).let { if (sort == SortBy.Year) it.sortedByDescending { m -> m.year } else it }
            return Page(all.drop(start).take(size), all.size)
        }
        override suspend fun letters(library: Library, filter: Filter) = filtered(filter).groupBy { it.title.take(1) }.map { it.key to it.value.size }
        override suspend fun genres(library: Library) = listOf(Tag("9", "Comedy"))
        override suspend fun continueWatching(limit: Int) = listOf(movies[0], movies[1])
        override suspend fun recentlyAdded(library: Library, limit: Int) = if (library.id == "1") movies.takeLast(5) else emptyList()
        override suspend fun item(id: String) = movies.firstOrNull { it.id == id }
        override suspend fun children(id: String) = emptyList<Item>()
        override suspend fun episodes(showId: String) = emptyList<Item>()
        override suspend fun search(query: String, limit: Int) = SearchResults(movies = movies.filter { query in it.title }.take(limit))
        override suspend fun setWatched(id: String, watched: Boolean) {
            calls += "watched $id $watched"
            movies.replaceAll { if (it.id == id) it.copy(playCount = if (watched) 1 else 0) else it }
        }
        override suspend fun refresh(id: String) { calls += "refresh $id" }
        override suspend fun delete(id: String) { calls += "delete $id"; movies.removeAll { it.id == id } }
        override suspend fun rememberAudio(version: MediaVersion, track: Track) {}
        override suspend fun rememberSubtitle(version: MediaVersion, track: Track?) {}
        override fun imageUrl(ref: String?, width: Int, height: Int, blur: Int): String? = null
        override fun themeUrl(item: Item): String? = null
        override suspend fun stream(item: Item, request: StreamRequest) = error("not played here")
        override suspend fun stopStream(session: String) {}
        override suspend fun report(item: Item, state: PlayState, positionMs: Long, durationMs: Long) {}
    }

    private var full by androidx.compose.runtime.mutableStateOf(false)

    private fun screen(start: Screen, lang: String = "en", server: Server = Server(), test: ComposeUiTest.(Server, Nav, BingePilotApp) -> Unit) =
        runDesktopComposeUiTest(1600, 900) {
            seedModels(File(dir, "config/opus"))
            val app = BingePilotApp(Config(File(dir, "config")))
            AppContainer::class.java.getDeclaredField("server").apply { isAccessible = true }.set(app.container, server)
            app.container.prefs.run { language = lang; serverId = "s"; serverName = "Test" }
            // The repo's cards, not read again: the list on GitHub may be another by now
            val library = app.container.translator.opus.let { o -> o.javaClass.getDeclaredField("library").apply { isAccessible = true }.get(o) }
            library.javaClass.getDeclaredField("readAt").apply { isAccessible = true }.setLong(library, System.currentTimeMillis())
            val main = MainActivity().also { it.launch(app, Intent(app, MainActivity::class.java)); it.applyPrefs() }
            lateinit var nav: Nav
            setContent { main.Content(full, { full = !full }, start) { nav = it } }
            test(server, nav, app)
        }

    private fun ComposeUiTest.press(k: Key) {
        onAllNodes(isRoot()).onLast().performKeyInput { pressKey(k) }; waitForIdle()
    }
    private fun ComposeUiTest.see(text: String) = waitUntil("no \"$text\"", 5000) { onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun ComposeUiTest.click(text: String) { onAllNodesWithText(text).onLast().performClick(); waitForIdle() }
    private fun ComposeUiTest.waitForFocus() = waitUntil("nothing has the keys", 5000) { onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
    /** From the header down to the first title. */
    private fun ComposeUiTest.firstCard() { waitForFocus(); press(Key.DirectionDown); press(Key.DirectionDown); mainClock.advanceTimeBy(300); waitForIdle() }
    /** build/shots/<name>.png, to look at; with a dialog open, the dialog alone. */
    private fun ComposeUiTest.shot(name: String) {
        mainClock.advanceTimeBy(400); waitForIdle()
        val f = File("build/shots/$name.png").apply { parentFile.mkdirs() }
        javax.imageio.ImageIO.write(onAllNodes(isRoot()).onLast().captureToImage().toAwtImage(), "png", f)
    }

    private val library = Screen.Library(Library("1", "Movies", LibraryType.Movies))

    @Test fun homeToLibraryAndBack() = screen(Screen.Home) { _, nav, _ ->
        see("Continue watching"); waitForFocus()
        shot("home")
        onNodeWithContentDescription("Full screen").performClick(); waitForIdle()
        assertTrue(full)
        onNodeWithContentDescription("Exit full screen").performClick(); waitForIdle()
        onAllNodesWithText("Movies")[0].performClick(); waitForIdle()
        assertTrue("${nav.current}", nav.current is Screen.Library)
        see("(156)"); see("A movie 1"); shot("library")
        press(Key.Escape)
        assertEquals(Screen.Home, nav.current)
    }

    @Test fun anUpdateIsOffered() = screen(Screen.Home) { _, _, pilot ->
        see("Continue watching"); waitForFocus()
        try {
            runOnIdle { app.bingepilot.ui.Updates.offer = app.bingepilot.data.Updater.Release("9.0.0", 9_000_000, "http://127.0.0.1:1/none", 1, "00") }
            see("9.0.0"); shot("update")
            click("Update"); see("The update failed")
            click("Later")
            waitUntil(timeoutMillis = 5000) { onAllNodesWithText("9.0.0", substring = true).fetchSemanticsNodes().isEmpty() }
            assertEquals(9_000_000, pilot.container.prefs.updateSkipped)
        } finally { app.bingepilot.ui.Updates.offer = null }
    }

    @Test fun arrowsMoveAndEnterOpens() = screen(Screen.Home) { _, nav, _ ->
        see("Continue watching"); waitForFocus(); mainClock.advanceTimeBy(500); waitForIdle()
        press(Key.DirectionRight); press(Key.Enter)
        waitUntil("${nav.current}", 5000) { nav.current == Screen.Detail("A2") }
        shot("detail")
    }

    @Test fun menuMarksWatched() = screen(library) { server, _, _ ->
        see("A movie 1"); firstCard()
        onNode(isFocused()).performMouseInput { rightClick() }
        see("Mark as watched"); shot("menu")
        click("Mark as watched")
        waitUntil(timeoutMillis = 5000) { server.calls.any { it.startsWith("watched") && it.endsWith("true") } }
    }

    @Test fun deleteAsksFirst() = screen(library) { server, _, _ ->
        see("A movie 1"); firstCard()
        press(Key.M)
        see("Delete"); click(Strings.get(R.string.menu_delete))
        see("Cancel"); assertTrue(server.calls.none { it.startsWith("delete") })
        click("Cancel"); assertTrue(server.calls.none { it.startsWith("delete") })
        press(Key.Escape)
    }

    @Test fun searchKeepsBackspaceForTheText() = screen(Screen.Search) { _, nav, _ ->
        onNode(hasSetTextAction()).performTextInput("Q moviex"); waitForIdle()
        onNode(hasSetTextAction()).performKeyInput { pressKey(Key.Backspace) }
        assertEquals(Screen.Search, nav.current)
        see("Q movie 3"); shot("search")
        press(Key.DirectionDown); press(Key.Enter)
        waitUntil("${nav.current}", 5000) { nav.current is Screen.Detail }
    }

    /** Every group of the TV's settings, its panel of choices, and a choice that is kept. */
    @Test fun allSettings() = screen(Screen.Settings) { _, nav, app ->
        waitForFocus()
        for ((i, id) in listOf(R.string.settings_general, R.string.settings_player, R.string.subtitles,
            R.string.choose_libraries, R.string.settings_connections, R.string.diagnostics, R.string.about).withIndex()) {
            click(Strings.get(id)); shot("settings-$i")
        }
        see(Strings.get(R.string.about_opus)) // the credit the models' license asks for
        see("Loki, Loki Classic © 2026 natilab") // and our own, by the names in their cards
        click(Strings.get(R.string.subtitles))
        click(Strings.get(R.string.sub_color)); shot("settings-panel")
        click(Strings.get(R.string.color_yellow))
        assertEquals("Yellow", app.container.prefs.subColor)
        press(Key.Escape)
        assertEquals("the first screen stays", Screen.Settings, nav.current)
    }

    /** Another language draws everything again, right to left. */
    @Test fun hebrew() = screen(Screen.Home, "iw") { _, _, _ ->
        see(Strings.get(R.string.continue_watching)); waitForFocus(); shot("home-he")
    }
    @Test fun hebrewSettings() = screen(Screen.Settings, "iw") { _, _, _ -> waitForFocus(); click(Strings.get(R.string.settings_player)); shot("settings-playback-he")
        click(Strings.get(R.string.subtitles)); shot("settings-he")
        click(Strings.get(R.string.about)); see(Strings.get(R.string.about_opus)); shot("settings-about-he") }

    /** Beta versions only for who asks for them. */
    @Test fun updateChannel() = screen(Screen.Settings, "iw") { _, _, app ->
        waitForFocus(); click(Strings.get(R.string.diagnostics)); assertEquals(false, app.container.prefs.betaUpdates)
        click(Strings.get(R.string.update_check)); see(Strings.get(R.string.update_none))
        onAllNodes(hasScrollToNodeAction()).onLast().performScrollToNode(hasText(Strings.get(R.string.update_beta_note))); waitForIdle(); shot("settings-beta-he")
        fun pill(value: Int) = "${Strings.get(R.string.update_channel)}: ${Strings.get(value)} ›"
        click(pill(R.string.update_stable)); shot("settings-channel-he"); click(Strings.get(R.string.update_beta))
        see(pill(R.string.update_beta)); assertEquals(true, app.container.prefs.betaUpdates)
        assertTrue("the answer was for the other choice", onAllNodesWithText(Strings.get(R.string.update_none)).fetchSemanticsNodes().isEmpty())
    }

    /** The developer tools: asked for by presses on the version, and only for a device in the list. */
    @Test fun developerTools() = screen(Screen.Settings, "iw") { _, _, app ->
        val dev = app.container.devTools; val prefs = app.container.prefs
        fun String.isThere() = onAllNodesWithText(this, substring = true).fetchSemanticsNodes().isNotEmpty()
        val tools = Strings.get(R.string.dev_tools); val ask = Strings.get(R.string.dev_ask)
        var asked = 0; var listed: Boolean? = false
        dev.ask = { asked++; assertEquals(dev.code, Testers.shown(it)); listed ?: throw java.io.IOException("offline") }
        fun opened() { kotlinx.coroutines.runBlocking { dev.recheck(1) }; waitForIdle() }
        opened(); assertEquals("nobody else asks", 0, asked)
        waitForFocus(); click(Strings.get(R.string.about))
        val version = Strings.get(R.string.version).substringBefore("%")
        val press = { n: Int -> repeat(n) { onAllNodes(hasText(version, substring = true) and hasClickAction()).onLast().performClick(); waitForIdle() } }
        press(6); assertTrue("not before the seventh", !ask.isThere())
        press(1); see(ask); shot("dev-ask-he"); assertEquals("not before the yes", 0, asked)
        click(Strings.get(R.string.cancel)); assertTrue(!ask.isThere() && asked == 0)
        press(7); click(Strings.get(R.string.dev_yes)); see(Strings.get(R.string.dev_not_listed)); see(dev.code); shot("dev-not-listed-he")
        assertEquals(1, asked); click(Strings.get(R.string.close)); assertTrue(!tools.isThere() && !dev.isOpen.value)
        listed = null; press(7); click(Strings.get(R.string.dev_yes)); see(Strings.get(R.string.dev_check_failed)); shot("dev-failed-he")
        // Added to the list
        listed = true; click(Strings.get(R.string.dev_yes)); see(Strings.get(R.string.dev_opened)); click(Strings.get(R.string.close))
        onAllNodesWithText(tools).onFirst().performClick(); waitForIdle(); shot("dev-tools-he")
        assertEquals(false, app.container.translator.paint())
        click(Strings.get(R.string.dev_paint)); click(Strings.get(R.string.on)); mainClock.advanceTimeBy(300); waitForIdle(); shot("dev-tools-on-he")
        assertEquals(true, app.container.translator.paint())
        // Each time the app is opened: one that is still there stays, offline too; out of the list they go, and the switch with them
        asked = 0; opened(); assertEquals(1, asked); assertTrue(dev.paintTags)
        listed = null; opened(); assertEquals("a TV that just woke: more than one try", 4, asked); assertTrue(dev.paintTags)
        listed = false; opened()
        assertTrue(!dev.isOpen.value && !dev.paintTags && !prefs.devPaintTags); assertTrue("its group is gone", !tools.isThere()); see(Strings.get(R.string.about_opus))
        assertTrue("a code of its own, not the server's", dev.code.replace("-", "") !in prefs.clientId.uppercase())
    }

    /** What doesn't fit is scrolled with the arrows first; the download is at its end. */
    @Test fun aLongModelTextIsReadFirst() = runDesktopComposeUiTest(1600, 900) {
        val app = BingePilotApp(Config(File(dir, "config")))
        val main = MainActivity().also { it.launch(app, Intent(app, MainActivity::class.java)) }
        val card = ModelCard("he9", "he", 9, "Long", 1, "opus-mt-9", false, false, emptyMap(), emptyMap(),
            about = mapOf("en" to "One more word. ".repeat(39)), credits = mapOf("en" to (1..8).joinToString("\n") { "Part $it: who made it" }))
        var got = 0
        setContent { TvFrame(main) { ModelDialog(card, "Long", listOf("9 MB"), "en", false, { got++ }) {} } }
        waitForFocus(); press(Key.Enter); assertEquals("reading", 0, got); shot("model-window-long")
        press(Key.DirectionDown); press(Key.Enter); assertEquals("not at the end yet", 0, got)
        repeat(8) { press(Key.DirectionDown); mainClock.advanceTimeBy(500); waitForIdle() }
        shot("model-window-long-end"); press(Key.Enter); assertEquals(1, got)
    }

    /** One that is here opens on Close: OK twice doesn't delete it. */
    @Test fun aModelThatIsHereIsNotDeletedByASecondPress() = runDesktopComposeUiTest(1600, 900) {
        val app = BingePilotApp(Config(File(dir, "config")))
        val main = MainActivity().also { it.launch(app, Intent(app, MainActivity::class.java)) }
        val card = ModelCard("he9", "he", 9, "Short", 1, "opus-mt-9", false, false, emptyMap(), emptyMap(), about = mapOf("en" to "What it does."))
        val turned = mutableListOf<Boolean>(); var closed = 0
        setContent { TvFrame(main) { ModelDialog(card, "Short", listOf("9 MB"), "en", true, { turned += it }) { closed++ } } }
        mainClock.advanceTimeBy(500); waitForIdle(); see("OpusSubPilot Gen 9 · 9 MB")
        press(Key.Enter); assertEquals(1, closed); assertEquals(emptyList<Boolean>(), turned)
        click(Strings.get(R.string.menu_delete)); assertEquals(listOf(false), turned)
    }

    /** A model is not downloaded before its window said what it does, and who made it. */
    private fun modelWindow(lang: String, model: String, download: String, maker: String = "Helsinki-NLP") = screen(Screen.Settings, lang) { _, _, app ->
        fun untouched() = assertEquals(emptyMap<String, Int>(), app.container.translator.opus.downloading.value)
        waitForFocus(); click(Strings.get(R.string.subtitles))
        onAllNodes(hasScrollToNodeAction()).onLast().performScrollToNode(hasText(Strings.get(R.string.mt_models))); waitForIdle()
        click(Strings.get(R.string.mt_models)); see(model); shot("models-$lang")
        onAllNodesWithText(model, substring = true).onFirst().performClick(); see("OpusSubPilot Gen"); see(Strings.get(R.string.mt_model_credits)); see(maker); see(download); shot("model-window-$lang")
        onAllNodesWithText(maker, substring = true).onLast().performClick(); see(maker) // a click on the text leaves it open
        untouched(); click(Strings.get(R.string.cancel)); see(model); untouched()
    }
    @Test fun modelWindowHebrew() = modelWindow("iw", "Loki", "הורדה", maker = "opus-mt")
    @Test fun modelWindowGerman() = modelWindow("de", "Dracula", "Herunterladen")

    @Test fun everyTextOfTheTvIsHere() {
        for (l in app.bingepilot.data.Languages.all) {
            Strings.use(l.code)
            RNames.string.indices.forEach { assertTrue("${l.code} ${RNames.string[it]}", Strings.get(it).isNotBlank()) }
        }
        Strings.use("en")
        assertEquals("a'b \"c\"\nd", Strings.unescape("a\\'b   \\\"c\\\"\\nd"))
    }
}
