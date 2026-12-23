package app.bingepilot.player

import android.view.KeyEvent

/**
 * The remote over [PlayerController]: which key does what, and moving the highlight between the controls and in the
 * panels. The PC's keyboard and mouse go through here too (as remote keys); touch calls the controller itself.
 */
class RemoteKeys(private val player: PlayerController) {
    private val ui get() = player.ui
    private val resources get() = player.ctx.resources

    private val navKeys = setOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_NEXT,
        KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO,
    )

    /** Every remote key is handled here (down and up), nothing reaches Compose focus; false: not a player key. */
    fun dispatch(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code !in navKeys) return false // volume etc.
        if (event.action != KeyEvent.ACTION_DOWN) return true
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> player.togglePause()
            KeyEvent.KEYCODE_MEDIA_REWIND -> player.scrub(-30_000)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> player.scrub(60_000)
            KeyEvent.KEYCODE_MEDIA_NEXT -> player.next()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> player.previous()
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> player.toggleStats()
            else -> onNavKey(event)
        }
        return true
    }

    private fun onNavKey(e: KeyEvent) {
        val code = e.keyCode
        val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (ui.error.value) { if (code == KeyEvent.KEYCODE_BACK) player.leave(); return }

        // Side panel
        if (ui.panel.value != null) {
            val cur = ui.panelItems.value.getOrNull(ui.panelIndex.value)
            when {
                code == KeyEvent.KEYCODE_DPAD_UP -> movePanel(-1)
                code == KeyEvent.KEYCODE_DPAD_DOWN -> movePanel(1)
                ok -> if (ui.panel.value == "subdelay" && cur is PanelItem.Delay) player.closePanel() else activatePanel()
                // Delay: 0.1s a press, 0.5s while held
                cur is PanelItem.Delay && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) -> {
                    val step = when { e.repeatCount > 40 -> 5_000L; e.repeatCount > 8 -> 500L; else -> 100L }
                    player.subDelay(if (code == KeyEvent.KEYCODE_DPAD_LEFT) -step else step)
                    ui.panelItems.value = player.delayItems()
                }
                ui.panel.value == "subdelay" && code == KeyEvent.KEYCODE_BACK -> player.closePanel()
                // On the action buttons ←/→ move along them; past the row's end, the next language as elsewhere
                cur.isAction() && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) && moveChip(code) -> {}
                // A row with a second button: → reaches it, ← returns; past it, the next page
                cur is PanelItem.Choice && cur.alt != null && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) && moveAlt(code) -> {}
                ui.panel.value == "subsearch" && !player.subBusy && code == KeyEvent.KEYCODE_DPAD_LEFT -> player.stepSubLang(-1)
                ui.panel.value == "subsearch" && !player.subBusy && code == KeyEvent.KEYCODE_DPAD_RIGHT -> player.stepSubLang(1)
                cur is PanelItem.Stepper && code == KeyEvent.KEYCODE_DPAD_LEFT -> cur.step(-1)
                cur is PanelItem.Stepper && code == KeyEvent.KEYCODE_DPAD_RIGHT -> cur.step(1)
                // Back from choosing the English to translate from: the page it was opened from
                code == KeyEvent.KEYCODE_BACK -> when {
                    ui.panel.value == "subsearch" && !player.subBusy && player.subWin.pickBaseFor != null -> player.subWin.pickBaseFor?.let { player.subWin.pickBaseFor = null; player.subWin.openSubSearch(it) }
                    else -> player.closePanel()
                }
            }
            return
        }

        // Nothing on screen: direct shortcuts
        if (!ui.overlay.value) {
            when {
                ok -> if (ui.scrubMs.value != null) player.commitScrub() else if (player.seeking) {} else if (ui.skip.value != null) player.skip() else {
                    // First OK only shows the controls (time, end time); the next one, on Play, pauses
                    ui.focus.value = Focus.Button(Btn.Play); player.showOverlay(keepFocus = true)
                }
                code == KeyEvent.KEYCODE_DPAD_LEFT -> { ui.focus.value = Focus.Seek; arrowScrub(-1, e) }
                code == KeyEvent.KEYCODE_DPAD_RIGHT -> { ui.focus.value = Focus.Seek; arrowScrub(1, e) }
                code == KeyEvent.KEYCODE_DPAD_UP -> player.openPanel("tracks")
                code == KeyEvent.KEYCODE_DPAD_DOWN -> player.showOverlay()
                code == KeyEvent.KEYCODE_BACK -> player.leave()
            }
            return
        }

        // Controls on screen
        player.showOverlay(keepFocus = true)
        val skipShown = ui.skip.value != null
        val chaps = ui.chapters.value
        val f = ui.focus.value.let { if ((it == Focus.Skip && !skipShown) || (it == Focus.Chapters && chaps.isEmpty())) Focus.Seek else it }
        val btns = ui.buttons.value
        when (code) {
            KeyEvent.KEYCODE_BACK -> player.hideOverlay()
            // Up: buttons -> seek bar -> chapter strip (only shown from the bar) -> skip button
            KeyEvent.KEYCODE_DPAD_UP -> ui.focus.value = when (f) {
                is Focus.Button -> Focus.Seek
                Focus.Seek -> if (chaps.isNotEmpty() && ui.scrubMs.value == null) {
                    val t = ui.timeMs.value
                    ui.chapterSel.value = chaps.indexOfLast { it.startMs <= t + 500 }.coerceAtLeast(0)
                    Focus.Chapters
                } else if (skipShown) Focus.Skip else Focus.Seek
                Focus.Chapters -> if (skipShown) Focus.Skip else Focus.Chapters
                Focus.Skip -> Focus.Skip
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> ui.focus.value = when (f) {
                Focus.Skip -> Focus.Seek
                Focus.Chapters -> Focus.Seek
                Focus.Seek -> Focus.Button(Btn.Play)
                is Focus.Button -> f
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val d = if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                when (f) {
                    Focus.Seek -> arrowScrub(d, e)
                    is Focus.Button -> {
                        val i = (btns.indexOf(f.btn) + d).coerceIn(0, btns.lastIndex)
                        ui.focus.value = Focus.Button(btns[i])
                    }
                    Focus.Chapters -> ui.chapterSel.value = (ui.chapterSel.value + d).coerceIn(0, chaps.lastIndex)
                    Focus.Skip -> {}
                }
            }
            else -> if (ok) when (f) {
                // OK right after moving the bar confirms the seek; it doesn't pause
                Focus.Seek -> when {
                    ui.scrubMs.value != null -> player.commitScrub()
                    player.seeking -> {} // seek still landing: this OK confirms it too
                    else -> player.togglePause()
                }
                Focus.Skip -> player.skip()
                // OK jumps to the highlighted chapter and returns to the bar
                Focus.Chapters -> { chaps.getOrNull(ui.chapterSel.value)?.let { player.seekTo(it.startMs) }; ui.focus.value = Focus.Seek }
                is Focus.Button -> press(f.btn)
            }
        }
    }

    private fun movePanel(d: Int) {
        ui.panelAlt.value = false
        val items = ui.panelItems.value
        val from = items.getOrNull(ui.panelIndex.value)
        // The row of action buttons is one line: up or down leaves it, and coming back returns to the last button used
        if (from.isAction()) {
            ui.lastChip = ui.panelIndex.value
            val at = ui.panelIndex.value
            ui.panelIndex.value = (if (d > 0) items.indices.firstOrNull { it > at && ui.selectable(it) && !items[it].isAction() }
                else items.indices.lastOrNull { it < at && ui.selectable(it) && !items[it].isAction() }) ?: return
            return
        }
        var i = ui.panelIndex.value + d
        while (i in items.indices && !ui.selectable(i)) i += d
        if (i !in items.indices) return
        ui.panelIndex.value = if (items[i].isAction()) ui.lastChip.takeIf { items.getOrNull(it).isAction() } ?: items.indexOfFirst { it.isAction() } else i
    }

    /** ←/→ between a row and its second button, in screen order; false past them. */
    private fun moveAlt(code: Int): Boolean {
        val rtl = resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        val fwd = (code == KeyEvent.KEYCODE_DPAD_RIGHT) != rtl
        if (fwd == ui.panelAlt.value) return false
        ui.panelAlt.value = fwd
        return true
    }

    /** ←/→ along the action buttons, in screen order; false at the row's end. */
    private fun moveChip(code: Int): Boolean {
        val items = ui.panelItems.value
        val rtl = resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        val fwd = (code == KeyEvent.KEYCODE_DPAD_RIGHT) != rtl
        val i = ui.panelIndex.value + if (fwd) 1 else -1
        if (!items.getOrNull(i).isAction()) return false
        ui.panelIndex.value = i; ui.lastChip = i
        return true
    }

    private fun activatePanel() {
        when (val it = ui.panelItems.value.getOrNull(ui.panelIndex.value)) {
            is PanelItem.Choice -> if (ui.panelAlt.value && it.altRun != null) it.altRun.invoke() else it.run()
            is PanelItem.Episode -> if (!it.current) { ui.panel.value = null; player.switchTo(it.m) }
            else -> {}
        }
    }

    private fun press(b: Btn) = when (b) {
        Btn.Tracks -> player.openPanel("tracks")
        Btn.Prev -> player.previous()
        Btn.Play -> player.togglePause()
        Btn.Stop -> player.leave()
        Btn.Next -> player.next()
        Btn.Episodes -> player.openPanel("episodes")
        Btn.Subs -> player.openSubs()
    }

    /** ←/→: a tap moves 10s; held, it speeds up (10s, 30s, 60s steps). Chapters only via the Chapters panel. */
    private fun arrowScrub(d: Int, e: KeyEvent) = player.scrub(d * step(e))

    /** Holding a direction speeds up: 10s, then 30s, then 60s steps. */
    private fun step(e: KeyEvent) = when { e.repeatCount > 12 -> 60_000L; e.repeatCount > 4 -> 30_000L; else -> 10_000L }
}
