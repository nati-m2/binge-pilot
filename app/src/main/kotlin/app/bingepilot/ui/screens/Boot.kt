package app.bingepilot.ui.screens

import app.bingepilot.AppContainer
import app.bingepilot.chosenLibraries
import app.bingepilot.ui.Screen

object Boot {
    /** Picks the first screen: the last profile, else everyone from the saved connections, else the way in. */
    suspend fun decide(app: AppContainer): Screen {
        if (app.activeConnection() != null && app.connectSaved()) { app.ensureProfile(); return startScreen(app) }
        // The last profile's server didn't answer: another connection's profiles may (picked on the profiles screen)
        val active = app.activeConnection()?.key
        if (app.connections().any { it.key != active }) return Screen.Profiles()
        return when {
            app.isJellyfin && active != null -> Screen.Jellyfin
            app.tokens.accountToken != null -> Screen.Servers
            else -> Screen.Welcome()
        }
    }
}

/** After connecting at start-up: "who is watching" when the user turned the automatic profile off. */
private fun startScreen(app: AppContainer): Screen = if (!app.prefs.autoProfile) Screen.Profiles() else homeOrWizard(app)

fun homeOrWizard(app: AppContainer): Screen =
    if (app.chosenLibraries() == null) Screen.Libraries(firstRun = true) else Screen.Home
