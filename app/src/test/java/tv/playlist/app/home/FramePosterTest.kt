package tv.playlist.app.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FramePosterTest {
    @Test
    fun framePathChangesWithEachSave() {
        val stem = frameStem("03f3eef6-1cba-4c1e-81a0-ad035474e50d", "front-door")
        assertEquals(stem, frameStem("03f3eef6-1cba-4c1e-81a0-ad035474e50d", "front-door"))
        assertNotEquals(stem, frameStem("03f3eef6-1cba-4c1e-81a0-ad035474e50d", "yard"))
        val first = frameFileName(stem, 1000)
        val second = frameFileName(stem, 2000)
        assertNotEquals(first, second)
        assertTrue(first.matches(Regex("[a-f0-9]{32}-1000\\.jpg")))
        assertEquals("content://tv.playlist.app.tiles/frames/$second", frameContentUri(second))
        assertFalse(frameContentUri(second).contains("?"))
    }

    @Test
    fun nearBlackFramesAreRejected() {
        assertEquals(0, meanLuma(intArrayOf(0xFF000000.toInt(), 0xFF010101.toInt())))
        assertEquals(255, meanLuma(intArrayOf(0xFFFFFFFF.toInt())))
        assertFalse(frameAccepted(7, 20_000))
        assertFalse(frameAccepted(40, 100))
        assertTrue(frameAccepted(8, MIN_FRAME_BYTES))
    }
}
