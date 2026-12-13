package androidx.compose.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineScope

/** On Android an effect runs when its screen is already laid out, so it can give a card the focus. Here it runs before: wait a frame. */
@Composable
fun TvLaunchedEffect(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) =
    LaunchedEffect(*keys) { withFrameNanos { }; block() }
