package app.bingepilot.mobile

import android.graphics.BitmapFactory
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.SubtitleView
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.Track
import app.bingepilot.core.TrackType
import app.bingepilot.player.ChapterMark
import app.bingepilot.player.EngineEvent
import app.bingepilot.player.EngineStats
import app.bingepilot.player.EngineTrack
import app.bingepilot.player.Media3Engine
import app.bingepilot.player.PilotRunner
import app.bingepilot.player.PlaybackEngine
import app.bingepilot.player.PanelItem
import app.bingepilot.player.PlayerController
import app.bingepilot.player.PlayerSession
import app.bingepilot.player.SubWindow
import app.bingepilot.player.VideoHost
import app.bingepilot.player.forRtl
import app.bingepilot.ui.Ic
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.LocalServer
import app.bingepilot.ui.Nav
import app.bingepilot.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** The player's screen over a still picture: how it looks and what a finger does, with nothing playing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "iw-ldrtl-w412dp-h892dp-port-xhdpi")
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerTest : Drawn() {
    private lateinit var player: PlayerController
    private val win = object : PlayerWindow {
        override val full = false
        override val small = false
        override val canShrink = true
        override var locked = false
        override var fill = false
        override var brightness = 0.5f
        override var volume = 0.5f
        val asked = mutableListOf<String>()
        override fun turn(on: Boolean) { asked += "full $on" }
        override fun shrink() { asked += "shrink" }
        override fun retry() { asked += "retry" }
    }

    private fun session() = PlayerController::class.java.getDeclaredField("session").apply { isAccessible = true }.get(player) as PlayerSession
    private fun art(name: String) = System.getProperty("bp.art")?.let { File(it, "$name.jpg") }?.takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

    private fun play(id: String, at: Long, picture: String, ratio: Float, line: String? = null, wide: Boolean = true, hints: Boolean = false, before: PlayerController.() -> Unit = {}) {
        PhoneMemo(app.context()).gesturesSeen = !hints
        rule.setContent {
            val act = androidx.activity.compose.LocalActivity.current as ComponentActivity
            val p = androidx.compose.runtime.remember {
                PlayerController(act, 0f).also { player = it }.apply {
                    val host = VideoHost(act) { 80 }
                    attach(server, host)
                    host.addView(AspectRatioFrameLayout(act).apply { setAspectRatio(ratio); addView(ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(art(picture)) }, -1, -1) },
                        android.widget.FrameLayout.LayoutParams(-1, -1, android.view.Gravity.CENTER))
                    if (line != null) host.addView(SubtitleView(act).apply { setStyle(androidx.media3.ui.CaptionStyleCompat(-1, 0, 0, androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE, 0xFF000000.toInt(), null)); setCues(listOf(Cue.Builder().setText("\u200F$line\u200F").build())); setBottomPaddingFraction(if (panelOpen(before)) 0.08f else 0.262f) }, -1, -1)
                    val m = runBlocking { server.item(id) }!!
                    session().item = m; session().part = m.version; session().engine = engine
                    ui.currentKey.value = m.id; ui.isEpisode.value = m.type == ItemType.Episode
                    ui.durationMs.value = m.durationMs!!; ui.timeMs.value = at; ui.playing.value = true; ui.buffering.value = false
                    ui.subTracks.value = listOf(1 to "עברית (SRT)", 2 to "English (SRT)"); ui.subId.value = 1
                    ui.chapterMarks.value = m.chapters.drop(1).map { it.startMs }
                    ui.chapters.value = m.chapters.mapIndexed { i, c -> ChapterMark(c.startMs, c.endMs, "קטע ${i + 1}", c.thumb) }
                    before()
                }
            }
            CompositionLocalProvider(LocalBars provides (if (wide) 0.dp to 0.dp else 40.dp to 24.dp), LocalServer provides server, LocalNav provides Nav(Screen.Home)) {
                PhoneTheme { PlayerPage(p.host(), p, win) }
            }
        }
        rule.waitForIdle()
    }
    private val engine = object : PlaybackEngine {
        val asked = mutableListOf<String>()
        override fun open(source: app.bingepilot.core.StreamSource, startMs: Long, durationMs: Long) {}
        override fun reopen(source: app.bingepilot.core.StreamSource?) { asked += "reopen" }
        override fun play() { isPlaying = true; asked += "play" }
        override fun pause() { isPlaying = false; asked += "pause" }
        override var isPlaying = true
        override var timeMs = 0L
        override val lengthMs = 0L
        override fun seek(ms: Long) { asked += "seek ${ms / 1000}" }
        override fun stop() {}
        override val audioTracks = listOf(EngineTrack(0, "English"), EngineTrack(1, "עברית"))
        override val subtitleTracks = emptyList<EngineTrack>()
        override val audioTrack = 0
        override val subtitleTrack = 1
        override fun selectAudio(id: Int) {}
        override fun selectSubtitle(id: Int) { asked += "subs $id" }
        override fun addSubtitle(url: String, select: Boolean, codec: String?, keep: Set<String>?) {}
        override fun setSubtitleDelay(ms: Long) { asked += "delay $ms" }
        override fun stats(): EngineStats? = null
        override fun release() {}
    }
    private var open = false
    private fun panelOpen(@Suppress("UNUSED_PARAMETER") b: PlayerController.() -> Unit) = open
    private fun PlayerController.host() = PlayerController::class.java.getDeclaredField("videoHost").apply { isAccessible = true }.get(this) as android.view.View

    @Test @Config(qualifiers = LAND) fun controls() { play("sintel", 340_000, "sintel-sunset", 2.35f, "סקיילס!"); rule.onNodeWithText("Sintel").assertIsDisplayed(); shot("09-player") }

    @Test @Config(qualifiers = LAND) fun scrub() {
        play("sintel", 340_000, "sintel-sunset", 2.35f) { ui.scrubMs.value = 468_000; ui.preview.value = art("sintel-748")?.asImageBitmap() }
        shot("10-player-scrub")
    }

    @Test @Config(qualifiers = LAND) fun gestures() {
        play("sintel", 340_000, "sintel-market", 2.35f, hints = true) { ui.overlay.value = false }
        shot("11-player-gestures")
        rule.onNodeWithText("הבנתי").performClick(); rule.waitForIdle()
        rule.onNodeWithText("הבנתי").assertDoesNotExist()
        assertTrue(PhoneMemo(app.context()).gesturesSeen)
    }

    @Test @Config(qualifiers = LAND) fun subtitles() {
        open = true
        play("sintel", 340_000, "sintel-tent", 2.35f, "מה מביא אותך לארץ השומרים?") {
            SubWindow::class.java.getDeclaredField("subLang").apply { isAccessible = true }.set(subWin, "pilot")
            app.prefs.subLangs = listOf("he", "en")
            ui.panel.value = "subsearch"
            fun fact(icon: androidx.compose.ui.graphics.vector.ImageVector, t: String, look: PanelItem.Look = PanelItem.Look.Good) = PanelItem.Fact(icon, look) { t }
            ui.panelItems.value = listOf(
                PanelItem.Choice("Sintel (2010).eng", false, card = true, head = "על המסך עכשיו", facts = listOf(fact(Ic.Download, "הורדה · אנגלית", PanelItem.Look.Plain),
                    fact(Ic.Clock, "סונכרנה: ⁦+0.4⁩ שנ׳"), fact(Ic.Translate, "תורגמה לעברית עם Dracula"))) {},
                PanelItem.Header("מה SubPilot ינסה, לפי הסדר. אפשר גם לבחור:"),
                PanelItem.Choice("sintel.he", false, "עברית · 82% · ✗ התזמון לא מתאים לסרט", dim = true, tag = "1") {},
                PanelItem.Choice("Sintel (2010).eng", true, "אנגלית · 96% · ✓ נבחרה לתרגום", tag = "2") {},
                PanelItem.Choice("sintel_en", false, "אנגלית · 74% · לא נוסתה", tag = "3") {})
        }
        shot("12-player-subtitles")
    }

    @Test fun upright() {
        play("e2", 66_000, "cam-105", 1.78f, wide = false) { setNext(runBlocking { server.item("e3") }) }
        shot("13-player-portrait")
        rule.onNodeWithContentDescription("מסך מלא").performClick()
        assertEquals(listOf("full true"), win.asked)
    }

    @Test @Config(qualifiers = LAND) fun episodeControls() {
        play("e2", 66_000, "cam-105", 1.78f) { setNext(runBlocking { server.item("e3") }); ui.skip.value = R.string.skip_intro; ui.skipLeft.value = 0.7f; ui.skipSecs.value = 4 }
        shot("30-episode")
        rule.onNodeWithText("פרקים").performClick(); rule.waitForIdle(); shot("31-episodes")
    }

    @Test @Config(qualifiers = LAND) fun chapters() { play("sintel", 340_000, "sintel-sunset", 2.35f); rule.onNodeWithText("קטעים").performClick(); rule.waitForIdle(); shot("32-chapters") }

    @Test @Config(qualifiers = LAND) fun panels() {
        play("sintel", 340_000, "sintel-sunset", 2.35f)
        rule.onNodeWithText("שמע").performClick(); rule.waitForIdle(); shot("33-audio")
        rule.onNodeWithContentDescription("סגירה").performClick(); rule.waitForIdle()
        rule.onNodeWithContentDescription("אפשרויות").performClick(); rule.waitForIdle(); shot("34-options")
        rule.onNodeWithText("מילוי המסך").performClick(); rule.waitForIdle()
        assertTrue(win.fill); assertNull(player.ui.panel.value)
    }

    /** A common phone, smaller than the one the player was drawn for. */
    @Test @Config(qualifiers = "iw-ldrtl-w832dp-h384dp-land-xxhdpi") fun common() {
        play("sintel", 340_000, "sintel-sunset", 2.35f, "סקיילס!"); shot("37-common")
        rule.onNodeWithContentDescription("מילוי המסך").performClick(); assertTrue(win.fill)
    }

    /** The longest texts, on a small phone. */
    @Test @Config(qualifiers = "de-w740dp-h360dp-land-xhdpi") fun german() {
        play("e2", 66_000, "cam-105", 1.78f) { setNext(runBlocking { server.item("e3") }); ui.skip.value = R.string.skip_intro; ui.skipLeft.value = 0.7f; ui.skipSecs.value = 4 }
        shot("de-player")
    }
    @Test @Config(qualifiers = "ru-w740dp-h360dp-land-xhdpi") fun russianHints() { play("sintel", 340_000, "sintel-market", 2.35f, hints = true) { ui.overlay.value = false }; shot("ru-hints") }
    @Test @Config(qualifiers = "ru-w360dp-h740dp-port-xhdpi") fun russianUpright() { play("e2", 66_000, "cam-105", 1.78f, wide = false) { setNext(runBlocking { server.item("e3") }) }; shot("ru-upright") }

    /** On its side too: what happened, another try and the way back; also beside an open panel. */
    @Test @Config(qualifiers = LAND) fun failed() {
        play("sintel", 340_000, "sintel-sunset", 2.35f) { ui.error.value = true }
        val c = app.context()
        rule.onNodeWithText(c.getString(R.string.player_error)).assertIsDisplayed(); rule.onNodeWithText(c.getString(R.string.retry)).assertIsDisplayed()
        rule.onNodeWithContentDescription(c.getString(R.string.back)).assertIsDisplayed(); shot("35-failed")
    }

    private fun engineSays(e: EngineEvent) {
        PlayerController::class.java.getDeclaredMethod("onEvent", EngineEvent::class.java).apply { isAccessible = true }.invoke(player, e)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
    }
    /** The server is looked for every two seconds. */
    private fun later(seconds: Long) { org.robolectric.shadows.ShadowLooper.idleMainLooper(seconds, java.util.concurrent.TimeUnit.SECONDS); rule.waitForIdle() }

    /** The network goes while playing: the film waits, says so, and goes on by itself; a pause meanwhile is kept. */
    @Test @Config(qualifiers = LAND) fun lostConnection() {
        play("sintel", 340_000, "sintel-sunset", 2.35f) { ui.overlay.value = false }
        val said = app.context().getString(R.string.player_offline)
        server.gone = true; engine.isPlaying = false
        engineSays(EngineEvent.Lost); later(7)
        rule.onNodeWithText(said).assertIsDisplayed(); shot("39-offline")
        assertTrue("${engine.asked}", "reopen" !in engine.asked && !player.ui.error.value)
        player.togglePause(); assertEquals("pause", engine.asked.last()); assertTrue(!player.ui.playing.value)
        player.togglePause(); assertEquals("play", engine.asked.last()); assertTrue(player.ui.playing.value)
        server.gone = false; later(3)
        assertEquals("reopen", engine.asked.last())
        engineSays(EngineEvent.Playing); rule.waitForIdle()
        rule.onNodeWithText(said).assertDoesNotExist(); assertTrue(!player.ui.buffering.value)
    }

    @Test @Config(qualifiers = "de-w360dp-h740dp-port-xhdpi") fun lostUpright() {
        play("e2", 66_000, "cam-105", 1.78f, wide = false); server.gone = true
        engineSays(EngineEvent.Lost); later(3); shot("40-offline-upright-de")
    }

    /** What the engine can't play is told at once with the server there; without it, it may be the connection after all. */
    @Test @Config(qualifiers = LAND) fun errorWithAndWithoutTheServer() {
        play("sintel", 340_000, "sintel-sunset", 2.35f)
        server.gone = true; engineSays(EngineEvent.Error); later(5)
        assertTrue(player.ui.offline.value && !player.ui.error.value)
        server.gone = false; later(3)
        assertEquals("reopen", engine.asked.last())
        engineSays(EngineEvent.Error); later(1)
        assertTrue(player.ui.error.value && !player.ui.offline.value)
    }

    /** The server is there and the file breaks off at the same place every time: that is no lost connection. */
    @Test @Config(qualifiers = LAND) fun breaksAtOnePlace() {
        play("sintel", 340_000, "sintel-sunset", 2.35f)
        repeat(5) { engineSays(EngineEvent.Lost); later(3); assertTrue("break ${it + 1}", !player.ui.error.value) }
        engineSays(EngineEvent.Lost); later(3)
        assertEquals(5, engine.asked.count { it == "reopen" }); assertTrue(player.ui.error.value)
    }

    /** At the very end a break is the end: the next one, not a wait for the last seconds. */
    @Test @Config(qualifiers = LAND) fun lostAtTheEnd() {
        play("sintel", 340_000, "sintel-sunset", 2.35f)
        server.gone = true; engine.timeMs = player.ui.durationMs.value - 2_000
        engineSays(EngineEvent.Lost); later(1)
        assertTrue(!player.ui.offline.value && player.isLeaving())
    }
    private fun PlayerController.isLeaving() = PlayerController::class.java.getDeclaredField("leaving").apply { isAccessible = true }.get(this) as Boolean

    /** The phone found the server at another address: its subtitle files are there too, the device's own stay. */
    @Test fun aServerThatMoved() {
        val now = Media3Engine.moved("http://192.0.2.7:32400/library/parts/5/film.mkv?X-Plex-Token=t", "https://203.0.113.7:4443/library/parts/5/film.mkv?X-Plex-Token=t")
        assertEquals("https://203.0.113.7:4443/library/streams/9?X-Plex-Token=t", now("http://192.0.2.7:32400/library/streams/9?X-Plex-Token=t"))
        assertEquals("file:///data/a.srt", now("file:///data/a.srt"))
        val home = Media3Engine.moved("http://192.0.2.7:8096/Videos/5/stream.mkv", "https://home.example/jf/Videos/5/stream.mkv")
        assertEquals("https://home.example/jf/Videos/5/Subtitles/2/0/Stream.srt", home("http://192.0.2.7:8096/Videos/5/Subtitles/2/0/Stream.srt"))
        val other = Media3Engine.moved("file:///data/film.mkv", "http://192.0.2.7/film.mkv")
        assertEquals("file:///data/a.srt", other("file:///data/a.srt"))
    }

    /** A film named Signs: a translation of ours carries its name, and is no "signs only" subtitle. */
    @Test @Config(qualifiers = LAND) fun signsIsAlsoAFilm() {
        play("sintel", 340_000, "sintel-sunset", 2.35f)
        val runner = PlayerController::class.java.getDeclaredField("runner").apply { isAccessible = true }.get(player) as PilotRunner
        fun track(title: String) = Track("1", TrackType.Subtitle, "srt", "Hebrew", "heb", title = title, external = true)
        assertTrue(!runner.signsOnly(track("Signs (2002) - OpusSubPilot Dracula"))); assertTrue(runner.signsOnly(track("Signs & Songs")))
    }

    @Test fun whatIsALostConnection() {
        val spec = androidx.media3.datasource.DataSpec(android.net.Uri.parse("http://192.0.2.1/film.mkv"))
        fun lost(cause: Throwable, code: Int = 0) = Media3Engine.isLost(androidx.media3.common.PlaybackException("Source error", java.io.IOException(cause), code))
        fun broke(e: java.io.IOException) = androidx.media3.datasource.HttpDataSource.HttpDataSourceException.createForIOException(e, spec, 2)
        fun answered(code: Int) = androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(code, null, null, emptyMap(), spec, ByteArray(0))
        assertTrue(lost(broke(java.net.UnknownHostException()))); assertTrue(lost(broke(java.net.SocketTimeoutException()))); assertTrue(lost(broke(java.net.ProtocolException("unexpected end of stream"))))
        assertTrue(lost(answered(503)))
        for (e in listOf(answered(404), answered(401), answered(500), java.io.FileNotFoundException(), IllegalStateException("decoder"))) assertTrue("$e", !lost(e))
    }

    @Test @Config(qualifiers = LAND) fun lock() {
        play("sintel", 340_000, "sintel-sunset", 2.35f); rule.onNodeWithContentDescription("נעילת המסך").performClick(); rule.waitForIdle()
        assertTrue(win.locked)
    }

    @Test fun uprightPanels() {
        play("e2", 66_000, "cam-105", 1.78f, wide = false)
        rule.onNodeWithText("טיימר שינה").performClick(); rule.waitForIdle(); shot("35-upright-sleep")
        rule.onNodeWithText("30 דק", substring = true).performClick(); rule.waitForIdle()
        assertEquals(30, player.sleepMinutes); assertNull(player.ui.panel.value)
        rule.onNodeWithText("כתוביות").performClick(); rule.waitForIdle(); shot("36-upright-subtitles")
    }

    @Test @Config(qualifiers = LAND) fun fingers() {
        play("sintel", 340_000, "sintel-sunset", 2.35f) { ui.overlay.value = false }
        val screen = rule.onRoot()
        // A double tap on the right, and one more: 10 seconds each
        screen.performTouchInput { doubleClick(percentOffset(0.85f, 0.5f)) }; rule.waitForIdle()
        assertEquals("seek 350", engine.asked.last())
        // Up on the right: louder; up on the left: brighter
        screen.performTouchInput { swipe(percentOffset(0.8f, 0.7f), percentOffset(0.8f, 0.4f)) }; rule.waitForIdle()
        assertTrue("volume ${win.volume}", win.volume > 0.7f); assertEquals(0.5f, win.brightness)
        screen.performTouchInput { swipe(percentOffset(0.2f, 0.4f), percentOffset(0.2f, 0.6f)) }; rule.waitForIdle()
        assertTrue("brightness ${win.brightness}", win.brightness < 0.4f)
        screen.performTouchInput { pinch(percentOffset(0.45f, 0.5f), percentOffset(0.3f, 0.5f), percentOffset(0.55f, 0.5f), percentOffset(0.7f, 0.5f)) }; rule.waitForIdle()
        assertTrue(win.fill)
        // One tap in the middle: the controls, and again to hide them
        screen.performTouchInput { click(percentOffset(0.5f, 0.2f)) }; rule.waitForIdle(); assertTrue(player.ui.overlay.value)
    }

    @Test @Config(qualifiers = LAND) fun bar() {
        play("sintel", 340_000, "sintel-sunset", 2.35f)
        engine.isPlaying = false
        val bar = rule.onNodeWithContentDescription("מיקום הניגון")
        bar.performTouchInput { down(percentOffset(0.3f, 0.5f)); moveTo(percentOffset(0.5f, 0.5f)) }; rule.waitForIdle()
        assertEquals(444_000f, player.ui.scrubMs.value!!.toFloat(), 1500f)
        bar.performTouchInput { up() }; rule.waitForIdle()
        assertNull(player.ui.scrubMs.value)
        assertEquals("paused stays paused", "seek 444", engine.asked.last())
    }

    private fun PlayerController.setNext(m: Item?) = PlayerController::class.java.getDeclaredMethod("setNextEp", Item::class.java).apply { isAccessible = true }.invoke(this, m)

    private companion object { const val LAND = "iw-ldrtl-w892dp-h412dp-land-xhdpi" }

    /** What Media3 draws in colour and in italics are the letters the file has in colour and in italics, in either direction of the app. */
    @Test fun colouredLines() {
        val bidi = Class.forName("androidx.media3.ui.BidiUtils")
        fun ask(name: String, t: CharSequence) = bidi.getDeclaredMethod(name, CharSequence::class.java).apply { isAccessible = true }.invoke(null, t)
        fun drawn(t: CharSequence) = if (ask("containsRtl", t) as Boolean) ask("wrapText", t) as CharSequence else t
        // The letters' places, by a view of the player's size
        fun picture(t: CharSequence): android.graphics.Bitmap {
            val v = SubtitleView(RuntimeEnvironment.getApplication()).apply { setStyle(androidx.media3.ui.CaptionStyleCompat(-1, 0, 0, 0, 0, null)); setCues(listOf(Cue.Builder().setText(t).build())) }
            v.measure(android.view.View.MeasureSpec.makeMeasureSpec(960, 1 shl 30), android.view.View.MeasureSpec.makeMeasureSpec(540, 1 shl 30)); v.layout(0, 0, 960, 540)
            return android.graphics.Bitmap.createBitmap(960, 540, android.graphics.Bitmap.Config.ARGB_8888).also { v.draw(android.graphics.Canvas(it)) }
        }
        fun shape(t: CharSequence) = IntArray(960 * 540).also { picture(t).getPixels(it, 0, 960, 0, 0, 960, 540) }.toList()
        fun shot(t: CharSequence, name: String) = File("build/shots/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { picture(t).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        val marks = Regex("[\u200E\u200F\u202A-\u202E\u2066-\u2069]")
        val all = listOf(
            "<font color=\"#7FD8FF\">,בחייך, העבודה שלך כל השבוע<br>.אני עובד בסופי שבוע</font>",
            "<font color=\"#7FD8FF\">.אן לי צריכה קצת כסף</font>",
            "רגיל<br><font color=\"#8CF0A0\">צבוע</font><br>שוב רגיל",
            "מילה <i>אחת</i> נטויה<br>-ועוד <i>שתיים כאלה</i>.",
            "<i>one line</i><br><font color=\"#8CF0A0\">OK, אז 40 דולר TV</font><br><b>שלוש</b>", "<i>English only</i><br>two lines",
            "<font color=\"#8CF0A0\">א<br>ב<br>ג<br>ד</font>",
        )
        fun looks(t: CharSequence) = (t as android.text.Spanned).getSpans(0, t.length, android.text.style.CharacterStyle::class.java)
            .map { it.javaClass.simpleName to marks.replace(t.subSequence(t.getSpanStart(it), t.getSpanEnd(it)).toString(), "") }.sortedBy { it.toString() }
        val was = java.util.Locale.getDefault()
        try {
            for (l in listOf("en", "iw", "ar")) { java.util.Locale.setDefault(java.util.Locale.forLanguageTag(l)); for (h in all) {
                val text = android.text.Html.fromHtml(h, 0)
                val ready = forRtl(text)
                assertEquals("$l: $h", looks(text), looks(drawn(ready)))
                assertEquals(text.toString(), marks.replace(ready.toString(), ""))
                val before = shape(text.toString()); assertTrue(before.any { it > 0 })
                assertTrue("$l: nothing moves: $h", before == shape(ready.toString()))
                if (h == all[0]) shot(ready, "60-lines-$l")
            } }
        } finally { java.util.Locale.setDefault(was) }
    }
}
