package tv.playlist.app.home

import tv.playlist.app.m3u.CHANNEL_KEY_SEPARATOR
import tv.playlist.app.m3u.sha256Hex

const val MIN_FRAME_LUMA = 8
const val MIN_FRAME_BYTES = 1024L

fun frameStem(playlistId: String, entryKey: String): String =
    sha256Hex(playlistId + CHANNEL_KEY_SEPARATOR + entryKey).take(32)

/** A new file name on every save so the content URI path itself changes. */
fun frameFileName(stem: String, revision: Long): String = "$stem-$revision.jpg"

fun isFrameFile(stem: String, name: String): Boolean {
    if (name == "$stem.jpg") return true
    if (!name.startsWith("$stem-") || !name.endsWith(".jpg")) return false
    val revision = name.removePrefix("$stem-").removeSuffix(".jpg")
    return revision.isNotEmpty() && revision.all { it.isDigit() }
}

fun frameContentUri(fileName: String): String =
    "content://${TileProvider.AUTHORITY}/frames/$fileName"

fun meanLuma(pixels: IntArray): Int {
    if (pixels.isEmpty()) return 0
    var sum = 0L
    for (color in pixels) {
        val red = (color shr 16) and 0xff
        val green = (color shr 8) and 0xff
        val blue = color and 0xff
        sum += (red * 299 + green * 587 + blue * 114) / 1000
    }
    return (sum / pixels.size).toInt()
}

fun frameAccepted(luma: Int, bytes: Long): Boolean = luma >= MIN_FRAME_LUMA && bytes >= MIN_FRAME_BYTES
