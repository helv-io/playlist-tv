package tv.playlist.app.update

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A GitHub release that is newer than the running build. */
data class ReleaseInfo(val version: String, val tag: String, val apkUrl: String, val apkSize: Long)

sealed class UpdateResult {
    data class Available(val release: ReleaseInfo) : UpdateResult()
    object UpToDate : UpdateResult()
    data class Failed(val message: String) : UpdateResult()
}

/**
 * Checks GitHub Releases for a newer APK. Uses only HttpURLConnection and org.json.
 * Call from a background thread.
 */
object UpdateChecker {
    const val LATEST_URL = "https://api.github.com/repos/helv-io/playlist-tv/releases/latest"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 15_000
    private val APK_HOSTS = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    fun check(currentVersion: String): UpdateResult {
        return try {
            val body = get(LATEST_URL)
            parseLatest(body, currentVersion)
        } catch (e: IOException) {
            UpdateResult.Failed(e.message ?: "Network error")
        } catch (e: Exception) {
            UpdateResult.Failed("Could not read the release list")
        }
    }

    fun parseLatest(body: String, currentVersion: String): UpdateResult {
        val json = JSONObject(body)
        if (json.optBoolean("draft") || json.optBoolean("prerelease")) return UpdateResult.UpToDate
        val tag = json.optString("tag_name").trim()
        SemVer.parse(tag) ?: return UpdateResult.Failed("Unknown release version")
        if (!SemVer.isNewer(tag, currentVersion)) return UpdateResult.UpToDate
        val assets = json.optJSONArray("assets") ?: return UpdateResult.Failed("Release has no APK")
        var fallback: Pair<String, Long>? = null
        var preferred: Pair<String, Long>? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            val url = asset.optString("browser_download_url")
            if (!name.endsWith(".apk", ignoreCase = true) || !isAllowedApkUrl(url)) continue
            val size = asset.optLong("size", -1L)
            if (name.startsWith("playlist-tv-", ignoreCase = true)) {
                if (preferred == null) preferred = url to size
            } else if (fallback == null) {
                fallback = url to size
            }
        }
        val apk = preferred ?: fallback ?: return UpdateResult.Failed("Release has no APK")
        val version = tag.removePrefix("v").removePrefix("V")
        return UpdateResult.Available(ReleaseInfo(version, tag, apk.first, apk.second))
    }

    fun isAllowedApkUrl(url: String): Boolean {
        return try {
            val u = URL(url)
            u.protocol == "https" && u.host.lowercase() in APK_HOSTS
        } catch (_: Exception) {
            false
        }
    }

    private fun get(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "PlaylistTV/" + tv.playlist.app.BuildConfig.VERSION_NAME)
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        }
        try {
            val code = conn.responseCode
            if (code == 404) throw IOException("No releases published yet")
            if (code == 403 || code == 429) throw IOException("GitHub rate limit reached, try later")
            if (code !in 200..299) throw IOException("GitHub returned HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Downloads [url] to [target] (via a .part file), following GitHub's redirects.
     * [onProgress] receives 0..100, or -1 when the total size is unknown.
     */
    fun download(url: String, target: File, onProgress: (Int) -> Unit) {
        if (!isAllowedApkUrl(url)) throw IOException("Unexpected download address")
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, target.name + ".part")
        var current = url
        var redirects = 0
        while (true) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "PlaylistTV/" + tv.playlist.app.BuildConfig.VERSION_NAME)
                setRequestProperty("Accept", "application/octet-stream")
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val next = conn.getHeaderField("Location") ?: throw IOException("Download redirect missing")
                    current = URL(URL(current), next).toString()
                    if (!isAllowedApkUrl(current)) throw IOException("Unexpected download address")
                    if (++redirects > 5) throw IOException("Too many download redirects")
                    continue
                }
                if (code !in 200..299) throw IOException("Download failed (HTTP $code)")
                val total = conn.contentLengthLong
                var done = 0L
                var lastPct = -2
                conn.inputStream.use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            val pct = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else -1
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
                if (done < 4) throw IOException("Downloaded file is empty")
                // APKs are zip files and start with "PK".
                val header = ByteArray(2)
                part.inputStream().use { it.read(header) }
                if (header[0] != 'P'.code.toByte() || header[1] != 'K'.code.toByte()) {
                    part.delete()
                    throw IOException("Downloaded file is not an APK")
                }
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) throw IOException("Could not save the download")
                return
            } finally {
                conn.disconnect()
            }
        }
    }
}
