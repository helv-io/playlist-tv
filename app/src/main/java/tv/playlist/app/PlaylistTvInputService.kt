package tv.playlist.app

import android.content.Context
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.media.tv.TvInputService
import android.net.Uri
import android.os.Bundle
import android.view.Surface
import tv.playlist.app.grid.GridPlayer
import tv.playlist.app.grid.GridStore
import tv.playlist.app.grid.gridIdOf
import tv.playlist.app.grid.isGridKey
import tv.playlist.app.player.PlaybackEngine
import tv.playlist.app.setup.SetupBridge

class PlaylistTvInputService : TvInputService() {
    override fun onCreateSession(inputId: String): Session = PlaylistSession(this)

    private class PlaylistSession(context: Context) : Session(context) {
        private val app = context.applicationContext
        private val resolver = context.contentResolver
        private var surface: Surface? = null
        private var grid: GridPlayer? = null
        private var gridKey: String? = null
        private var volume = 1f
        private val removeCommand = SetupBridge.addCommand { action, key ->
            if (action == "grid" && key == gridKey) openGrid(key)
        }
        private val engine = PlaybackEngine(context) { available, reason ->
            if (available) {
                notifyVideoAvailable()
            } else {
                notifyVideoUnavailable(
                    if (reason == PlaybackEngine.REASON_BUFFERING) {
                        TvInputManager.VIDEO_UNAVAILABLE_REASON_BUFFERING
                    } else {
                        TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING
                    },
                )
            }
        }

        override fun onSetSurface(surface: Surface?): Boolean {
            this.surface = surface
            if (gridKey != null) grid?.setOutput(surface) else engine.setSurface(surface)
            return true
        }

        override fun onSetStreamVolume(volume: Float) {
            this.volume = volume
            engine.setVolume(volume)
            grid?.setVolume(volume)
        }

        override fun onSetCaptionEnabled(enabled: Boolean) = Unit

        override fun onTune(channelUri: Uri): Boolean {
            val key = lookupKey(channelUri)
            if (key.isNullOrBlank()) {
                notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_UNKNOWN)
                return false
            }
            if (isGridKey(key)) {
                if (gridKey == null) engine.setSurface(null)
                openGrid(key)
                return true
            }
            if (gridKey != null) {
                gridKey = null
                grid?.close()
                grid?.setOutput(null)
                engine.tune(key)
                engine.setSurface(surface)
            } else {
                engine.tune(key)
            }
            return true
        }

        /** Live TV has no keys for the input, so the grid only plays: every cell muted. */
        private fun openGrid(key: String) {
            val found = gridIdOf(key)?.let { GridStore(app).find(it) }
            if (found == null) {
                notifyVideoUnavailable(TvInputManager.VIDEO_UNAVAILABLE_REASON_UNKNOWN)
                return
            }
            gridKey = key
            val player = grid ?: GridPlayer(app, interactive = false).also { grid = it }
            player.setVolume(volume)
            player.setOutput(surface)
            player.open(found)
            notifyVideoAvailable()
        }

        override fun onTune(channelUri: Uri, params: Bundle?): Boolean = onTune(channelUri)

        override fun onRelease() {
            removeCommand()
            grid?.release()
            grid = null
            engine.release()
        }

        private fun lookupKey(uri: Uri): String? {
            return try {
                resolver.query(
                    uri,
                    arrayOf(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (!cursor.moveToFirst()) return null
                    cursor.getString(0)
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
