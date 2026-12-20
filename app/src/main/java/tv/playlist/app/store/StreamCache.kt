package tv.playlist.app.store

import android.content.Context
import tv.playlist.app.m3u.CHANNEL_KEY_SEPARATOR

class StreamCache(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("stream_cache", Context.MODE_PRIVATE)

    fun get(channelKey: String): String? = prefs.getString(channelKey, null)?.takeIf { it.isNotEmpty() }

    fun put(channelKey: String, url: String) {
        prefs.edit().putString(channelKey, url).apply()
    }

    fun remove(channelKey: String) {
        prefs.edit().remove(channelKey).apply()
    }

    fun clearPlaylist(playlistId: String) {
        val prefix = playlistId + CHANNEL_KEY_SEPARATOR
        val edit = prefs.edit()
        for (key in prefs.all.keys) {
            if (key.startsWith(prefix)) edit.remove(key)
        }
        edit.apply()
    }

    fun retain(playlistId: String, keys: Set<String>) {
        val prefix = playlistId + CHANNEL_KEY_SEPARATOR
        val edit = prefs.edit()
        for (key in prefs.all.keys) {
            if (key.startsWith(prefix) && key !in keys) edit.remove(key)
        }
        edit.apply()
    }
}

class LogoMeta(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("logo_meta", Context.MODE_PRIVATE)

    fun get(channelKey: String): String? = prefs.getString(channelKey, null)

    fun put(channelKey: String, logoUrl: String) {
        prefs.edit().putString(channelKey, logoUrl).apply()
    }

    fun remove(channelKey: String) {
        prefs.edit().remove(channelKey).apply()
    }
}
