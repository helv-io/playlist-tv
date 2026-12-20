package tv.playlist.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import tv.playlist.app.home.HomeRefresh

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            ACTION_INITIALIZE_PROGRAMS,
            -> {
                HomeRefresh.ensureScheduled(context)
                SyncJobService.schedule(context)
            }
        }
    }

    companion object {
        const val ACTION_INITIALIZE_PROGRAMS = "android.media.tv.action.INITIALIZE_PROGRAMS"
    }
}
