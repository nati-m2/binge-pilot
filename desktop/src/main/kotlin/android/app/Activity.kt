package android.app

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.view.Display
import android.view.KeyEvent
import android.view.Window
import javax.swing.SwingUtilities

abstract class Activity : ContextWrapper() {
    lateinit var intent: Intent
    val window = Window()
    var isFinishing = false; private set
    var isDestroyed = false; private set
    /** Told once the activity is gone. */
    internal var onGone: (() -> Unit)? = null
    /** Native things it made (the video surface), freed after [onDestroy]. */
    internal val owned = mutableListOf<AutoCloseable>()

    val display: Display? get() = Display.current()

    protected open fun onCreate(savedInstanceState: Bundle?) {}
    protected open fun onDestroy() {}
    protected open fun onUserLeaveHint() {}
    open fun dispatchKeyEvent(event: KeyEvent): Boolean = false
    open fun recreate() {}
    fun overridePendingTransition(enter: Int, exit: Int) {}
    fun runOnUiThread(block: () -> Unit) { if (SwingUtilities.isEventDispatchThread()) block() else SwingUtilities.invokeLater(block) }

    fun finish() {
        if (isFinishing) return
        isFinishing = true
        SwingUtilities.invokeLater {
            isDestroyed = true
            onDestroy()
            owned.forEach { it.close() }
            window.close()
            onGone?.invoke()
        }
    }

    internal fun launch(base: Context, intent: Intent) {
        this.intent = intent
        attachBaseContext(base)
        onCreate(null)
    }
    internal fun userLeaves() = onUserLeaveHint()
}
