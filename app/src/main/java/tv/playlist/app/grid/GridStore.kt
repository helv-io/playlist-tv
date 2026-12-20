package tv.playlist.app.grid

import android.content.Context
import android.util.Log
import org.json.JSONObject

/** Grids live next to the channel preferences, in the setup store. */
class GridStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun list(): List<Grid> {
        val raw = prefs.getString(KEY, "") ?: ""
        return try {
            GridCodec.decode(raw)
        } catch (_: IllegalArgumentException) {
            Log.w(TAG, "grid store discarded")
            emptyList()
        }
    }

    fun find(id: String): Grid? = list().firstOrNull { it.id == id }

    /** @return false when the store is full. */
    fun save(grid: Grid): Boolean {
        val current = list()
        val index = current.indexOfFirst { it.id == grid.id }
        val next = when {
            index >= 0 -> current.toMutableList().apply { this[index] = grid }
            current.size >= MAX_GRIDS -> return false
            else -> current + grid
        }
        prefs.edit().putString(KEY, GridCodec.encode(next)).apply()
        return true
    }

    fun delete(id: String) {
        prefs.edit().putString(KEY, GridCodec.encode(list().filterNot { it.id == id })).apply()
    }

    companion object {
        private const val PREFS = "setup"
        private const val KEY = "grids"
        private const val TAG = "PlaylistTV"

        @Volatile private var cached: GridLayouts? = null

        fun layoutsJson(context: Context): String =
            context.assets.open("layouts.json").bufferedReader().use { it.readText() }

        fun layouts(context: Context): GridLayouts {
            cached?.let { return it }
            val root = JSONObject(layoutsJson(context))
            val list = root.getJSONArray("layouts")
            val out = ArrayList<GridLayout>()
            for (i in 0 until list.length()) {
                val item = list.getJSONObject(i)
                val cells = item.getJSONArray("cells")
                out += GridLayout(
                    id = item.getString("id"),
                    label = item.getString("label"),
                    cols = item.getInt("cols"),
                    rows = item.getInt("rows"),
                    cells = List(cells.length()) { c ->
                        val r = cells.getJSONArray(c)
                        CellRect(r.getInt(0), r.getInt(1), r.getInt(2), r.getInt(3))
                    },
                )
            }
            return GridLayouts(root.optString("default"), out).also { cached = it }
        }
    }
}
