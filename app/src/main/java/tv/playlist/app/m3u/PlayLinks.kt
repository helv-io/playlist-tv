package tv.playlist.app.m3u

import java.net.URLDecoder
import java.net.URLEncoder

object PlayLinks {
    private const val PREFIX = "playlisttv://channel/"

    fun encode(channelKey: String): String {
        val encoded = URLEncoder.encode(channelKey, Charsets.UTF_8.name()).replace("+", "%20")
        return PREFIX + encoded
    }

    fun decode(link: String?): String? {
        if (link.isNullOrBlank() || !link.startsWith(PREFIX)) return null
        val raw = link.removePrefix(PREFIX).substringBefore('?').substringBefore('#')
        if (raw.isEmpty()) return null
        return try {
            URLDecoder.decode(raw, Charsets.UTF_8.name()).takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }
}
