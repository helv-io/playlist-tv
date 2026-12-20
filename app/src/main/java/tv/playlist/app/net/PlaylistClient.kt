package tv.playlist.app.net

import tv.playlist.app.store.Playlist
import java.io.IOException

class PlaylistFetchException(message: String) : Exception(message)

private const val MAX_PLAYLIST_BYTES = 8 * 1024 * 1024

class PlaylistClient {
    fun fetchText(playlist: Playlist, cancel: ConnHolder? = null): String {
        val headers = try {
            headersFor(playlist)
        } catch (_: IllegalArgumentException) {
            throw PlaylistFetchException("Could not download the playlist")
        }
        val opened = try {
            JavaHttp.open(
                HttpRequest(
                    url = playlist.url,
                    headers = headers,
                    connectTimeoutMs = 10_000,
                    readTimeoutMs = 20_000,
                ),
                cancel,
            )
        } catch (e: HttpStatusException) {
            throw PlaylistFetchException("Could not download the playlist (HTTP ${e.code})")
        } catch (e: IOException) {
            if (e.message == "cancelled") throw e
            val suffix = if (e.message == "timeout") " (timeout)" else ""
            throw PlaylistFetchException("Could not download the playlist$suffix")
        }
        opened.use { http ->
            val bytes = readLimited(http.stream, MAX_PLAYLIST_BYTES)
                ?: throw PlaylistFetchException("Playlist is too large")
            return bytes.toString(charsetOf(http.contentType))
        }
    }
}
