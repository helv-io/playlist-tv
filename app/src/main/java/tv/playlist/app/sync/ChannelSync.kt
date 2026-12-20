package tv.playlist.app.sync

import android.content.ComponentName
import android.content.ContentUris
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.tv.TvContract
import android.util.Log
import tv.playlist.app.PlaylistTvInputService
import tv.playlist.app.grid.GRID_PLAYLIST_ID
import tv.playlist.app.grid.GridStore
import tv.playlist.app.grid.gridChannelKey
import tv.playlist.app.grid.gridNumbers
import tv.playlist.app.grid.isGridKey
import tv.playlist.app.home.HomePreviewPublisher
import tv.playlist.app.home.VisiblePlaylist
import tv.playlist.app.m3u.ChannelDiff
import tv.playlist.app.m3u.ExistingChannel
import tv.playlist.app.m3u.M3uParser
import tv.playlist.app.m3u.PlannedChannel
import tv.playlist.app.m3u.channelKey
import tv.playlist.app.m3u.diffChannels
import tv.playlist.app.m3u.partitionChannels
import tv.playlist.app.m3u.planPlaylist
import tv.playlist.app.net.HttpRequest
import tv.playlist.app.net.JavaHttp
import tv.playlist.app.net.RequestHeaders
import tv.playlist.app.net.headersFor
import tv.playlist.app.net.readLimited
import tv.playlist.app.player.bitmapSampleSize
import tv.playlist.app.store.LogoMeta
import tv.playlist.app.store.Playlist
import tv.playlist.app.store.PlaylistStore
import tv.playlist.app.store.StreamCache
import tv.playlist.app.store.label
import java.io.IOException
import java.net.URI
import java.util.zip.CRC32

data class SyncReport(
    val summary: String,
    val problem: Boolean,
    val retry: Boolean,
    val channelCount: Int,
    val homeChannelId: Long = 0,
)

class ChannelSync(context: Context) {
    private val app = context.applicationContext
    private val resolver: ContentResolver = app.contentResolver
    private val store = PlaylistStore(app)
    private val cache = StreamCache(app)
    private val logos = LogoMeta(app)

    fun sync(includePlaceholders: Boolean): SyncReport = synchronized(lock) {
        val inputId = tvInputId(app)
        val configured = store.list()
        if (configured.isEmpty()) {
            deleteChannels(queryChannels(inputId))
            val homeId = updateHome(emptyList(), emptySet())
            return SyncReport("No playlists", problem = false, retry = false, channelCount = 0, homeChannelId = homeId)
        }
        val playlists = configured.filter { includePlaceholders || !it.isPlaceholder() }
        if (playlists.isEmpty()) {
            val count = queryChannels(inputId).size
            val homeId = updateHome(emptyList(), configured.filter { it.showOnHome }.map { it.id }.toSet())
            return SyncReport("Set a playlist URL", problem = false, retry = false, channelCount = count, homeChannelId = homeId)
        }

        val failed = HashSet<String>()
        val skipped = configured.map { it.id }.toSet() - playlists.map { it.id }.toSet()
        val entriesByPlaylist = HashMap<String, List<tv.playlist.app.m3u.M3uEntry>>()
        val messages = ArrayList<String>()
        for (playlist in playlists) {
            try {
                val text = tv.playlist.app.net.PlaylistClient().fetchText(playlist)
                val entries = M3uParser.parse(text, playlist.url)
                entriesByPlaylist[playlist.id] = entries
                messages += "${playlist.label()}: ${entries.size} channels"
                val keys = entries.map { channelKey(playlist.id, it.key) }.toSet()
                if (playlist.cacheStreams) {
                    cache.retain(playlist.id, keys)
                    for (entry in entries) cache.put(channelKey(playlist.id, entry.key), entry.url)
                } else {
                    cache.clearPlaylist(playlist.id)
                }
            } catch (e: tv.playlist.app.net.PlaylistFetchException) {
                failed += playlist.id
                messages += "${playlist.label()}: ${e.message}"
            }
        }

        val existing = try {
            queryChannels(inputId)
        } catch (_: Exception) {
            return SyncReport("Could not read channels", problem = true, retry = true, channelCount = 0)
        }
        val gridRows = existing.filter { isGridKey(it.channelKey) }
        val partition = partitionChannels(
            existing = existing.filterNot { isGridKey(it.channelKey) },
            syncPlaylistIds = entriesByPlaylist.keys,
            leavePlaylistIds = failed + skipped,
        )
        val logoJobs = ArrayList<LogoJob>()
        try {
            for ((playlistId, rows) in partition.sync) {
                val playlist = playlists.first { it.id == playlistId }
                val desired = planPlaylist(playlistId, entriesByPlaylist.getValue(playlistId))
                apply(inputId, diffChannels(rows, desired), playlist, logoJobs)
            }
            deleteChannels(partition.delete)
        } catch (_: Exception) {
            messages += "Could not write channels"
        }
        val grids = try {
            syncGrids(inputId, gridRows)
        } catch (_: Exception) {
            messages += "Could not write grids"
            emptyList()
        }

        var guideError = false
        for (row in queryChannels(inputId)) {
            try {
                upsertProgram(row.rowId, row.displayName)
            } catch (_: Exception) {
                guideError = true
            }
        }
        if (guideError) messages += "Could not write the guide"
        downloadLogos(logoJobs)
        val visible = configured
            .filter { it.showOnHome && it.id in entriesByPlaylist }
            .map { VisiblePlaylist(it, entriesByPlaylist.getValue(it.id)) }
        val gridRow = if (visible.isNotEmpty() && grids.isNotEmpty()) listOf(gridHomeRow(grids)) else emptyList()
        val keep = configured.filter { it.showOnHome }.map { it.id }.toSet() + gridRow.map { it.playlist.id }
        val homeId = updateHome(visible + gridRow, keep)
        val count = queryChannels(inputId).size
        val problem = failed.isNotEmpty() || messages.any { it.startsWith("Could not") }
        val summary = if (messages.isEmpty()) "No channels" else messages.joinToString("\n")
        Log.i(TAG, summary.replace('\n', ' '))
        SyncReport(
            summary,
            problem,
            retry = failed.size == playlists.size && failed.isNotEmpty(),
            count,
            homeChannelId = homeId,
        )
    }

    /** Grid channels number on after the playlist channels. Returns the grids as planned. */
    private fun syncGrids(inputId: String, rows: List<ExistingChannel>): List<PlannedChannel> {
        val grids = GridStore(app).list()
        val used = queryChannels(inputId).filterNot { isGridKey(it.channelKey) }.map { it.displayNumber }
        val numbers = gridNumbers(used, grids.size)
        val desired = grids.mapIndexed { index, grid ->
            PlannedChannel(
                playlistId = GRID_PLAYLIST_ID,
                entryKey = grid.id,
                channelKey = gridChannelKey(grid.id),
                displayName = grid.name,
                displayNumber = numbers[index],
                group = GRID_GROUP,
                logoUrl = null,
            )
        }
        val diff = diffChannels(rows, desired)
        for (row in diff.deletes) deleteChannel(row)
        for (channel in diff.inserts) insertChannel(inputId, channel)
        for (update in diff.updates) updateChannel(update.rowId, update.channel)
        return desired
    }

    private fun gridHomeRow(grids: List<PlannedChannel>): VisiblePlaylist {
        val holder = Playlist(
            id = GRID_PLAYLIST_ID,
            name = GRID_GROUP,
            url = "",
            cacheStreams = false,
            username = "",
            password = "",
            showOnHome = true,
            headers = emptyList(),
            useLastFrame = false,
        )
        val entries = grids.map {
            tv.playlist.app.m3u.M3uEntry(
                key = it.entryKey,
                name = it.displayName,
                group = GRID_GROUP,
                logo = null,
                number = it.displayNumber,
                url = "",
            )
        }
        return VisiblePlaylist(holder, entries)
    }

    private fun updateHome(visible: List<VisiblePlaylist>, keepIds: Set<String>): Long {
        return try {
            HomePreviewPublisher(app).publish(visible, keepIds)
        } catch (_: Exception) {
            Log.w(TAG, "home row update failed")
            0L
        }
    }

    private fun apply(
        inputId: String,
        diff: ChannelDiff,
        playlist: Playlist,
        logoJobs: MutableList<LogoJob>,
    ) {
        for (row in diff.deletes) deleteChannel(row)
        for (channel in diff.inserts) {
            val id = insertChannel(inputId, channel)
            logoJobs += LogoJob(id, channel, playlist)
        }
        for (update in diff.updates) {
            updateChannel(update.rowId, update.channel)
            logoJobs += LogoJob(update.rowId, update.channel, playlist)
        }
        for ((rowId, channel) in diff.unchanged) {
            logoJobs += LogoJob(rowId, channel, playlist)
        }
    }

    private fun insertChannel(inputId: String, channel: PlannedChannel): Long {
        val values = channelValues(inputId, channel, includeIds = true)
        val uri = try {
            resolver.insert(TvContract.Channels.CONTENT_URI, values)
        } catch (_: Exception) {
            values.remove(TvContract.Channels.COLUMN_BROWSABLE)
            values.remove(TvContract.Channels.COLUMN_SEARCHABLE)
            resolver.insert(TvContract.Channels.CONTENT_URI, values)
        } ?: throw IOException("insert")
        return try {
            ContentUris.parseId(uri)
        } catch (_: Exception) {
            uri.lastPathSegment?.toLongOrNull() ?: throw IOException("id")
        }
    }

    private fun updateChannel(rowId: Long, channel: PlannedChannel) {
        resolver.update(TvContract.buildChannelUri(rowId), channelValues(null, channel, includeIds = false), null, null)
    }

    private fun channelValues(inputId: String?, channel: PlannedChannel, includeIds: Boolean): ContentValues {
        return ContentValues().apply {
            if (inputId != null) put(TvContract.Channels.COLUMN_INPUT_ID, inputId)
            put(TvContract.Channels.COLUMN_DISPLAY_NAME, channel.displayName)
            put(TvContract.Channels.COLUMN_DISPLAY_NUMBER, channel.displayNumber)
            put(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID, channel.channelKey)
            put(TvContract.Channels.COLUMN_DESCRIPTION, channel.group)
            put(TvContract.Channels.COLUMN_NETWORK_AFFILIATION, channel.group)
            put(TvContract.Channels.COLUMN_TYPE, TvContract.Channels.TYPE_OTHER)
            put(TvContract.Channels.COLUMN_SERVICE_TYPE, TvContract.Channels.SERVICE_TYPE_AUDIO_VIDEO)
            if (includeIds) {
                put(TvContract.Channels.COLUMN_ORIGINAL_NETWORK_ID, stableInt(channel.channelKey))
                put(TvContract.Channels.COLUMN_TRANSPORT_STREAM_ID, 1)
                put(TvContract.Channels.COLUMN_SERVICE_ID, stableInt(channel.entryKey))
            }
            put(TvContract.Channels.COLUMN_BROWSABLE, 1)
            put(TvContract.Channels.COLUMN_SEARCHABLE, 1)
        }
    }

    private fun deleteChannels(rows: List<ExistingChannel>) {
        for (row in rows) deleteChannel(row)
    }

    private fun deleteChannel(row: ExistingChannel) {
        resolver.delete(TvContract.buildChannelUri(row.rowId), null, null)
        cache.remove(row.channelKey)
        logos.remove(row.channelKey)
    }

    private fun queryChannels(inputId: String): List<ExistingChannel> {
        val uri = TvContract.buildChannelsUriForInput(inputId)
        val projection = arrayOf(
            TvContract.Channels._ID,
            TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID,
            TvContract.Channels.COLUMN_DISPLAY_NAME,
            TvContract.Channels.COLUMN_DISPLAY_NUMBER,
            TvContract.Channels.COLUMN_DESCRIPTION,
        )
        val out = ArrayList<ExistingChannel>()
        resolver.query(uri, projection, null, null, null)?.use { cursor ->
            val id = cursor.getColumnIndexOrThrow(TvContract.Channels._ID)
            val key = cursor.getColumnIndexOrThrow(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID)
            val name = cursor.getColumnIndexOrThrow(TvContract.Channels.COLUMN_DISPLAY_NAME)
            val number = cursor.getColumnIndexOrThrow(TvContract.Channels.COLUMN_DISPLAY_NUMBER)
            val group = cursor.getColumnIndexOrThrow(TvContract.Channels.COLUMN_DESCRIPTION)
            while (cursor.moveToNext()) {
                out += ExistingChannel(
                    rowId = cursor.getLong(id),
                    channelKey = cursor.getString(key).orEmpty(),
                    displayName = cursor.getString(name).orEmpty(),
                    displayNumber = cursor.getString(number).orEmpty(),
                    group = cursor.getString(group).orEmpty(),
                )
            }
        } ?: throw IOException("query")
        return out
    }

    private fun upsertProgram(channelId: Long, title: String) {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put(TvContract.Programs.COLUMN_CHANNEL_ID, channelId)
            put(TvContract.Programs.COLUMN_TITLE, title)
            put(TvContract.Programs.COLUMN_SHORT_DESCRIPTION, "Live")
            put(TvContract.Programs.COLUMN_START_TIME_UTC_MILLIS, now - 3_600_000L)
            put(TvContract.Programs.COLUMN_END_TIME_UTC_MILLIS, now + 14L * 24 * 60 * 60 * 1000L)
        }
        val uri = TvContract.buildProgramsUriForChannel(channelId)
        val ids = ArrayList<Long>()
        resolver.query(uri, arrayOf(TvContract.Programs._ID), null, null, null)?.use { cursor ->
            val id = cursor.getColumnIndexOrThrow(TvContract.Programs._ID)
            while (cursor.moveToNext()) ids += cursor.getLong(id)
        }
        if (ids.isEmpty()) {
            resolver.insert(TvContract.Programs.CONTENT_URI, values)
        } else {
            resolver.update(TvContract.buildProgramUri(ids[0]), values, null, null)
            for (extra in ids.drop(1)) resolver.delete(TvContract.buildProgramUri(extra), null, null)
        }
    }

    private fun downloadLogos(jobs: List<LogoJob>) {
        val deadline = System.nanoTime() + 20_000_000_000L
        for (job in jobs) {
            if (System.nanoTime() > deadline) break
            val logo = job.channel.logoUrl
            if (logo.isNullOrBlank()) {
                logos.remove(job.channel.channelKey)
                continue
            }
            if (logos.get(job.channel.channelKey) == logo) continue
            try {
                val playlistHost = URI(job.playlist.url).host ?: ""
                val filtered = RequestHeaders.forTarget(URI(logo), playlistHost, headersFor(job.playlist))
                val opened = JavaHttp.open(
                    HttpRequest(url = logo, headers = filtered, connectTimeoutMs = 5_000, readTimeoutMs = 5_000),
                )
                opened.use { http ->
                    val bytes = readLimited(http.stream, 1_048_576) ?: return@use
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    if (bounds.outWidth <= 0) return@use
                    val options = BitmapFactory.Options().apply {
                        inSampleSize = bitmapSampleSize(bounds.outWidth, bounds.outHeight, 256)
                    }
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return@use
                    try {
                        resolver.openOutputStream(TvContract.buildChannelLogoUri(job.rowId))?.use { out ->
                            bitmap.compress(Bitmap.CompressFormat.PNG, 90, out)
                        }
                        logos.put(job.channel.channelKey, logo)
                    } finally {
                        bitmap.recycle()
                    }
                }
            } catch (_: Exception) {
                Log.w(TAG, "logo failed for ${job.channel.displayName}")
            }
        }
    }

    private fun stableInt(key: String): Int {
        val crc = CRC32()
        crc.update(key.toByteArray(Charsets.UTF_8))
        val value = (crc.value and 0x7FFFFFFF).toInt()
        return if (value == 0) 1 else value
    }

    private data class LogoJob(val rowId: Long, val channel: PlannedChannel, val playlist: Playlist)

    companion object {
        private val lock = Any()
        private const val TAG = "PlaylistTV"
        private const val GRID_GROUP = "Grids"

        fun tvInputId(context: Context): String {
            return TvContract.buildInputId(ComponentName(context, PlaylistTvInputService::class.java))
        }
    }
}

private fun Playlist.isPlaceholder(): Boolean = tv.playlist.app.m3u.isPlaceholderUrl(url)
