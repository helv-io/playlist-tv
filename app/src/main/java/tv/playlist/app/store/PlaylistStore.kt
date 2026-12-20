package tv.playlist.app.store

import android.content.Context
import android.content.Intent
import android.util.Log
import tv.playlist.app.BuildConfig
import tv.playlist.app.m3u.displayUrl
import tv.playlist.app.m3u.isPlaceholderUrl
import tv.playlist.app.net.parseHeaderBlock
import java.net.URI
import java.util.UUID

object PlaylistIntents {
    const val EXTRA_URL = "playlist_url"
    const val EXTRA_NAME = "playlist_name"
    const val EXTRA_CACHE = "cache_streams"
    const val EXTRA_USER = "playlist_user"
    const val EXTRA_PASSWORD = "playlist_password"
    const val EXTRA_HEADERS = "playlist_headers"
    const val EXTRA_SHOW_ON_HOME = "show_on_home"
    const val EXTRA_USE_LAST_FRAME = "use_last_frame"
    const val EXTRA_ID = "playlist_id"
}

class UpsertRejected(message: String) : Exception(message)

class PlaylistStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun list(): List<Playlist> {
        ensureSeeded()
        return read()
    }

    fun find(id: String): Playlist? = list().firstOrNull { it.id == id }

    fun save(playlist: Playlist) {
        val current = list()
        val index = current.indexOfFirst { it.id == playlist.id }
        val next = if (index >= 0) {
            current.toMutableList().apply { this[index] = playlist }
        } else {
            current + playlist
        }
        prefs.edit().putString(KEY, PlaylistCodec.encode(next)).apply()
    }

    fun delete(id: String) {
        val next = list().filterNot { it.id == id }
        prefs.edit().putString(KEY, PlaylistCodec.encode(next)).apply()
    }

    fun upsert(intent: Intent): Boolean {
        if (!intent.hasExtra(PlaylistIntents.EXTRA_URL)) return false
        val url = intent.getStringExtra(PlaylistIntents.EXTRA_URL)?.trim().orEmpty()
        if (url.length > 4096) throw UpsertRejected("That value is too long.")
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw UpsertRejected("Playlist URL must start with http:// or https://.")
        }
        val existing = list().firstOrNull { it.url == url }
        val headers = if (intent.hasExtra(PlaylistIntents.EXTRA_HEADERS)) {
            try {
                parseHeaderBlock(intent.getStringExtra(PlaylistIntents.EXTRA_HEADERS).orEmpty())
            } catch (_: IllegalArgumentException) {
                throw UpsertRejected("Headers must be one Name: value per line.")
            }
        } else {
            existing?.headers ?: emptyList()
        }
        val username = if (intent.hasExtra(PlaylistIntents.EXTRA_USER)) {
            intent.getStringExtra(PlaylistIntents.EXTRA_USER).orEmpty()
        } else {
            existing?.username ?: ""
        }
        val password = if (intent.hasExtra(PlaylistIntents.EXTRA_PASSWORD)) {
            intent.getStringExtra(PlaylistIntents.EXTRA_PASSWORD).orEmpty()
        } else {
            existing?.password ?: ""
        }
        if (username.contains('\n') || username.contains('\r') || password.contains('\n') || password.contains('\r')) {
            throw UpsertRejected("Username and password cannot contain line breaks.")
        }
        val name = if (intent.hasExtra(PlaylistIntents.EXTRA_NAME)) {
            intent.getStringExtra(PlaylistIntents.EXTRA_NAME).orEmpty()
        } else {
            existing?.name ?: ""
        }
        val cache = if (intent.hasExtra(PlaylistIntents.EXTRA_CACHE)) {
            intent.getBooleanExtra(PlaylistIntents.EXTRA_CACHE, false)
        } else {
            existing?.cacheStreams ?: false
        }
        val showOnHome = if (intent.hasExtra(PlaylistIntents.EXTRA_SHOW_ON_HOME)) {
            intent.getBooleanExtra(PlaylistIntents.EXTRA_SHOW_ON_HOME, true)
        } else {
            existing?.showOnHome ?: true
        }
        val useLastFrame = if (intent.hasExtra(PlaylistIntents.EXTRA_USE_LAST_FRAME)) {
            intent.getBooleanExtra(PlaylistIntents.EXTRA_USE_LAST_FRAME, true)
        } else {
            existing?.useLastFrame ?: true
        }
        save(
            Playlist(
                id = existing?.id ?: UUID.randomUUID().toString(),
                name = name,
                url = url,
                cacheStreams = cache,
                username = username,
                password = password,
                showOnHome = showOnHome,
                headers = headers,
                useLastFrame = useLastFrame,
            ),
        )
        return true
    }

    fun requestManualSync() {
        prefs.edit().putBoolean(MANUAL, true).apply()
    }

    fun consumeManualSync(): Boolean {
        val manual = prefs.getBoolean(MANUAL, false)
        if (manual) prefs.edit().putBoolean(MANUAL, false).apply()
        return manual
    }

    fun hasAskedBrowsable(): Boolean = prefs.getBoolean(ASKED, false)

    fun setAskedBrowsable() {
        prefs.edit().putBoolean(ASKED, true).apply()
    }

    fun hasAskedHome(): Boolean = prefs.getBoolean(ASKED_HOME, false)

    fun setAskedHome() {
        prefs.edit().putBoolean(ASKED_HOME, true).apply()
    }

    private fun read(): List<Playlist> {
        val raw = prefs.getString(KEY, "") ?: ""
        return try {
            PlaylistCodec.decode(raw)
        } catch (_: IllegalArgumentException) {
            Log.w(TAG, "playlist store discarded")
            emptyList()
        }
    }

    private fun ensureSeeded() {
        if (prefs.getBoolean(SEEDED, false)) return
        val raw = prefs.getString(KEY, "") ?: ""
        val existing = try {
            PlaylistCodec.decode(raw)
        } catch (_: Exception) {
            null
        }
        val edit = prefs.edit().putBoolean(SEEDED, true)
        if (existing != null && existing.isEmpty() && raw.isEmpty()) {
            val url = BuildConfig.PLAYLIST_URL.trim()
            if (url.isNotBlank() && !isPlaceholderUrl(url)) {
                edit.putString(
                    KEY,
                    PlaylistCodec.encode(
                        listOf(
                            Playlist(
                                id = "default",
                                name = "",
                                url = url,
                                cacheStreams = false,
                                username = "",
                                password = "",
                                headers = emptyList(),
                            ),
                        ),
                    ),
                )
            }
        }
        edit.apply()
    }

    companion object {
        private const val PREFS = "playlists"
        private const val KEY = "data"
        private const val SEEDED = "seeded"
        private const val MANUAL = "manual_sync"
        private const val ASKED = "asked_browsable"
        private const val ASKED_HOME = "asked_home"
        private const val TAG = "PlaylistTV"
    }
}

fun Playlist.label(): String {
    val trimmed = name.trim()
    if (trimmed.isNotEmpty()) return trimmed
    val host = try {
        URI(url).host
    } catch (_: Exception) {
        null
    }
    return host?.takeIf { it.isNotEmpty() } ?: "Playlist"
}

fun Playlist.buttonText(): String {
    val auth = if (username.isNotEmpty() || headers.isNotEmpty()) " · auth set" else ""
    val cache = if (cacheStreams) "Cache on" else "Cache off"
    val home = if (showOnHome) "Home on" else "Home off"
    val frames = if (useLastFrame) "Frames on" else "Frames off"
    return label() + "\n" + displayUrl(url) + "\n" + cache + " · " + home + " · " + frames + auth
}
