package tv.playlist.app.player

import kotlin.math.min
import kotlin.math.roundToInt

data class FrameRect(val left: Int, val top: Int, val right: Int, val bottom: Int)

fun fitCenter(srcW: Int, srcH: Int, dstW: Int, dstH: Int): FrameRect {
    if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) return FrameRect(0, 0, 0, 0)
    val scale = min(dstW.toFloat() / srcW, dstH.toFloat() / srcH)
    val width = (srcW * scale).roundToInt().coerceAtLeast(1)
    val height = (srcH * scale).roundToInt().coerceAtLeast(1)
    val left = (dstW - width) / 2
    val top = (dstH - height) / 2
    return FrameRect(left, top, left + width, top + height)
}

fun bitmapSampleSize(width: Int, height: Int, maxEdge: Int): Int {
    var sample = 1
    if (width <= 0 || height <= 0) return sample
    while (width / sample > maxEdge || height / sample > maxEdge) sample *= 2
    return sample
}
