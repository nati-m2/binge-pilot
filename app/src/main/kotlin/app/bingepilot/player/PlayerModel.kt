package app.bingepilot.player

import androidx.compose.runtime.mutableStateOf
import app.bingepilot.core.Item

// What the player shows, for any screen that draws it (PlayerScreen on the TV and the PC, the phone's own).

/** Control-row buttons, left to right. */
enum class Btn { Tracks, Prev, Play, Stop, Next, Episodes, Subs }

/** One chapter on the strip above the seek bar. */
data class ChapterMark(val startMs: Long, val endMs: Long, val title: String, val thumb: String?)

/** What the remote currently points at while the controls are up. */
sealed interface Focus {
    data object Seek : Focus
    data object Skip : Focus
    /** The chapter strip above the bar: ←/→ highlight, OK jumps. */
    data object Chapters : Focus
    data class Button(val btn: Btn) : Focus
}

/** Side-panel rows; only Choice, Delay and Episode take the highlight. */
sealed interface PanelItem {
    data class Header(val text: String) : PanelItem
    data class Note(val text: String) : PanelItem
    /**
     * In the subtitles window: [action] an app action (compact, [icon]); [card] SubPilot's card on top (what is on
     * screen or will be, [head] its state in small, [facts], [button], [tone] 1 = yellow); otherwise a file, [tag] its source.
     */
    class Choice(val label: String, val selected: Boolean, val detail: String? = null, val dim: Boolean = false,
                 val icon: androidx.compose.ui.graphics.vector.ImageVector? = null, val action: Boolean = false,
                 val tag: String? = null, val card: Boolean = false, val head: String? = null,
                 val facts: List<Fact> = emptyList(), val button: String? = null, val tone: Int = 0,
                 val alt: String? = null, val altRun: (() -> Unit)? = null,
                 val run: () -> Unit) : PanelItem
    /** One thing about the subtitle on SubPilot's card; [text] is read as it is drawn, so it follows the work. */
    class Fact(val icon: androidx.compose.ui.graphics.vector.ImageVector, val look: Look = Look.Plain, val text: () -> String?)
    enum class Look { Plain, Good, Warn, Off, Working }
    /** A value changed with left/right. */
    class Stepper(val text: String, val step: (Int) -> Unit) : PanelItem
    data class Delay(val ms: Long) : PanelItem
    data class Episode(val m: Item, val current: Boolean) : PanelItem
}

/** Observable state the Compose overlay draws. */
class PlayerUi {
    /** Auto-sync progress or result, shown in the delay bar. */
    val syncStatus = mutableStateOf<String?>(null)
    /** The status is a failure: the one sync message that should catch the eye. */
    val syncFailed = mutableStateOf(false)
    /** Sync ring in the corner: progress 0..1 while running, 1 with [syncDone] at the end; null: hidden. */
    val syncProgress = mutableStateOf<Float?>(null)
    val syncDone = mutableStateOf(false)
    /** The ring shows machine translation (violet). */
    val syncMt = mutableStateOf(false)
    /** Done, but nothing could confirm it (yellow): machine translation of unchecked English. */
    val syncWarn = mutableStateOf(false)
    val title = mutableStateOf("")
    val timeMs = mutableStateOf(0L)
    val durationMs = mutableStateOf(0L)
    val playing = mutableStateOf(false)
    val overlay = mutableStateOf(true)
    val error = mutableStateOf(false)
    val routeLabel = mutableStateOf("")
    val videoLabel = mutableStateOf("")
    val stats = mutableStateOf<List<String>?>(null)
    val isEpisode = mutableStateOf(false)
    val currentKey = mutableStateOf("")
    /** String res of the skip button label, or null when hidden. */
    val skip = mutableStateOf<Int?>(null)
    /** Auto-skip countdown: share of time left (1..0), null when not counting. */
    val skipLeft = mutableStateOf<Float?>(null)
    val skipSecs = mutableStateOf(0)
    /** "tracks" | "episodes" | "subsearch" | "subdelay" | null; the phone also has "audio", "options", "chapters" and "sleep". */
    val panel = mutableStateOf<String?>(null)
    val audioTracks = mutableStateOf<List<Pair<Int, String>>>(emptyList())
    val subTracks = mutableStateOf<List<Pair<Int, String>>>(emptyList())
    val audioId = mutableStateOf(-1)
    val subId = mutableStateOf(-1)
    val subDelayMs = mutableStateOf(0L)
    /** Auto sync's sections (line start -> offset), drawn by the engine; null when none. */
    val syncBreaks = mutableStateOf<List<Pair<Long, Long>>?>(null)
    /** The delay the viewer sees: auto sync's offset at the current time plus the manual part. */
    fun subTotalMs(): Long =
        (syncBreaks.value?.let { b -> (b.lastOrNull { it.first <= timeMs.value } ?: b.first()).second } ?: 0L) + subDelayMs.value
    val focus = mutableStateOf<Focus>(Focus.Button(Btn.Play))
    val buttons = mutableStateOf(listOf(Btn.Tracks, Btn.Play, Btn.Stop))
    /** Chapter starts after the first, drawn as cuts on the bar. */
    val chapterMarks = mutableStateOf<List<Long>>(emptyList())
    /** Chapters for the strip above the bar (empty: one chapter or none) and the highlighted one. */
    val chapters = mutableStateOf<List<ChapterMark>>(emptyList())
    val chapterSel = mutableStateOf(0)
    /** Chapter just jumped to, shown briefly above the bar. */
    val panelTitle = mutableStateOf("")
    val panelItems = mutableStateOf<List<PanelItem>>(emptyList())
    val panelIndex = mutableStateOf(0)
    /** The focused row's second button ([PanelItem.Choice.alt]) has the focus. */
    val panelAlt = mutableStateOf(false)
    /** Seek preview while the remote is moving; null when not scrubbing. */
    val scrubMs = mutableStateOf<Long?>(null)
    /** Preview image for [scrubMs], when there is one. */
    val preview = mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
    /** Loading or seeking: the screen shows a spinner (after a short delay). */
    val buffering = mutableStateOf(true)
    /** The server can't be reached, and the player waits for it (with [buffering]). */
    val offline = mutableStateOf(false)
    val osd = mutableStateOf<String?>(null)
    private var osdSeq = 0
    val osdSeqState = mutableStateOf(0)
    var osdMs = 2500L

    /** Side panel rows the remote can land on. */
    fun selectable(i: Int) = panelItems.value.getOrNull(i).let {
        it is PanelItem.Choice || it is PanelItem.Delay || it is PanelItem.Episode || it is PanelItem.Stepper
    }
    fun firstSelectable() = panelItems.value.indices.firstOrNull { selectable(it) } ?: 0
    /** The last action button used in the panel's button row (up/down returns to it). */
    var lastChip = -1

    fun toast(text: String, ms: Long = 2500) { osd.value = text; osdMs = ms; osdSeqState.value = ++osdSeq }
}

/** A button in the panel's bottom row of actions. */
internal fun PanelItem?.isAction() = this is PanelItem.Choice && action
