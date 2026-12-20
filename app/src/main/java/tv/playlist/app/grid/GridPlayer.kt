package tv.playlist.app.grid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.tv.TvContract
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import tv.playlist.app.PlayerChrome
import tv.playlist.app.R
import tv.playlist.app.home.FramePoster
import tv.playlist.app.m3u.M3uParser
import tv.playlist.app.m3u.channelKey
import tv.playlist.app.m3u.entryKeyOf
import tv.playlist.app.m3u.playlistIdOf
import tv.playlist.app.net.HttpRequest
import tv.playlist.app.net.JavaHttp
import tv.playlist.app.net.PlaylistClient
import tv.playlist.app.net.RequestHeaders
import tv.playlist.app.net.headersFor
import tv.playlist.app.net.readLimited
import tv.playlist.app.player.PlaybackEngine
import tv.playlist.app.player.bitmapSampleSize
import tv.playlist.app.store.Playlist
import tv.playlist.app.store.PlaylistStore
import tv.playlist.app.sync.ChannelSync
import java.net.URI
import java.util.concurrent.Executors

enum class GridKey { LEFT, RIGHT, UP, DOWN, OK, BACK }

/** What a key did: handled here, or a channel change for the caller, or nothing. */
enum class GridKeyResult { HANDLED, CHANNEL_UP, CHANNEL_DOWN, NONE }

/**
 * Plays one grid channel into a single output surface. Up to the live budget,
 * filled cells each get their own PlaybackEngine, which reads the stream link
 * on tune like a normal channel. The other cells show a still that refreshes
 * every 10 seconds (the entry's tvg-logo, which for camera playlists is a
 * snapshot, or the last frame this app saved). All cells are muted; a cell
 * opened full screen plays its sound.
 *
 * `interactive` is the in-app player: a focus ring, and OK opens a cell full
 * screen. Live TV has no keys for the input, so it only plays the grid.
 */
class GridPlayer(context: Context, private val interactive: Boolean) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "playlist-grid-io").apply { isDaemon = true }
    }
    private val renderer = GridRenderer()

    private var layout: GridLayout? = null
    private var cells: List<String> = emptyList()
    private var surfaces = arrayOfNulls<Surface>(0)
    private var engines = arrayOfNulls<PlaybackEngine>(0)
    private var hasStill = BooleanArray(0)
    private var budget = 0
    private var focus = 0
    private var solo = -1
    private var volume = 1f
    private var gen = 0
    private var chromeAt = 0L
    private var logos: Map<String, String> = emptyMap()
    private var logosAt = 0L
    private var released = false

    private val stillTick = object : Runnable {
        override fun run() {
            refreshStills(onlyIdle = true)
            main.postDelayed(this, STILL_EVERY_MS)
        }
    }

    val isOpen: Boolean get() = layout != null
    val isSolo: Boolean get() = solo >= 0

    fun setOutput(surface: Surface?) = renderer.setOutput(surface)

    fun setVolume(value: Float) {
        volume = value
        applyVolumes()
    }

    fun open(grid: Grid) {
        close()
        val next = GridStore.layouts(app).orDefault(grid.layout) ?: return
        layout = next
        cells = fitCells(grid.cells, next.cells.size)
        surfaces = renderer.setLayout(next).toTypedArray<Surface?>()
        engines = arrayOfNulls(cells.size)
        hasStill = BooleanArray(cells.size)
        budget = GridBudget.liveMax(app)
        focus = cells.indexOfFirst { it.isNotEmpty() }.coerceAtLeast(0)
        solo = -1
        gen++
        val names = channelNames()
        cells.forEachIndexed { index, key ->
            renderer.setLabel(index, if (key.isEmpty()) "" else names[key] ?: app.getString(R.string.grid_missing))
        }
        renderer.setSolo(-1)
        renderer.setFocus(focus, interactive)
        showChrome()
        Log.i(TAG, "grid open ${next.id} cells ${cells.count { it.isNotEmpty() }} live max $budget")
        loadSavedFrames()
        assignLive()
        refreshStills(onlyIdle = false)
        main.postDelayed(stillTick, STILL_EVERY_MS)
    }

    fun close() {
        if (layout == null) return
        gen++
        main.removeCallbacks(stillTick)
        engines.forEach { it?.release() }
        engines = arrayOfNulls(0)
        surfaces = arrayOfNulls(0)
        layout = null
        cells = emptyList()
        solo = -1
        renderer.clear()
    }

    fun release() {
        if (released) return
        close()
        released = true
        renderer.release()
        io.shutdownNow()
    }

    fun showChrome() {
        chromeAt = SystemClock.uptimeMillis()
        renderer.showChrome()
    }

    fun key(key: GridKey): GridKeyResult {
        val grid = layout ?: return GridKeyResult.NONE
        if (solo >= 0) {
            return when (key) {
                GridKey.BACK -> {
                    solo = -1
                    renderer.setSolo(-1)
                    assignLive()
                    showChrome()
                    GridKeyResult.HANDLED
                }
                GridKey.OK, GridKey.LEFT, GridKey.RIGHT -> {
                    showChrome()
                    GridKeyResult.HANDLED
                }
                GridKey.UP -> GridKeyResult.CHANNEL_UP
                GridKey.DOWN -> GridKeyResult.CHANNEL_DOWN
            }
        }
        if (key == GridKey.BACK) return GridKeyResult.NONE
        if (key == GridKey.OK) {
            if (cells.getOrNull(focus).orEmpty().isNotEmpty()) {
                solo = focus
                renderer.setSolo(solo)
                assignLive()
            }
            showChrome()
            return GridKeyResult.HANDLED
        }
        // The first press only brings the labels and the focus ring back.
        val hidden = SystemClock.uptimeMillis() - chromeAt > PlayerChrome.LABEL_HIDE_DELAY_MS + PlayerChrome.LABEL_FADE_MS
        showChrome()
        if (hidden) return GridKeyResult.HANDLED
        val move = when (key) {
            GridKey.LEFT -> GridMove.LEFT
            GridKey.RIGHT -> GridMove.RIGHT
            GridKey.UP -> GridMove.UP
            else -> GridMove.DOWN
        }
        val next = neighborCell(grid, focus, move)
        if (next < 0) {
            return when (key) {
                GridKey.UP -> GridKeyResult.CHANNEL_UP
                GridKey.DOWN -> GridKeyResult.CHANNEL_DOWN
                else -> GridKeyResult.HANDLED
            }
        }
        focus = next
        renderer.setFocus(focus, interactive)
        return GridKeyResult.HANDLED
    }

    private fun assignLive() {
        val want = liveCells(cells, budget, solo)
        for (index in cells.indices) {
            if (want[index] && engines[index] == null) startCell(index)
            if (!want[index] && engines[index] != null) stopCell(index)
        }
        applyVolumes()
    }

    private fun startCell(index: Int) {
        val surface = surfaces.getOrNull(index) ?: return
        val token = gen
        lateinit var engine: PlaybackEngine
        engine = PlaybackEngine(app, decoderFallback = false) { available, reason ->
            if (token != gen || engines.getOrNull(index) !== engine) return@PlaybackEngine
            when {
                available -> renderer.setStatus(index, "")
                reason == PlaybackEngine.REASON_DECODER -> outOfDecoders(index)
                reason == PlaybackEngine.REASON_BUFFERING -> renderer.setStatus(index, app.getString(R.string.reconnecting))
                else -> renderer.setStatus(index, app.getString(R.string.tuning))
            }
        }
        engine.setVideoSizeListener { width, height, ratio -> renderer.setVideoSize(index, width, height, ratio) }
        engines[index] = engine
        engine.setVolume(if (index == solo) volume else 0f)
        engine.setSurface(surface)
        engine.tune(cells[index])
    }

    private fun stopCell(index: Int) {
        engines[index]?.release()
        engines[index] = null
        surfaces[index] = renderer.resetCell(index)
        renderer.setStatus(index, "")
    }

    /** The TV ran out of decoders: keep the cells that play and show this one as a still. */
    private fun outOfDecoders(index: Int) {
        val playing = engines.indices.count { it != index && engines[it] != null }
        Log.i(TAG, "grid decoder limit reached at ${playing + 1} live")
        budget = playing.coerceAtLeast(1)
        assignLive()
        if (engines[index] == null) refreshStill(index)
    }

    private fun applyVolumes() {
        engines.forEachIndexed { index, engine -> engine?.setVolume(if (index == solo) volume else 0f) }
    }

    private fun channelNames(): Map<String, String> {
        val out = HashMap<String, String>()
        try {
            val uri = TvContract.buildChannelsUriForInput(ChannelSync.tvInputId(app))
            val projection = arrayOf(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID, TvContract.Channels.COLUMN_DISPLAY_NAME)
            app.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val key = cursor.getString(0) ?: continue
                    out[key] = cursor.getString(1).orEmpty()
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    /** The last frame this app saved for each cell, so a grid is never blank while it connects. */
    private fun loadSavedFrames() {
        val token = gen
        val keys = cells.toList()
        io.execute {
            keys.forEachIndexed { index, key ->
                val playlistId = playlistIdOf(key) ?: return@forEachIndexed
                val entryKey = entryKeyOf(key) ?: return@forEachIndexed
                val uri = FramePoster.existing(app, playlistId, entryKey) ?: return@forEachIndexed
                val bitmap = try {
                    app.contentResolver.openInputStream(uri)?.use { decode(it.readBytes(), index) }
                } catch (_: Exception) {
                    null
                } ?: return@forEachIndexed
                main.post {
                    if (token != gen || hasStill.getOrNull(index) == true) bitmap.recycle() else renderer.setStill(index, bitmap)
                }
            }
        }
    }

    private fun refreshStills(onlyIdle: Boolean) {
        for (index in cells.indices) {
            if (cells[index].isEmpty()) continue
            if (onlyIdle && engines[index] != null) continue
            refreshStill(index)
        }
    }

    private fun refreshStill(index: Int) {
        val key = cells.getOrNull(index)?.takeIf { it.isNotEmpty() } ?: return
        val token = gen
        io.execute {
            if (token != gen) return@execute
            val bitmap = fetchStill(key, index) ?: return@execute
            main.post {
                if (token != gen) {
                    bitmap.recycle()
                    return@post
                }
                hasStill[index] = true
                renderer.setStill(index, bitmap)
            }
        }
    }

    /** Runs on io. Reads the cell's tvg-logo with the playlist's headers. */
    private fun fetchStill(key: String, index: Int): Bitmap? {
        val playlistId = playlistIdOf(key) ?: return null
        val playlist = PlaylistStore(app).find(playlistId) ?: return null
        val logo = logoFor(key, playlist, refresh = false) ?: return null
        return readImage(logo, playlist, index) ?: run {
            // Snapshot links can carry a short-lived signature; read the playlist again once.
            val fresh = logoFor(key, playlist, refresh = true) ?: return null
            if (fresh == logo) null else readImage(fresh, playlist, index)
        }
    }

    @Synchronized
    private fun logoFor(key: String, playlist: Playlist, refresh: Boolean): String? {
        val now = SystemClock.uptimeMillis()
        val stale = logosAt == 0L || refresh && now - logosAt > LOGO_REFRESH_MS
        if (stale) {
            try {
                val entries = M3uParser.parse(PlaylistClient().fetchText(playlist), playlist.url)
                val next = HashMap(logos)
                for (entry in entries) {
                    val logo = entry.logo ?: continue
                    next[channelKey(playlist.id, entry.key)] = logo
                }
                logos = next
                logosAt = now
            } catch (_: Exception) {
                if (logosAt == 0L) logosAt = now
            }
        }
        return logos[key]
    }

    private fun readImage(url: String, playlist: Playlist, index: Int): Bitmap? {
        return try {
            val host = URI(playlist.url).host ?: ""
            val headers = RequestHeaders.forTarget(URI(url), host, headersFor(playlist))
            JavaHttp.open(HttpRequest(url = url, headers = headers, connectTimeoutMs = 5_000, readTimeoutMs = 8_000)).use { http ->
                if (http.responseCode !in 200..299) return null
                val bytes = readLimited(http.stream, 8 * 1_048_576) ?: return null
                decode(bytes, index)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun decode(bytes: ByteArray, index: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val grid = layout ?: return null
        val rect = grid.cells.getOrNull(index) ?: return null
        val edge = maxOf(1920 * rect.w / grid.cols, 1080 * rect.h / grid.rows)
        val options = BitmapFactory.Options().apply {
            inSampleSize = bitmapSampleSize(bounds.outWidth, bounds.outHeight, edge)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    companion object {
        private const val TAG = "PlaylistTV"
        const val STILL_EVERY_MS = 10_000L
        private const val LOGO_REFRESH_MS = 60_000L
    }
}
