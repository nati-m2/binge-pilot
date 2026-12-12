package androidx.compose.ui.window

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import app.bingepilot.desktop.remoteKeys

/** Android's dialog: the screens' sizes, direction and keys go on inside it. */
@Composable
fun TvDialog(onDismissRequest: () -> Unit, properties: DialogProperties = DialogProperties(), content: @Composable () -> Unit) {
    val density = LocalDensity.current; val direction = LocalLayoutDirection.current
    Dialog(onDismissRequest, DialogProperties(dismissOnBackPress = false, usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalDensity provides density, LocalLayoutDirection provides direction) {
            Box(Modifier.remoteKeys { onDismissRequest(); true }) {
                // A side panel fills the window: a click beside it closes it, as beside any dialog
                if (!properties.usePlatformDefaultWidth) Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { onDismissRequest() } })
                content()
            }
        }
    }
}
