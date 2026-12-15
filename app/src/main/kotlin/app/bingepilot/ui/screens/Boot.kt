package app.bingepilot.ui.screens

import app.bingepilot.AppContainer
import app.bingepilot.ui.Screen

object Boot {
    /** Picks the first screen: the last server, else everyone saved on this device, else sign-in. */
    suspend fun decide(app: AppContainer): Screen {
        if (app.activeLogin() != null && app.connectSaved()) return startScreen(app)
        // The last server didn't answer: another saved one may (picked on the profiles screen)
        val active = app.activeLogin()?.key
        if (app.logins().any { it.key != active }) return Screen.Profiles()
        return when {
            app.isJellyfin && active != null -> Screen.Jellyfin
            app.tokens.accountToken != null -> Screen.Servers
            else -> Screen.Login
        }
    }
}

/** After connecting at start-up: "who is watching" when the user turned the automatic profile off. */
private fun startScreen(app: AppContainer): Screen = if (!app.prefs.autoProfile) Screen.Profiles() else homeOrWizard(app)

fun homeOrWizard(app: AppContainer): Screen =
    if (app.prefs.visibleSections(app.prefs.serverId) == null) Screen.Libraries(firstRun = true) else Screen.Home
