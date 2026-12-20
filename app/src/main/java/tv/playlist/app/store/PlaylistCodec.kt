package tv.playlist.app.store

import java.net.URLDecoder
import java.net.URLEncoder

data class Header(val name: String, val value: String)

data class Playlist(
    val id: String,
    val name: String,
    val url: String,
    val cacheStreams: Boolean,
    val username: String,
    val password: String,
    val showOnHome: Boolean = true,
    val headers: List<Header>,
    val useLastFrame: Boolean = true,
)

object PlaylistCodec {
    private val idPattern = Regex("""[A-Za-z0-9._-]{1,80}""")

    fun encode(playlists: List<Playlist>): String {
        val out = StringBuilder("v3\n")
        for (playlist in playlists) {
            require(idPattern.matches(playlist.id)) { "playlist store is corrupt" }
            out.append("p ")
                .append(enc(playlist.id)).append(' ')
                .append(enc(playlist.name)).append(' ')
                .append(enc(playlist.url)).append(' ')
                .append(if (playlist.cacheStreams) '1' else '0').append(' ')
                .append(enc(playlist.username)).append(' ')
                .append(enc(playlist.password)).append(' ')
                .append(if (playlist.showOnHome) '1' else '0').append(' ')
                .append(if (playlist.useLastFrame) '1' else '0').append(' ')
                .append(playlist.headers.size).append('\n')
            for (header in playlist.headers) {
                out.append("h ").append(enc(header.name)).append(' ').append(enc(header.value)).append('\n')
            }
        }
        return out.toString()
    }

    fun decode(text: String): List<Playlist> {
        if (text.isEmpty()) return emptyList()
        try {
            val lines = normalize(text).split('\n')
            val version = lines.first().trim()
            if (version != "v1" && version != "v2" && version != "v3") throw corrupt()
            var index = 1
            val out = ArrayList<Playlist>()
            while (index < lines.size) {
                val line = lines[index]
                if (line.isBlank()) {
                    index++
                    continue
                }
                if (!line.startsWith("p ")) throw corrupt()
                val parts = line.substring(2).split(' ')
                if (parts.size !in 7..9) throw corrupt()
                val id = dec(parts[0])
                if (!idPattern.matches(id)) throw corrupt()
                val headerCount = parts[parts.size - 1].toIntOrNull() ?: throw corrupt()
                if (headerCount !in 0..20) throw corrupt()
                val showOnHome = if (parts.size == 7) true else flag(parts[6])
                val useLastFrame = if (parts.size == 9) flag(parts[7]) else true
                val headers = ArrayList<Header>(headerCount)
                repeat(headerCount) {
                    index++
                    val headerLine = lines.getOrNull(index) ?: throw corrupt()
                    if (!headerLine.startsWith("h ")) throw corrupt()
                    val headerParts = headerLine.substring(2).split(' ', limit = 2)
                    if (headerParts.size != 2) throw corrupt()
                    headers += Header(dec(headerParts[0]), dec(headerParts[1]))
                }
                out += Playlist(
                    id = id,
                    name = dec(parts[1]),
                    url = dec(parts[2]),
                    cacheStreams = flag(parts[3]),
                    username = dec(parts[4]),
                    password = dec(parts[5]),
                    showOnHome = showOnHome,
                    headers = headers,
                    useLastFrame = useLastFrame,
                )
                index++
            }
            return out
        } catch (e: IllegalArgumentException) {
            if (e.message == "playlist store is corrupt") throw e
            throw corrupt()
        } catch (_: Exception) {
            throw corrupt()
        }
    }

    private fun normalize(text: String): String =
        text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')

    private fun flag(value: String): Boolean = when (value) {
        "1" -> true
        "0" -> false
        else -> throw corrupt()
    }

    private fun corrupt(): IllegalArgumentException = IllegalArgumentException("playlist store is corrupt")

    private fun enc(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    private fun dec(value: String): String = URLDecoder.decode(value, Charsets.UTF_8.name())
}
