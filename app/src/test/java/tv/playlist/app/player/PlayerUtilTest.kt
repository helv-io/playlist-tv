package tv.playlist.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.playlist.app.m3u.TuneResolver

class PlayerUtilTest {
    @Test
    fun tuneUsesCacheOnlyWhenAsked() {
        assertEquals("fresh", TuneResolver.selectUrl(false, "cached", "fresh", false))
        assertEquals("cached", TuneResolver.selectUrl(true, "cached", "fresh", false))
        assertEquals("fresh", TuneResolver.selectUrl(true, "cached", "fresh", true))
        assertEquals("fresh", TuneResolver.selectUrl(true, null, "fresh", false))
        assertEquals(null, TuneResolver.selectUrl(false, "cached", null, false))
    }

    @Test
    fun fitsAndSamplesFrames() {
        assertEquals(FrameRect(0, 0, 1280, 720), fitCenter(1920, 1080, 1280, 720))
        val square = fitCenter(1000, 1000, 1920, 1080)
        assertEquals(1080, square.bottom - square.top)
        assertTrue(square.left > 0)
        assertEquals(FrameRect(0, 0, 0, 0), fitCenter(0, 10, 10, 10))
        assertEquals(1, bitmapSampleSize(100, 100, 256))
        assertEquals(16, bitmapSampleSize(4000, 2000, 256))
    }

    @Test
    fun scannerResyncsAcrossChunksAndDropsOversizedFrames() {
        val scanner = JpegScanner()
        assertTrue(scanner.push(byteArrayOf(0x00, 0xFF.toByte())).isEmpty())
        val first = scanner.push(byteArrayOf(0xD8.toByte(), 0x01, 0xFF.toByte(), 0xD9.toByte()))
        assertEquals(1, first.size)
        assertEquals(listOf(0xFF, 0xD8, 0x01, 0xFF, 0xD9), first[0].map { it.toInt() and 0xFF })

        val limited = JpegScanner(maxBytes = 6)
        assertTrue(limited.push(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 4, 5, 6, 7)).isEmpty())
        val recovered = limited.push(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))
        assertEquals(1, recovered.size)
    }
}
