package androidx.compose.ui.input.key

/** Java has no repeat count: the keys still down are counted here, from every window's first look at a key. */
internal object KeyRepeat {
    private var last: Any? = null
    private var held: Key? = null
    var count = 0; private set

    fun see(e: KeyEvent) {
        if (e.nativeKeyEvent === last) return // the same press, seen by a dialog after its window
        last = e.nativeKeyEvent
        if (e.type == KeyEventType.KeyUp) { if (e.key == held) held = null; return }
        if (e.type != KeyEventType.KeyDown) return
        count = if (e.key == held) count + 1 else 0
        held = e.key
    }
}
