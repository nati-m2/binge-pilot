package app.bingepilot.ui.screens

import app.bingepilot.AppContainer
import app.bingepilot.ui.Screen

object Boot {
    /** Picks the first screen: login, server choice, or straight home. */
    suspend fun decide(app: AppContainer): Screen {
        // Jellyfin: one server and one token; when it doesn't answer, sign-in finds the server again
        if (app.isJellyfin) return if (app.connectJellyfin()) homeOrWizard(app) else Screen.Jellyfin
        val token = app.tokens.accountToken ?: return Screen.Login
        val serverToken = app.tokens.serverToken
        val saved = app.prefs.serverUri
        // Fast path: last connection still answers
        if (saved != null && serverToken != null && app.picker.ping(saved, serverToken)) {
            app.connect(saved, serverToken)
            return startScreen(app)
        }
        // Address may have changed: look the saved server up again
        val id = app.prefs.serverId ?: return Screen.Servers
        val res = runCatching { app.account.servers(token) }.getOrNull()?.firstOrNull { it.clientIdentifier == id }
            ?: return Screen.Servers
        val uri = app.picker.pick(res) ?: return Screen.Servers
        val t = res.accessToken ?: token
        app.prefs.serverUri = uri
        app.tokens.serverToken = t
        app.connect(uri, t)
        return startScreen(app)
    }
}

/** After connecting at start-up: "who is watching" when the user turned the automatic profile off. */
private fun startScreen(app: AppContainer): Screen = if (!app.prefs.autoProfile) Screen.Profiles() else homeOrWizard(app)

fun homeOrWizard(app: AppContainer): Screen =
    if (app.prefs.visibleSections(app.prefs.serverId) == null) Screen.Libraries(firstRun = true) else Screen.Home
