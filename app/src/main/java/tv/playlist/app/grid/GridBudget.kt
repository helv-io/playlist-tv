package tv.playlist.app.grid

import android.content.Context
import android.content.Intent
import android.media.MediaCodecList
import android.os.Build

/**
 * How many grid cells play live at once. The rest show a still that refreshes
 * every 10 seconds. A grid that runs out of decoders lowers it while it plays;
 * `grid_live_max` on the launch intent overrides it.
 */
object GridBudget {
    const val DEFAULT = 4
    const val MAX = 16
    const val EXTRA_LIVE_MAX = "grid_live_max"
    private const val PREFS = "setup"
    private const val KEY = "grid_live_max"

    fun liveMax(context: Context): Int {
        val override = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY, 0)
        if (override > 0) return override.coerceAtMost(MAX)
        return DEFAULT.coerceAtMost(hardwareInstances())
    }

    /** `--ei grid_live_max N` sets the budget; 0 goes back to the default. */
    fun applyIntent(context: Context, intent: Intent) {
        if (!intent.hasExtra(EXTRA_LIVE_MAX)) return
        val value = intent.getIntExtra(EXTRA_LIVE_MAX, 0).coerceIn(0, MAX)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY, value).apply()
    }

    /** The H.264 hardware decoder's declared instance limit, or MAX when none says. */
    private fun hardwareInstances(): Int {
        return try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder && "video/avc" in it.supportedTypes.map { type -> type.lowercase() } }
                .filter { Build.VERSION.SDK_INT < 29 || it.isHardwareAccelerated }
                .maxOfOrNull { it.getCapabilitiesForType("video/avc").maxSupportedInstances }
                ?.coerceIn(1, MAX) ?: MAX
        } catch (_: Exception) {
            MAX
        }
    }
}
