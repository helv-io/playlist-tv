package tv.playlist.app.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.Button
import tv.playlist.app.BuildConfig
import java.util.concurrent.ExecutorService

/**
 * Wires the GitHub update banner (Home) and the "Check for updates" button (Setup).
 * Does nothing in builds where BuildConfig.ENABLE_GITHUB_UPDATER is false (Google Play).
 */
class UpdatesUi(
    private val activity: Activity,
    private val banner: Button,
    private val checkButton: Button,
    private val checkStatus: android.widget.TextView,
    private val io: ExecutorService,
) {
    private val ui = Handler(Looper.getMainLooper())
    private val prefs = activity.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private var available: ReleaseInfo? = null
    private var busy = false
    private var awaitingInstallPermission = false

    val enabled: Boolean get() = BuildConfig.ENABLE_GITHUB_UPDATER

    fun bind() {
        if (!enabled) {
            banner.visibility = View.GONE
            checkButton.visibility = View.GONE
            checkStatus.visibility = View.GONE
            return
        }
        checkButton.visibility = View.VISIBLE
        checkStatus.visibility = View.VISIBLE
        checkButton.text = "Check for updates"
        checkStatus.text = "Installed: v${BuildConfig.VERSION_NAME}"
        banner.setOnClickListener { available?.let { downloadAndInstall(it) } }
        checkButton.setOnClickListener { manualCheck() }
        restoreCached()
    }

    /** Called from onStart: checks GitHub at most once every 12 hours. */
    fun checkOnLaunch() {
        if (!enabled || busy) return
        val last = prefs.getLong(KEY_LAST_CHECK, 0L)
        val now = System.currentTimeMillis()
        if (now - last in 0 until CHECK_INTERVAL_MS) return
        runCheck(manual = false)
    }

    /** Called from onStart: after the user returns from the unknown-sources setting, continue the install. */
    fun resumePendingInstall() {
        if (!enabled || !awaitingInstallPermission) return
        awaitingInstallPermission = false
        val release = available ?: return
        if (activity.packageManager.canRequestPackageInstalls()) {
            val file = UpdateFileProvider.updateFile(activity.cacheDir)
            if (file.isFile) launchInstaller() else downloadAndInstall(release)
        }
    }

    private fun manualCheck() {
        if (busy) return
        val release = available
        if (release != null && UpdateFileProvider.updateFile(activity.cacheDir).isFile &&
            prefs.getString(KEY_DOWNLOADED_TAG, null) == release.tag
        ) {
            downloadAndInstall(release)
            return
        }
        runCheck(manual = true)
    }

    private fun runCheck(manual: Boolean) {
        busy = true
        if (manual) checkStatus.text = "Checking for updates…"
        io.execute {
            val result = UpdateChecker.check(BuildConfig.VERSION_NAME)
            ui.post {
                busy = false
                if (activity.isFinishing || activity.isDestroyed) return@post
                when (result) {
                    is UpdateResult.Available -> {
                        prefs.edit()
                            .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
                            .putString(KEY_TAG, result.release.tag)
                            .putString(KEY_URL, result.release.apkUrl)
                            .apply()
                        showAvailable(result.release)
                        if (manual) {
                            checkStatus.text = "Update v${result.release.version} available"
                            downloadAndInstall(result.release)
                        }
                    }
                    UpdateResult.UpToDate -> {
                        prefs.edit()
                            .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
                            .remove(KEY_TAG)
                            .remove(KEY_URL)
                            .apply()
                        available = null
                        banner.visibility = View.GONE
                        if (manual) checkStatus.text = "Up to date (v${BuildConfig.VERSION_NAME})"
                    }
                    is UpdateResult.Failed -> {
                        // Leave the timestamp alone so a failed launch check retries next time.
                        if (manual) checkStatus.text = "Could not check for updates: ${result.message}"
                    }
                }
            }
        }
    }

    private fun restoreCached() {
        val tag = prefs.getString(KEY_TAG, null) ?: return
        val url = prefs.getString(KEY_URL, null) ?: return
        if (!SemVer.isNewer(tag, BuildConfig.VERSION_NAME) || !UpdateChecker.isAllowedApkUrl(url)) {
            prefs.edit().remove(KEY_TAG).remove(KEY_URL).apply()
            return
        }
        showAvailable(ReleaseInfo(tag.removePrefix("v").removePrefix("V"), tag, url, -1L))
    }

    private fun showAvailable(release: ReleaseInfo) {
        available = release
        banner.text = "Update v${release.version} available — Press OK to install"
        banner.visibility = View.VISIBLE
    }

    private fun downloadAndInstall(release: ReleaseInfo) {
        if (busy) return
        if (!activity.packageManager.canRequestPackageInstalls()) {
            awaitingInstallPermission = true
            setStatus("Allow Playlist TV to install updates, then come back")
            try {
                activity.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")),
                )
            } catch (_: Exception) {
                awaitingInstallPermission = false
                setStatus("Turn on \"Install unknown apps\" for Playlist TV in Settings")
            }
            return
        }
        val target = UpdateFileProvider.updateFile(activity.cacheDir)
        if (target.isFile && prefs.getString(KEY_DOWNLOADED_TAG, null) == release.tag) {
            launchInstaller()
            return
        }
        busy = true
        setStatus("Downloading update v${release.version}…")
        io.execute {
            val error = try {
                prefs.edit().remove(KEY_DOWNLOADED_TAG).apply()
                UpdateChecker.download(release.apkUrl, target) { pct ->
                    ui.post {
                        setStatus(
                            if (pct >= 0) "Downloading update v${release.version}… $pct%"
                            else "Downloading update v${release.version}…",
                        )
                    }
                }
                prefs.edit().putString(KEY_DOWNLOADED_TAG, release.tag).apply()
                null
            } catch (e: Exception) {
                e.message ?: "Download failed"
            }
            ui.post {
                busy = false
                if (activity.isFinishing || activity.isDestroyed) return@post
                if (error == null) launchInstaller() else setStatus("Update failed: $error")
            }
        }
    }

    private fun launchInstaller() {
        val uri = UpdateFileProvider.contentUri(activity.packageName)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            activity.startActivity(intent)
            setStatus("Confirm the install to finish updating")
        } catch (_: Exception) {
            setStatus("No package installer found on this device")
        }
    }

    private fun setStatus(text: String) {
        if (banner.visibility == View.VISIBLE) banner.text = text
        checkStatus.text = text
    }

    companion object {
        private const val CHECK_INTERVAL_MS = 12 * 60 * 60 * 1000L
        private const val KEY_LAST_CHECK = "last_check"
        private const val KEY_TAG = "latest_tag"
        private const val KEY_URL = "latest_apk_url"
        private const val KEY_DOWNLOADED_TAG = "downloaded_tag"
    }
}
