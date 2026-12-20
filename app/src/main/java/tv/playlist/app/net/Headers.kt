package tv.playlist.app.net

import tv.playlist.app.store.Header
import tv.playlist.app.store.Playlist
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

private val headerToken = Regex("""[!#$%&'*+.^_`|~0-9A-Za-z-]+""")
private val sensitiveHeaders = setOf("authorization", "proxy-authorization", "cookie")

fun basicCredential(username: String, password: String): String {
    val raw = "$username:$password".toByteArray(Charsets.UTF_8)
    return "Basic " + Base64.getEncoder().encodeToString(raw)
}

fun parseHeaderBlock(text: String): List<Header> {
    val out = ArrayList<Header>()
    for (raw in text.split('\n')) {
        if (raw.contains('\r')) throw IllegalArgumentException("header")
        val line = raw.trim()
        if (line.isEmpty()) continue
        val colon = line.indexOf(':')
        if (colon <= 0) throw IllegalArgumentException("header")
        val name = line.substring(0, colon).trim()
        val value = line.substring(colon + 1).trim()
        if (!headerToken.matches(name) || value.length > 4096 || name.length > 256) {
            throw IllegalArgumentException("header")
        }
        if (value.contains('\r') || value.contains('\n') || name.contains('\r') || name.contains('\n')) {
            throw IllegalArgumentException("header")
        }
        if (out.size >= 20) throw IllegalArgumentException("header")
        out += Header(name, value)
    }
    return out
}

fun formatHeaderBlock(headers: List<Header>): String =
    headers.joinToString("\n") { "${it.name}: ${it.value}" }

fun headersFor(playlist: Playlist): Map<String, String> {
    if (playlist.username.contains('\r') || playlist.username.contains('\n') ||
        playlist.password.contains('\r') || playlist.password.contains('\n')
    ) {
        throw IllegalArgumentException("credential")
    }
    val out = LinkedHashMap<String, String>()
    for (header in playlist.headers) {
        if (!headerToken.matches(header.name)) continue
        if (header.value.contains('\r') || header.value.contains('\n')) continue
        out[header.name] = header.value
    }
    if (playlist.username.isNotEmpty() && out.keys.none { it.equals("Authorization", ignoreCase = true) }) {
        out["Authorization"] = basicCredential(playlist.username, playlist.password)
    }
    if (out.keys.none { it.equals("Cache-Control", ignoreCase = true) }) {
        out["Cache-Control"] = "no-cache"
    }
    if (out.keys.none { it.equals("Pragma", ignoreCase = true) }) {
        out["Pragma"] = "no-cache"
    }
    return out
}

object RequestHeaders {
    fun forTarget(target: URI, originHost: String, defaults: Map<String, String>): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        val sameHost = target.host.equals(originHost, ignoreCase = true)
        for ((name, value) in defaults) {
            if (!headerToken.matches(name) || value.contains('\r') || value.contains('\n')) continue
            if (!sameHost && name.lowercase() in sensitiveHeaders) continue
            out[name] = value
        }
        val info = target.rawUserInfo
        if (!info.isNullOrEmpty() && out.keys.none { it.equals("Authorization", ignoreCase = true) }) {
            val decoded = URLDecoder.decode(info, Charsets.UTF_8.name())
            val user = decoded.substringBefore(':')
            val pass = if (decoded.contains(':')) decoded.substringAfter(':') else ""
            if (user.isNotEmpty() && !user.contains('\r') && !user.contains('\n') &&
                !pass.contains('\r') && !pass.contains('\n')
            ) {
                out["Authorization"] = basicCredential(user, pass)
            }
        }
        return out
    }
}
