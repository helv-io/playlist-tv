package tv.playlist.app.player

import java.io.ByteArrayOutputStream

/** Pulls JPEG frames out of a byte stream by SOI/EOI markers. */
class JpegScanner(private val maxBytes: Int = 8_000_000) {
    private val buffer = ByteArrayOutputStream()
    private var inImage = false
    private var previous = -1

    fun push(data: ByteArray, offset: Int = 0, length: Int = data.size): List<ByteArray> {
        val frames = ArrayList<ByteArray>(1)
        val end = offset + length
        var index = offset
        while (index < end) {
            val b = data[index].toInt() and 0xFF
            index++
            val frame = pushByte(b)
            if (frame != null) frames += frame
        }
        return frames
    }

    private fun pushByte(b: Int): ByteArray? {
        if (!inImage) {
            if (previous == 0xFF && b == 0xD8) {
                inImage = true
                buffer.reset()
                buffer.write(0xFF)
                buffer.write(0xD8)
            }
            previous = b
            return null
        }
        buffer.write(b)
        if (buffer.size() > maxBytes) {
            inImage = false
            buffer.reset()
            previous = -1
            return null
        }
        if (previous == 0xFF && b == 0xD9) {
            inImage = false
            val frame = buffer.toByteArray()
            buffer.reset()
            previous = -1
            return frame
        }
        previous = b
        return null
    }
}
