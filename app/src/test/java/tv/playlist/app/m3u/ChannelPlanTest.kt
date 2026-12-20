package tv.playlist.app.m3u

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelPlanTest {
    @Test
    fun assignsExplicitNumbersAndFillsTheRest() {
        assertEquals(listOf("5", "1", "2", "3"), assignNumbers(listOf("5", null, "5", "  ")))
    }

    @Test
    fun sortsDisplayNumbersNumerically() {
        assertTrue(compareDisplayNumbers("2", "10") < 0)
        assertTrue(compareDisplayNumbers("2", "2.1") < 0)
        assertTrue(compareDisplayNumbers("2.1", "2.2") < 0)
    }

    @Test
    fun diffsWithoutDuplicatingOrDroppingOnFailure() {
        val playlist = "home"
        val desired = planPlaylist(
            playlist,
            listOf(
                entry("front-door", "Front door", "1", "Cameras"),
                entry("yard", "Yard", null, "Outside"),
            ),
        )
        val existing = listOf(
            ExistingChannel(4, channelKey(playlist, "front-door"), "Old", "9", ""),
            ExistingChannel(9, channelKey(playlist, "front-door"), "Old", "9", ""),
            ExistingChannel(5, channelKey(playlist, "gone"), "Gone", "3", ""),
        )
        val diff = diffChannels(existing, desired)
        assertEquals(listOf("yard"), diff.inserts.map { it.entryKey })
        assertEquals(1, diff.updates.size)
        assertEquals(4L, diff.updates[0].rowId)
        assertEquals("1", diff.updates[0].channel.displayNumber)
        assertEquals("2", diff.inserts[0].displayNumber)
        assertEquals(setOf(9L, 5L), diff.deletes.map { it.rowId }.toSet())
        assertTrue(diff.unchanged.isEmpty())
        assertTrue(diff.inserts.none { it.logoUrl?.contains("TOKEN") == true })
    }

    @Test
    fun leavesFailedPlaylistsAloneAndDeletesRemovedOnes() {
        val existing = listOf(
            ExistingChannel(1, channelKey("keep", "a"), "A", "1", ""),
            ExistingChannel(2, channelKey("failed", "b"), "B", "2", ""),
            ExistingChannel(3, channelKey("removed", "c"), "C", "3", ""),
            ExistingChannel(4, "not-a-key", "D", "4", ""),
        )
        val partition = partitionChannels(
            existing,
            syncPlaylistIds = setOf("keep"),
            leavePlaylistIds = setOf("failed"),
        )
        assertEquals(listOf(1L), partition.sync.getValue("keep").map { it.rowId })
        assertEquals(setOf(3L, 4L), partition.delete.map { it.rowId }.toSet())
    }

    @Test
    fun emptyChannelStoreStillInsertsPlaylistEntries() {
        val playlist = "home"
        val desired = planPlaylist(
            playlist,
            listOf(
                entry("front-door", "Front door", "1", "Door"),
                entry("yard", "Yard", null, "Outside"),
                entry("lobby", "Lobby", "4", "Indoor"),
            ),
        )
        val partition = partitionChannels(
            existing = emptyList(),
            syncPlaylistIds = setOf(playlist),
            leavePlaylistIds = emptySet(),
        )
        assertEquals(setOf(playlist), partition.sync.keys)
        assertTrue(partition.delete.isEmpty())
        val diff = diffChannels(partition.sync.getValue(playlist), desired)
        assertEquals(desired.map { it.channelKey }, diff.inserts.map { it.channelKey })
        assertEquals(listOf("Front door", "Yard", "Lobby"), diff.inserts.map { it.displayName })
        assertEquals(listOf("1", "2", "4"), diff.inserts.map { it.displayNumber })
        assertTrue(diff.updates.isEmpty())
        assertTrue(diff.deletes.isEmpty())
        assertTrue(diff.unchanged.isEmpty())
    }

    @Test
    fun unchangedRowsStayOutOfTheUpdateList() {
        val channel = planPlaylist("p", listOf(entry("a", "A", "4", "News"))).single()
        val existing = ExistingChannel(7, channel.channelKey, "A", "4", "News")
        val diff = diffChannels(listOf(existing), listOf(channel))
        assertTrue(diff.inserts.isEmpty())
        assertTrue(diff.updates.isEmpty())
        assertTrue(diff.deletes.isEmpty())
        assertEquals(7L, diff.unchanged.single().first)
    }

    private fun entry(key: String, name: String, number: String?, group: String) = M3uEntry(
        key = key,
        name = name,
        group = group,
        logo = null,
        number = number,
        url = "https://iptv.example.com/$key",
    )
}
