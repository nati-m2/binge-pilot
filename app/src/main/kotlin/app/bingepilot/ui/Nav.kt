package app.bingepilot.ui

import androidx.compose.runtime.mutableStateListOf


sealed interface Screen {
    data object Login : Screen
    data object Servers : Screen
    data object Home : Screen
    data class Library(val section: app.bingepilot.core.Library) : Screen
    data class Show(val id: String) : Screen
    data class Detail(val id: String) : Screen
    data object Settings : Screen
    data object Search : Screen
    data object Profiles : Screen
    data object Watchlist : Screen
    /** Actor page: everything they appear in across your libraries. */
    data class Person(val id: String, val name: String, val thumb: String?) : Screen
    /** Choose which libraries to show; firstRun continues to Home. */
    data class Libraries(val firstRun: Boolean) : Screen
}

/** A plain back stack; no navigation library needed. */
class Nav(start: Screen) {
    val stack = mutableStateListOf(start)
    val current get() = stack.last()

    fun push(s: Screen) { stack.add(s) }
    fun replaceAll(s: Screen) { stack.clear(); stack.add(s) }
    fun replace(s: Screen) { stack[stack.lastIndex] = s }
    fun pop(): Boolean = if (stack.size > 1) { stack.removeAt(stack.lastIndex); true } else false
}
