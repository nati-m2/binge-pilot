package app.bingepilot.ui

import androidx.compose.runtime.mutableStateListOf


sealed interface Screen {
    /** The way in: app mark, then Plex or Jellyfin. [firstRun]: nothing saved yet (intro, language). */
    data class Welcome(val firstRun: Boolean = true) : Screen
    data object Login : Screen
    data object Servers : Screen
    /** Jellyfin: find the server, then Quick Connect or a password. */
    data object Jellyfin : Screen
    data object Home : Screen
    data class Library(val section: app.bingepilot.core.Library) : Screen
    data class Show(val id: String) : Screen
    data class Detail(val id: String) : Screen
    data object Settings : Screen
    data object Search : Screen
    /** [fromMenu]: opened from the server window (Back returns) rather than at start-up. */
    data class Profiles(val fromMenu: Boolean = false) : Screen
    data object Watchlist : Screen
    /** Actor page: everything they appear in across your libraries. */
    data class Person(val id: String, val name: String, val thumb: String?) : Screen
    /** Choose which libraries to show; firstRun continues to Home. */
    data class Libraries(val firstRun: Boolean) : Screen
}

/** Before any server: the screens that sign in. */
val Screen?.signingIn get() = this is Screen.Welcome || this == Screen.Login

/** A plain back stack; no navigation library needed. */
class Nav(start: Screen) {
    val stack = mutableStateListOf(start)
    val current get() = stack.last()

    fun push(s: Screen) { stack.add(s) }
    fun replaceAll(s: Screen) { stack.clear(); stack.add(s) }
    fun replace(s: Screen) { stack[stack.lastIndex] = s }
    fun pop(): Boolean = if (stack.size > 1) { stack.removeAt(stack.lastIndex); true } else false
}
