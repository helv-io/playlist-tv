package tv.playlist.app.m3u

import java.net.URI
import java.net.URISyntaxException
import java.security.MessageDigest

private val SUPPORTED_SCHEMES = setOf("http", "https", "rtsp", "rtsps")

fun sha256Hex(text: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
}

fun resolveUrl(base: String?, raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    return try {
        val resolved = if (base.isNullOrBlank()) URI(trimmed) else URI(base).resolve(trimmed)
        val scheme = resolved.scheme?.lowercase() ?: return null
        if (scheme !in SUPPORTED_SCHEMES) return null
        resolved.toString()
    } catch (_: URISyntaxException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

fun isPlaceholderUrl(url: String): Boolean {
    val host = try {
        URI(url).host
    } catch (_: Exception) {
        null
    } ?: return false
    val normalized = host.lowercase()
    return normalized == "example.com" || normalized.endsWith(".example.com")
}

fun displayUrl(url: String): String {
    return try {
        val uri = URI(url)
        val scheme = uri.scheme ?: return "Invalid URL"
        val host = uri.host ?: return "Invalid URL"
        val port = if (uri.port == -1) "" else ":${uri.port}"
        val path = uri.rawPath ?: ""
        "$scheme://$host$port$path"
    } catch (_: Exception) {
        "Invalid URL"
    }
}

fun stripUserInfo(uri: URI): URI {
    if (uri.rawUserInfo == null) return uri
    val scheme = uri.scheme ?: return uri
    val rest = uri.toString().substringAfter("://").substringAfterLast('@')
    return try {
        URI("$scheme://$rest")
    } catch (_: URISyntaxException) {
        uri
    }
}
