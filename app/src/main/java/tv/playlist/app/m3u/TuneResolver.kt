package tv.playlist.app.m3u

object TuneResolver {
    /**
     * Cache off always uses the fresh playlist entry.
     * Cache on uses the stored URL until [forceRefresh], which is set after a playback error.
     */
    fun selectUrl(
        cacheEnabled: Boolean,
        cachedUrl: String?,
        freshUrl: String?,
        forceRefresh: Boolean,
    ): String? {
        if (cacheEnabled && !forceRefresh && !cachedUrl.isNullOrBlank()) return cachedUrl
        return freshUrl?.takeIf { it.isNotBlank() }
    }
}
