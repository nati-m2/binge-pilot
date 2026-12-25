package app.bingepilot.core

/**
 * A server without the AI translations this app's devices put on it (SubPilot's uploads), while [on]: they are not
 * listed, shown or taken, whoever made them, and one selected there counts as no subtitle. Nothing changes on the server.
 */
class NoSharedTranslations(private val real: MediaServer, private val on: () -> Boolean) : MediaServer by real {
    override suspend fun item(id: String): Item? {
        val it = real.item(id) ?: return null
        if (!on() || it.versions.none { v -> v.tracks.any(::shared) }) return it
        return it.copy(versions = it.versions.map { v -> v.copy(tracks = v.tracks.filterNot(::shared)) })
    }

    private fun shared(t: Track) = t.type == TrackType.Subtitle && t.external && !t.temporary && SubText.uploadedBy(t.title) != null
}
