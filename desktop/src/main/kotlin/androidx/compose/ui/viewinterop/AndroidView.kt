package androidx.compose.ui.viewinterop

import android.content.Context
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Only the player's video asks for this, and its window lies under the controls (desktop/PlayerHost.kt). */
@Suppress("UNUSED_PARAMETER")
@Composable
fun AndroidView(factory: (Context) -> View, modifier: Modifier = Modifier) {}
