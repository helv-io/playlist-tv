package tv.playlist.app.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewDiffTest {
    @Test
    fun emptyStoreInsertsEveryEntry() {
        val desired = listOf(
            PreviewEntry("front-door", "Front door", "1", "Door", null),
            PreviewEntry("yard", "Yard", "2", "Outside", "https://cdn.example.com/yard.png"),
        )
        val diff = diffPreviewPrograms(emptyList(), desired)
        assertEquals(desired, diff.insert)
        assertTrue(diff.update.isEmpty())
        assertTrue(diff.delete.isEmpty())
    }

    @Test
    fun updatesMatchingKeysAndDeletesTheRest() {
        val existing = listOf(
            StoredPreviewProgram(4, "front-door"),
            StoredPreviewProgram(9, "front-door"),
            StoredPreviewProgram(5, "gone"),
        )
        val desired = listOf(PreviewEntry("front-door", "Front door", "1", "", null))
        val diff = diffPreviewPrograms(existing, desired)
        assertTrue(diff.insert.isEmpty())
        assertEquals(4L, diff.update.single().first)
        assertEquals(setOf(9L, 5L), diff.delete.toSet())
    }
}
