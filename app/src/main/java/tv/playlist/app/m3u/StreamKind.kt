package tv.playlist.app.m3u

import java.net.URI

enum class StreamKind {
    HLS,
    DASH,
    PROGRESSIVE,
    RTSP,
    MJPEG,
    UNKNOWN,
    ;

    companion object {
        fun detect(url: String): StreamKind {
            val uri = try {
                URI(url)
            } catch (_: Exception) {
                return UNKNOWN
            }
            val scheme = uri.scheme?.lowercase() ?: return UNKNOWN
            if (scheme == "rtsp" || scheme == "rtsps") return RTSP
            val path = uri.path?.lowercase().orEmpty()
            return when {
                path.endsWith(".m3u8") -> HLS
                path.endsWith(".mpd") -> DASH
                path.endsWith(".mjpeg") ||
                    path.endsWith(".mjpg") ||
                    path.contains("mjpeg") ||
                    path.contains("camera_proxy_stream") -> MJPEG
                path.endsWith(".mp4") ||
                    path.endsWith(".m4v") ||
                    path.endsWith(".mov") ||
                    path.endsWith(".webm") ||
                    path.endsWith(".mkv") ||
                    path.endsWith(".ts") ||
                    path.endsWith(".flv") ||
                    path.endsWith(".mp3") ||
                    path.endsWith(".aac") ||
                    path.endsWith(".3gp") -> PROGRESSIVE
                else -> UNKNOWN
            }
        }

        fun detectContentType(contentType: String?): StreamKind {
            val raw = contentType?.lowercase()?.substringBefore(';')?.trim().orEmpty()
            if (raw.isEmpty()) return UNKNOWN
            return when {
                "mpegurl" in raw -> HLS
                "dash+xml" in raw -> DASH
                raw.startsWith("multipart/") || raw == "image/jpeg" || "mjpeg" in raw -> MJPEG
                raw.startsWith("video/") || raw.startsWith("audio/") -> PROGRESSIVE
                else -> UNKNOWN
            }
        }
    }
}
