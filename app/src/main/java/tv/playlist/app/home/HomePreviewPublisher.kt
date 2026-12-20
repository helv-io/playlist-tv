package tv.playlist.app.home

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.util.Log
import androidx.tvprovider.media.tv.PreviewChannel
import androidx.tvprovider.media.tv.PreviewChannelHelper
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat
import tv.playlist.app.MainActivity
import tv.playlist.app.m3u.M3uEntry
import tv.playlist.app.m3u.PlayLinks
import tv.playlist.app.m3u.channelKey
import tv.playlist.app.m3u.entryKeyOf
import tv.playlist.app.m3u.playlistIdOf
import tv.playlist.app.net.HttpRequest
import tv.playlist.app.net.JavaHttp
import tv.playlist.app.net.RequestHeaders
import tv.playlist.app.net.headersFor
import tv.playlist.app.net.readLimited
import tv.playlist.app.store.Playlist
import tv.playlist.app.store.label
import java.io.File
import java.net.URI

data class VisiblePlaylist(val playlist: Playlist, val entries: List<M3uEntry>)

class HomePreviewPublisher(private val context: Context) {
    private val helper = PreviewChannelHelper(context)
    private val resolver = context.contentResolver

    /** @return the first visible preview channel id, or 0 when there is none. */
    fun publish(visible: List<VisiblePlaylist>, keepIds: Set<String>): Long {
        val keep = keepIds.toSet()
        var firstId = 0L
        val existing = try {
            helper.allChannels
        } catch (_: Exception) {
            Log.w(TAG, "home row read failed")
            return 0L
        }
        for (channel in existing) {
            val playlistId = channel.internalProviderId
            if (playlistId == null || playlistId !in keep) {
                try {
                    helper.deletePreviewChannel(channel.id)
                } catch (_: Exception) {
                    Log.w(TAG, "home row remove failed")
                }
            }
        }
        val logo = appLogo()
        try {
            for (item in visible) {
                val channelId = upsertChannel(item.playlist, logo) ?: continue
                if (firstId == 0L) firstId = channelId
                upsertPrograms(item.playlist, channelId, item.entries)
            }
        } finally {
            logo.recycle()
        }
        if (firstId > 0) Log.i(TAG, "home row updated")
        return firstId
    }

    /** Points one program at a poster already stored on device. No playlist or image download. */
    fun updateArtwork(channelKey: String, artwork: Uri) {
        val playlistId = playlistIdOf(channelKey) ?: return
        val entryKey = entryKeyOf(channelKey) ?: return
        val channel = try {
            helper.allChannels.firstOrNull { it.internalProviderId == playlistId }
        } catch (_: Exception) {
            Log.w(TAG, "tile art update failed")
            return
        } ?: return
        val rows = try {
            loadPrograms(channel.id).filter { it.entryKey == entryKey }
        } catch (_: Exception) {
            Log.w(TAG, "tile art update failed")
            return
        }
        if (rows.isEmpty()) return
        TileAccess.grant(context, artwork)
        if (channelNeedsRebuild(channel.id)) {
            for (row in rows) replaceProgram(channel.id, row.programId, artwork)
            return
        }
        val program = clipArt(artwork)
        for (row in rows) {
            try {
                helper.updatePreviewProgram(row.programId, program)
                notifyArt(channel.id, row.programId)
            } catch (_: Exception) {
                Log.w(TAG, "tile art update failed")
            }
        }
    }

    private fun upsertChannel(playlist: Playlist, logo: Bitmap): Long? {
        val builder = PreviewChannel.Builder()
            .setDisplayName(playlist.label().take(80))
            .setAppLinkIntentUri(appLink())
            .setInternalProviderId(playlist.id)
            .setLogo(logo)
        val channel = try {
            builder.build()
        } catch (_: Exception) {
            return null
        }
        val matches = helper.allChannels.filter { it.internalProviderId == playlist.id }
        return try {
            if (matches.isEmpty()) {
                val id = helper.publishChannel(channel)
                if (id <= 0) null else id
            } else {
                val id = matches.first().id
                helper.updatePreviewChannel(id, channel)
                matches.drop(1).forEach { helper.deletePreviewChannel(it.id) }
                id
            }
        } catch (_: Exception) {
            Log.w(TAG, "home row write failed")
            null
        }
    }

    private fun upsertPrograms(playlist: Playlist, channelId: Long, entries: List<M3uEntry>) {
        val desired = entries.map {
            PreviewEntry(
                entryKey = it.key,
                title = it.name,
                number = it.number.orEmpty(),
                group = it.group,
                logoUrl = it.logo,
            )
        }
        val stored = loadPrograms(channelId)
        val rebuild = channelNeedsRebuild(channelId)
        if (rebuild) {
            for (row in stored) {
                try {
                    helper.deletePreviewProgram(row.programId)
                } catch (_: Exception) {
                }
            }
            Log.i(TAG, "home programs replaced")
        }
        val diff = diffPreviewPrograms(if (rebuild) emptyList() else stored, desired)
        for (id in diff.delete) {
            try {
                helper.deletePreviewProgram(id)
            } catch (_: Exception) {
            }
        }
        for (entry in diff.insert) {
            val poster = posterFor(playlist, entry) ?: continue
            TileAccess.grant(context, poster.uri)
            try {
                val programId = helper.publishPreviewProgram(
                    program(channelId, playlist, entry, poster.uri, weight(desired, entry)),
                )
                notifyArt(channelId, programId)
            } catch (_: Exception) {
                Log.w(TAG, "home program insert failed")
            }
        }
        for ((programId, entry) in diff.update) {
            val poster = posterFor(playlist, entry) ?: continue
            TileAccess.grant(context, poster.uri)
            try {
                helper.updatePreviewProgram(programId, program(channelId, playlist, entry, poster.uri, weight(desired, entry)))
                notifyArt(channelId, programId)
            } catch (_: Exception) {
                Log.w(TAG, "home program update failed")
            }
        }
    }

    private fun notifyArt(channelId: Long, programId: Long) {
        if (programId > 0) {
            resolver.notifyChange(TvContractCompat.buildPreviewProgramUri(programId), null)
        }
        resolver.notifyChange(TvContractCompat.buildPreviewProgramsUriForChannel(channelId), null)
    }

    private fun weight(desired: List<PreviewEntry>, entry: PreviewEntry): Int {
        val index = desired.indexOfFirst { it.entryKey == entry.entryKey }.coerceAtLeast(0)
        return (desired.size - index).coerceAtLeast(1)
    }

    private fun program(
        channelId: Long,
        playlist: Playlist,
        entry: PreviewEntry,
        poster: Uri,
        weight: Int,
    ): PreviewProgram {
        val builder = PreviewProgram.Builder()
            .setChannelId(channelId)
            .setType(TvContractCompat.PreviewPrograms.TYPE_CLIP)
            .setLive(false)
            .setTitle(entry.title.ifBlank { entry.entryKey }.take(80))
            .setPosterArtUri(poster)
            .setThumbnailUri(poster)
            .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
            .setThumbnailAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
            .setIntentUri(Uri.parse(PlayLinks.encode(channelKey(playlist.id, entry.entryKey))))
            .setInternalProviderId(entry.entryKey)
            .setContentId(channelKey(playlist.id, entry.entryKey))
            .setWeight(weight)
        if (entry.group.isNotBlank()) builder.setDescription(entry.group.take(120))
        return builder.build()
    }

    /** Poster-only values. Used when the row is already a clip, so type and live stay as inserted. */
    private fun clipArt(poster: Uri): PreviewProgram {
        return PreviewProgram.Builder()
            .setPosterArtUri(poster)
            .setThumbnailUri(poster)
            .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
            .setThumbnailAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
            .build()
    }

    private fun channelNeedsRebuild(channelId: Long): Boolean {
        val uri = TvContractCompat.buildPreviewProgramsUriForChannel(channelId)
        val projection = arrayOf(
            TvContractCompat.PreviewPrograms.COLUMN_TYPE,
            TvContractCompat.PreviewPrograms.COLUMN_LIVE,
        )
        val clip = TvContractCompat.PreviewPrograms.TYPE_CLIP
        return try {
            resolver.query(uri, projection, null, null, null)?.use { cursor ->
                val typeCol = cursor.getColumnIndex(TvContractCompat.PreviewPrograms.COLUMN_TYPE)
                val liveCol = cursor.getColumnIndex(TvContractCompat.PreviewPrograms.COLUMN_LIVE)
                while (cursor.moveToNext()) {
                    val type = if (typeCol >= 0 && !cursor.isNull(typeCol)) cursor.getInt(typeCol) else -1
                    val live = if (liveCol >= 0 && !cursor.isNull(liveCol)) cursor.getInt(liveCol) else 0
                    if (type != clip || live != 0) return true
                }
                false
            } ?: false
        } catch (_: Exception) {
            false
        }
    }

    private fun replaceProgram(channelId: Long, programId: Long, artwork: Uri) {
        val seed = readSeed(programId) ?: return
        try {
            helper.deletePreviewProgram(programId)
        } catch (_: Exception) {
            Log.w(TAG, "tile art update failed")
            return
        }
        val builder = PreviewProgram.Builder()
            .setChannelId(channelId)
            .setType(TvContractCompat.PreviewPrograms.TYPE_CLIP)
            .setLive(false)
            .setTitle(seed.title)
            .setPosterArtUri(artwork)
            .setThumbnailUri(artwork)
            .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
            .setThumbnailAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
            .setInternalProviderId(seed.entryKey)
            .setWeight(seed.weight)
        if (seed.intent.isNotEmpty()) builder.setIntentUri(Uri.parse(seed.intent))
        if (seed.contentId.isNotEmpty()) builder.setContentId(seed.contentId)
        if (seed.description.isNotEmpty()) builder.setDescription(seed.description)
        try {
            val id = helper.publishPreviewProgram(builder.build())
            notifyArt(channelId, id)
        } catch (_: Exception) {
            Log.w(TAG, "tile art update failed")
        }
    }

    private data class Seed(
        val entryKey: String,
        val title: String,
        val description: String,
        val intent: String,
        val contentId: String,
        val weight: Int,
    )

    private fun readSeed(programId: Long): Seed? {
        val uri = TvContractCompat.buildPreviewProgramUri(programId)
        val projection = arrayOf(
            TvContractCompat.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID,
            TvContractCompat.PreviewPrograms.COLUMN_TITLE,
            TvContractCompat.PreviewPrograms.COLUMN_SHORT_DESCRIPTION,
            TvContractCompat.PreviewPrograms.COLUMN_INTENT_URI,
            TvContractCompat.PreviewPrograms.COLUMN_CONTENT_ID,
            TvContractCompat.PreviewPrograms.COLUMN_WEIGHT,
        )
        return try {
            resolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return null
                fun text(column: String): String {
                    val index = cursor.getColumnIndex(column)
                    return if (index >= 0 && !cursor.isNull(index)) cursor.getString(index).orEmpty() else ""
                }
                val weightCol = cursor.getColumnIndex(TvContractCompat.PreviewPrograms.COLUMN_WEIGHT)
                val weight = if (weightCol >= 0 && !cursor.isNull(weightCol)) cursor.getInt(weightCol) else 1
                Seed(
                    entryKey = text(TvContractCompat.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID),
                    title = text(TvContractCompat.PreviewPrograms.COLUMN_TITLE),
                    description = text(TvContractCompat.PreviewPrograms.COLUMN_SHORT_DESCRIPTION),
                    intent = text(TvContractCompat.PreviewPrograms.COLUMN_INTENT_URI),
                    contentId = text(TvContractCompat.PreviewPrograms.COLUMN_CONTENT_ID),
                    weight = weight,
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private data class Poster(val name: String, val uri: Uri)

    private fun posterFor(playlist: Playlist, entry: PreviewEntry): Poster? {
        if (playlist.useLastFrame) {
            val frame = FramePoster.existing(context, playlist.id, entry.entryKey)
            if (frame != null) return Poster(frame.lastPathSegment ?: "frame.jpg", frame)
        }
        val name = posterFileName(playlist.id, entry.entryKey, entry.title, entry.number, entry.logoUrl)
        val file = File(TileProvider.posterDir(context), name)
        if (!file.isFile) {
            val bitmap = logoBitmap(playlist, entry.logoUrl) ?: drawChannelTile(entry.title, entry.number)
            try {
                writePng(bitmap, file)
            } catch (_: Exception) {
                bitmap.recycle()
                return null
            }
            bitmap.recycle()
        }
        return Poster(name, TileProvider.uriFor(name))
    }

    private fun logoBitmap(playlist: Playlist, logoUrl: String?): Bitmap? {
        if (logoUrl.isNullOrBlank()) return null
        return try {
            val host = try {
                URI(playlist.url).host ?: ""
            } catch (_: Exception) {
                ""
            }
            val headers = RequestHeaders.forTarget(URI(logoUrl), host, headersFor(playlist))
            val opened = JavaHttp.open(
                HttpRequest(url = logoUrl, headers = headers, connectTimeoutMs = 5_000, readTimeoutMs = 5_000),
            )
            opened.use { http ->
                val bytes = readLimited(http.stream, 1_048_576) ?: return null
                val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
                val cropped = centerCrop16x9(decoded)
                if (cropped != decoded) decoded.recycle()
                cropped
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun loadPrograms(channelId: Long): List<StoredPreviewProgram> {
        val uri = TvContractCompat.buildPreviewProgramsUriForChannel(channelId)
        val projection = arrayOf(
            TvContractCompat.PreviewPrograms._ID,
            TvContractCompat.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID,
        )
        val out = ArrayList<StoredPreviewProgram>()
        resolver.query(uri, projection, null, null, null)?.use { cursor ->
            val id = cursor.getColumnIndexOrThrow(TvContractCompat.PreviewPrograms._ID)
            val key = cursor.getColumnIndexOrThrow(TvContractCompat.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID)
            while (cursor.moveToNext()) {
                out += StoredPreviewProgram(cursor.getLong(id), cursor.getString(key).orEmpty())
            }
        }
        return out
    }

    private fun appLink(): Uri {
        val intent = Intent(Intent.ACTION_MAIN).setClass(context, MainActivity::class.java)
        return Uri.parse(intent.toUri(Intent.URI_INTENT_SCHEME))
    }

    private fun appLogo(): Bitmap {
        val drawable = context.getDrawable(context.applicationInfo.icon)
        val size = 320
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            canvas.drawBitmap(drawable.bitmap, null, android.graphics.Rect(0, 0, size, size), null)
        } else if (drawable != null) {
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
        } else {
            canvas.drawColor(0xFF101318.toInt())
        }
        return bitmap
    }

    companion object {
        private const val TAG = "PlaylistTV"
    }
}
