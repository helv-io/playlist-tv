package tv.playlist.app.grid

import tv.playlist.app.m3u.channelKey
import tv.playlist.app.m3u.entryKeyOf
import tv.playlist.app.m3u.playlistIdOf
import java.net.URLDecoder
import java.net.URLEncoder

/** One cell of a layout, in grid units of `cols` x `rows`. */
data class CellRect(val x: Int, val y: Int, val w: Int, val h: Int)

data class GridLayout(
    val id: String,
    val label: String,
    val cols: Int,
    val rows: Int,
    val cells: List<CellRect>,
)

data class GridLayouts(val defaultId: String, val layouts: List<GridLayout>) {
    fun find(id: String?): GridLayout? = layouts.firstOrNull { it.id == id }
    fun orDefault(id: String?): GridLayout? = find(id) ?: find(defaultId) ?: layouts.firstOrNull()
}

/** A grid channel. `cells` holds one channel key per layout cell; "" is an empty cell. */
data class Grid(
    val id: String,
    val name: String,
    val layout: String,
    val cells: List<String>,
)

/** Grid channels use a reserved playlist id, so their keys never match a playlist. */
const val GRID_PLAYLIST_ID = "@grid"
const val MAX_GRIDS = 20

fun gridChannelKey(gridId: String): String = channelKey(GRID_PLAYLIST_ID, gridId)

fun isGridKey(key: String?): Boolean = key != null && playlistIdOf(key) == GRID_PLAYLIST_ID

fun gridIdOf(key: String): String? = if (isGridKey(key)) entryKeyOf(key) else null

fun fitCells(cells: List<String>, count: Int): List<String> = List(count) { cells.getOrNull(it).orEmpty() }

/**
 * Which cells get a live decoder. Filled cells go live in order until the
 * budget runs out; the rest show stills. A filled focused cell always plays,
 * taking the slot of the last live cell when the budget is full.
 */
fun liveCells(cells: List<String>, budget: Int, focus: Int = -1): List<Boolean> {
    val live = BooleanArray(cells.size)
    var used = 0
    var last = -1
    for (i in cells.indices) {
        if (cells[i].isNotEmpty() && used < budget) {
            live[i] = true
            used++
            last = i
        }
    }
    if (focus in cells.indices && cells[focus].isNotEmpty() && !live[focus] && budget > 0) {
        if (last >= 0) live[last] = false
        live[focus] = true
    }
    return live.toList()
}

/** Grid channels take numbers after the highest playlist number, skipping any in use. */
fun gridNumbers(used: Collection<String>, count: Int): List<String> {
    val taken = used.toHashSet()
    var next = used.mapNotNull { it.substringBefore('.').toIntOrNull() }.maxOrNull() ?: 0
    return List(count) {
        do {
            next++
        } while (next.toString() in taken)
        next.toString()
    }
}

enum class GridMove { LEFT, RIGHT, UP, DOWN }

/** Nearest cell in a direction, by cell centers; -1 at the edge. */
fun neighborCell(layout: GridLayout, from: Int, move: GridMove): Int {
    val a = layout.cells.getOrNull(from) ?: return -1
    val ax = a.x * 2 + a.w
    val ay = a.y * 2 + a.h
    var best = -1
    var bestScore = Int.MAX_VALUE
    layout.cells.forEachIndexed { index, r ->
        if (index == from) return@forEachIndexed
        val ok = when (move) {
            GridMove.RIGHT -> r.x >= a.x + a.w
            GridMove.LEFT -> r.x + r.w <= a.x
            GridMove.DOWN -> r.y >= a.y + a.h
            GridMove.UP -> r.y + r.h <= a.y
        }
        if (!ok) return@forEachIndexed
        val dx = kotlin.math.abs(r.x * 2 + r.w - ax)
        val dy = kotlin.math.abs(r.y * 2 + r.h - ay)
        val sideways = move == GridMove.LEFT || move == GridMove.RIGHT
        // A cell that shares rows (or columns) with the current one wins over a diagonal one.
        val overlaps = if (sideways) r.y < a.y + a.h && a.y < r.y + r.h else r.x < a.x + a.w && a.x < r.x + r.w
        val score = (if (overlaps) 0 else 1_000) + if (sideways) dx * 4 + dy else dy * 4 + dx
        if (score < bestScore) {
            bestScore = score
            best = index
        }
    }
    return best
}

object GridCodec {
    private val idPattern = Regex("""[A-Za-z0-9._-]{1,80}""")

    fun validId(id: String): Boolean = idPattern.matches(id)

    fun encode(grids: List<Grid>): String {
        val out = StringBuilder("g1\n")
        for (grid in grids) {
            require(validId(grid.id)) { "grid store is corrupt" }
            out.append("g ")
                .append(enc(grid.id)).append(' ')
                .append(enc(grid.name)).append(' ')
                .append(enc(grid.layout)).append(' ')
                .append(grid.cells.size)
            for (cell in grid.cells) out.append(' ').append(enc(cell))
            out.append('\n')
        }
        return out.toString()
    }

    fun decode(raw: String): List<Grid> {
        if (raw.isBlank()) return emptyList()
        val lines = raw.split('\n').filter { it.isNotEmpty() }
        require(lines.firstOrNull() == "g1") { "grid store is corrupt" }
        return lines.drop(1).map { line ->
            val parts = line.split(' ')
            require(parts.size >= 5 && parts[0] == "g") { "grid store is corrupt" }
            val count = parts[4].toIntOrNull() ?: throw IllegalArgumentException("grid store is corrupt")
            require(parts.size == 5 + count) { "grid store is corrupt" }
            val grid = Grid(
                id = dec(parts[1]),
                name = dec(parts[2]),
                layout = dec(parts[3]),
                cells = parts.drop(5).map { dec(it) },
            )
            require(validId(grid.id)) { "grid store is corrupt" }
            grid
        }
    }

    private fun enc(value: String): String =
        if (value.isEmpty()) EMPTY else URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun dec(value: String): String =
        if (value == EMPTY) "" else URLDecoder.decode(value, Charsets.UTF_8.name())

    // URLEncoder always escapes "~", so a bare one never collides with a value.
    private const val EMPTY = "~"
}

/** The phone sends a partial grid; fields it leaves out keep their saved values. */
data class GridInput(
    val id: String?,
    val name: String?,
    val layout: String?,
    val cells: List<String>?,
)

fun normalizeGrid(input: GridInput, previous: Grid?, layouts: GridLayouts, newId: () -> String): Grid {
    val name = (input.name ?: previous?.name ?: "").trim()
    if (name.length > 80) throw IllegalArgumentException("That value is too long.")
    val layoutId = input.layout?.takeIf { it.isNotBlank() } ?: previous?.layout
    val layout = if (layoutId == null) layouts.orDefault(null) else layouts.find(layoutId)
    layout ?: throw IllegalArgumentException("Pick a layout.")
    val cells = fitCells(input.cells ?: previous?.cells ?: emptyList(), layout.cells.size)
    if (cells.any { it.length > 400 }) throw IllegalArgumentException("That value is too long.")
    val id = input.id?.takeIf { it.isNotBlank() } ?: previous?.id ?: newId()
    if (!GridCodec.validId(id)) throw IllegalArgumentException("That value is too long.")
    return Grid(id = id, name = name.ifEmpty { "Grid" }, layout = layout.id, cells = cells)
}
