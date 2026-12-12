package app.bingepilot.desktop

import androidx.compose.runtime.mutableStateListOf

sealed interface Screen {
    data object Login : Screen
    data object Home : Screen
    data class Show(val id: String) : Screen
    data class Detail(val id: String) : Screen
}

/** A plain back stack, like the TV app's. */
class Nav(start: Screen) {
    private val stack = mutableStateListOf(start)
    val current get() = stack.last()
    /** An episode opened from another episode's page takes its place. */
    fun open(s: Screen) { if (s is Screen.Detail && current is Screen.Detail) stack[stack.lastIndex] = s else stack.add(s) }
    fun replaceAll(s: Screen) { stack.clear(); stack.add(s) }
    fun back(): Boolean = if (stack.size > 1) { stack.removeAt(stack.lastIndex); true } else false
}

/** 1:02:03, or 2:03 under an hour. */
fun formatTime(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
