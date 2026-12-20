package tv.playlist.app.home

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import tv.playlist.app.m3u.sha256Hex
import java.io.File
import java.io.FileOutputStream

const val TILE_WIDTH = 640
const val TILE_HEIGHT = 360

fun posterFileName(
    playlistId: String,
    entryKey: String,
    title: String,
    number: String,
    logoUrl: String?,
): String {
    val basis = listOf("plain", playlistId, entryKey, title, number, logoUrl ?: "").joinToString("\u001f")
    return sha256Hex(basis).take(32) + ".png"
}

fun drawChannelTile(title: String, number: String): Bitmap {
    val bitmap = Bitmap.createBitmap(TILE_WIDTH, TILE_HEIGHT, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(0xFF101318.toInt())
    val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF2F4F7.toInt()
        textSize = 64f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF2F4F7.toInt()
        textSize = 40f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    val left = 48f
    val maxWidth = TILE_WIDTH - 80f
    var top = 150f
    if (number.isNotBlank()) {
        canvas.drawText(ellipsize(number, numberPaint, maxWidth), left, top, numberPaint)
        top = 230f
    } else {
        top = 190f
    }
    drawWrapped(canvas, title.ifBlank { "Channel" }, namePaint, left, top, maxWidth, 2)
    return bitmap
}

fun centerCrop16x9(source: Bitmap): Bitmap {
    val scale = maxOf(TILE_WIDTH.toFloat() / source.width, TILE_HEIGHT.toFloat() / source.height)
    val width = source.width * scale
    val height = source.height * scale
    val left = (TILE_WIDTH - width) / 2f
    val top = (TILE_HEIGHT - height) / 2f
    val out = Bitmap.createBitmap(TILE_WIDTH, TILE_HEIGHT, Bitmap.Config.ARGB_8888)
    Canvas(out).drawBitmap(source, null, RectF(left, top, left + width, top + height), Paint(Paint.FILTER_BITMAP_FLAG))
    return out
}

fun writePng(bitmap: Bitmap, file: File) {
    file.parentFile?.mkdirs()
    FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
}

private fun drawWrapped(canvas: Canvas, text: String, paint: Paint, x: Float, startY: Float, maxWidth: Float, maxLines: Int) {
    val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
    var line = ""
    var y = startY
    var lines = 0
    for (word in words) {
        val trial = if (line.isEmpty()) word else "$line $word"
        if (paint.measureText(trial) > maxWidth && line.isNotEmpty()) {
            canvas.drawText(ellipsize(line, paint, maxWidth), x, y, paint)
            lines++
            if (lines >= maxLines) return
            y += paint.textSize * 1.25f
            line = word
        } else {
            line = trial
        }
    }
    if (line.isNotEmpty() && lines < maxLines) {
        canvas.drawText(ellipsize(line, paint, maxWidth), x, y, paint)
    }
}

private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
    if (paint.measureText(text) <= maxWidth) return text
    var end = text.length
    while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) end--
    return text.substring(0, end) + "…"
}
