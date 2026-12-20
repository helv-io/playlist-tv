package tv.playlist.app.grid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.playlist.app.m3u.channelKey
import tv.playlist.app.m3u.partitionChannels
import tv.playlist.app.m3u.ExistingChannel

class GridTest {
    private fun uniform(cols: Int, rows: Int) = GridLayout(
        "${cols}x$rows",
        "$cols×$rows",
        cols,
        rows,
        List(cols * rows) { CellRect(it % cols, it / cols, 1, 1) },
    )

    private val bigPlusFive = GridLayout(
        "1+5",
        "1+5",
        3,
        3,
        listOf(
            CellRect(0, 0, 2, 2),
            CellRect(2, 0, 1, 1),
            CellRect(2, 1, 1, 1),
            CellRect(0, 2, 1, 1),
            CellRect(1, 2, 1, 1),
            CellRect(2, 2, 1, 1),
        ),
    )

    private val layouts = GridLayouts("2x2", listOf(uniform(2, 1), uniform(2, 2), uniform(3, 3), bigPlusFive))

    @Test
    fun codecRoundTripsNamesKeysAndEmptyCells() {
        val grids = listOf(
            Grid("a1", "Front & back ~ cams", "2x2", listOf(channelKey("p1", "door bell"), "", "~", "-")),
            Grid("b2", "", "2x1", listOf("", "")),
        )
        assertEquals(grids, GridCodec.decode(GridCodec.encode(grids)))
        assertEquals(emptyList<Grid>(), GridCodec.decode(""))
    }

    @Test(expected = IllegalArgumentException::class)
    fun codecRejectsATruncatedLine() {
        GridCodec.decode("g1\ng a1 n 2x2 4 x y\n")
    }

    @Test
    fun normalizeFillsDefaultsAndKeepsSavedFields() {
        val made = normalizeGrid(GridInput(null, "  Cams ", null, listOf("a", "", "b")), null, layouts) { "new1" }
        assertEquals(Grid("new1", "Cams", "2x2", listOf("a", "", "b", "")), made)
        val shrunk = normalizeGrid(GridInput("new1", null, "2x1", null), made, layouts) { "unused" }
        assertEquals(Grid("new1", "Cams", "2x1", listOf("a", "")), shrunk)
        assertEquals("Grid", normalizeGrid(GridInput(null, "", null, null), null, layouts) { "x" }.name)
    }

    @Test
    fun normalizeRejectsUnknownLayoutsAndBadIds() {
        val layout = runCatching { normalizeGrid(GridInput(null, null, "5x5", null), null, layouts) { "x" } }
        assertEquals("Pick a layout.", layout.exceptionOrNull()?.message)
        assertTrue(runCatching { normalizeGrid(GridInput("../x", null, null, null), null, layouts) { "x" } }.isFailure)
    }

    @Test
    fun liveCellsFillInOrderAndPromoteTheFocusedCell() {
        assertEquals(listOf(true, true, true, true), liveCells(listOf("a", "b", "c", "d"), 4))
        assertEquals(listOf(true, false, true, false), liveCells(listOf("a", "", "c", "d"), 2))
        assertEquals(listOf(true, false, false, true), liveCells(listOf("a", "b", "c", "d"), 2, 3))
        assertEquals(listOf(true, true, false, false), liveCells(listOf("a", "b", "c", "d"), 2, 1))
        assertEquals(listOf(false, false), liveCells(listOf("a", "b"), 0, 1))
    }

    @Test
    fun gridNumbersFollowTheHighestNumberInUse() {
        assertEquals(listOf("5", "6"), gridNumbers(listOf("1", "2", "4"), 2))
        assertEquals(listOf("1"), gridNumbers(emptyList(), 1))
        assertEquals(listOf("11", "12"), gridNumbers(listOf("10", "3.1"), 2))
    }

    @Test
    fun neighborsFollowGeometry() {
        val grid = uniform(2, 2)
        assertEquals(1, neighborCell(grid, 0, GridMove.RIGHT))
        assertEquals(2, neighborCell(grid, 0, GridMove.DOWN))
        assertEquals(-1, neighborCell(grid, 0, GridMove.UP))
        assertEquals(-1, neighborCell(grid, 1, GridMove.RIGHT))
        assertEquals(1, neighborCell(bigPlusFive, 0, GridMove.RIGHT))
        assertEquals(3, neighborCell(bigPlusFive, 0, GridMove.DOWN))
        assertEquals(0, neighborCell(bigPlusFive, 4, GridMove.UP))
        assertEquals(0, neighborCell(bigPlusFive, 2, GridMove.LEFT))
    }

    @Test
    fun gridKeysAreRecognized() {
        val key = gridChannelKey("abc")
        assertTrue(isGridKey(key))
        assertEquals("abc", gridIdOf(key))
        assertFalse(isGridKey(channelKey("p1", "abc")))
    }

    @Test
    fun gridRowsAreNotDeletedAsUnknownPlaylists() {
        val rows = listOf(
            ExistingChannel(1, channelKey("p1", "a"), "A", "1", ""),
            ExistingChannel(2, gridChannelKey("g"), "G", "2", ""),
        )
        val partition = partitionChannels(rows.filterNot { isGridKey(it.channelKey) }, setOf("p1"), emptySet())
        assertEquals(listOf(rows[0]), partition.sync["p1"])
        assertTrue(partition.delete.isEmpty())
    }
}
