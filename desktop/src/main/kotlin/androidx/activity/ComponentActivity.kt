package androidx.activity

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry

open class ComponentActivity : Activity(), LifecycleOwner {
    private val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    override val lifecycle: Lifecycle get() = registry
    internal var content by mutableStateOf<(@Composable () -> Unit)?>(null)

    /** Covered by another activity, or back on top (the screens load again then). */
    internal fun resumed(on: Boolean) { registry.currentState = if (on) Lifecycle.State.RESUMED else Lifecycle.State.STARTED }
    override fun onDestroy() { registry.currentState = Lifecycle.State.DESTROYED }
}
