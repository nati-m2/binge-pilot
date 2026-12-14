package app.bingepilot.core

/**
 * A server that leaves the viewer's own state alone: no playback positions and no watched marks.
 * For tests on the user's real server (debug builds, test_prefs testQuiet=true); [log] hears what was held back.
 */
class QuietServer(private val real: MediaServer, private val log: (String) -> Unit = {}) : MediaServer by real {
    override suspend fun report(item: Item, state: PlayState, positionMs: Long, durationMs: Long) = log("report $state ${item.id}")
    override suspend fun setWatched(id: String, watched: Boolean) = log("watched $id $watched")
}
