package tv.playlist.app

import android.app.Application
import androidx.media3.common.util.Log as MediaLog
import tv.playlist.app.home.HomeRefresh
import tv.playlist.app.setup.SetupServer

class PlaylistTvApp : Application() {
    lateinit var setup: SetupServer
        private set

    override fun onCreate() {
        super.onCreate()
        MediaLog.setLogLevel(MediaLog.LOG_LEVEL_OFF)
        HomeRefresh.ensureScheduled(this)
        setup = SetupServer(this)
        setup.start()
    }
}
