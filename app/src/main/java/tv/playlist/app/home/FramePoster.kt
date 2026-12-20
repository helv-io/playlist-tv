package tv.playlist.app.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

data class FrameResult(
    val uri: Uri?,
    val fileName: String,
    val bytes: Long,
    val luma: Int,
    val accepted: Boolean,
)

object FramePoster {
    const val FIRST_DELAY_MS = 1_000L
    const val INTERVAL_MS = 45_000L
    private const val JPEG_QUALITY = 80

    fun existing(context: Context, playlistId: String, entryKey: String): Uri? {
        val best = newest(context, playlistId, entryKey) ?: return null
        return Uri.parse(frameContentUri(best.name))
    }

    /** Center-crops to the 16:9 tile. A near-black or tiny JPEG is not written over the previous good frame. */
    fun store(context: Context, playlistId: String, entryKey: String, number: String, source: Bitmap): FrameResult {
        val scaled = try {
            centerCrop16x9(source)
        } catch (_: Exception) {
            return FrameResult(null, "", 0, 0, false)
        }
        try {
            val luma = meanLuma(scaled)
            if (luma < MIN_FRAME_LUMA) return FrameResult(null, "", 0, luma, false)
            stampNumber(scaled, number)
            val stem = frameStem(playlistId, entryKey)
            val name = frameFileName(stem, System.currentTimeMillis())
            val dest = File(TileProvider.frameDir(context), name)
            writeJpeg(scaled, dest)
            val bytes = dest.length()
            if (!frameAccepted(luma, bytes)) {
                dest.delete()
                return FrameResult(null, name, bytes, luma, false)
            }
            return FrameResult(Uri.parse(frameContentUri(name)), name, bytes, luma, true)
        } catch (_: Exception) {
            return FrameResult(null, "", 0, 0, false)
        } finally {
            scaled.recycle()
        }
    }

    fun discardOlder(context: Context, playlistId: String, entryKey: String, keep: String) {
        val stem = frameStem(playlistId, entryKey)
        val dir = TileProvider.frameDir(context)
        dir.listFiles()?.forEach { file ->
            if (file.name != keep && isFrameFile(stem, file.name)) file.delete()
        }
    }

    private fun newest(context: Context, playlistId: String, entryKey: String): File? {
        val stem = frameStem(playlistId, entryKey)
        val dir = TileProvider.frameDir(context)
        return dir.listFiles()?.filter { file ->
            file.isFile && file.length() >= MIN_FRAME_BYTES && isFrameFile(stem, file.name)
        }?.maxByOrNull { it.lastModified() }
    }

    private fun stampNumber(bitmap: Bitmap, number: String) {
        val label = number.trim()
        if (label.isEmpty()) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF2F4F7.toInt()
            textSize = 36f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setShadowLayer(8f, 0f, 1.5f, 0xE6000000.toInt())
        }
        Canvas(bitmap).drawText(label, 28f, bitmap.height - 28f, paint)
    }

    private fun writeJpeg(bitmap: Bitmap, dest: File) {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        try {
            FileOutputStream(tmp).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                    throw IOException("jpeg")
                }
            }
            if (!tmp.renameTo(dest)) {
                if (dest.exists() && !dest.delete()) throw IOException("replace")
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}

private fun meanLuma(bitmap: Bitmap): Int {
    val width = bitmap.width
    val height = bitmap.height
    if (width <= 0 || height <= 0) return 0
    val cols = 40
    val rows = 24
    val pixels = IntArray(cols * rows)
    var index = 0
    for (row in 0 until rows) {
        val y = row * (height - 1) / (rows - 1).coerceAtLeast(1)
        for (col in 0 until cols) {
            val x = col * (width - 1) / (cols - 1).coerceAtLeast(1)
            pixels[index++] = bitmap.getPixel(x, y)
        }
    }
    return meanLuma(pixels)
}
