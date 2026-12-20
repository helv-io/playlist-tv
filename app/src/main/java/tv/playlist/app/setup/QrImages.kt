package tv.playlist.app.setup

import android.graphics.Bitmap
import android.graphics.Color

fun qrBitmap(text: String, pixels: Int): Bitmap {
    val code = QrCode.matrix(text)
    val quiet = 4
    val cells = code.size + quiet * 2
    val scale = (pixels / cells).coerceAtLeast(1)
    val size = scale * cells
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(Color.parseColor("#101318"))
    val light = Color.parseColor("#F2F4F7")
    val offset = 0
    for (r in 0 until code.size) {
        for (c in 0 until code.size) {
            if (code.modules[r][c] == 0) continue
            bitmap.setPixels(
                IntArray(scale * scale) { light },
                0,
                scale,
                offset + (c + quiet) * scale,
                offset + (r + quiet) * scale,
                scale,
                scale,
            )
        }
    }
    return bitmap
}
