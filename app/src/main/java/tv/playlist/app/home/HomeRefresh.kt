package tv.playlist.app.home

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import tv.playlist.app.sync.ChannelSync
import java.util.concurrent.TimeUnit

class HomeRefreshWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        return try {
            ChannelSync(applicationContext).sync(includePlaceholders = false)
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}

object HomeRefresh {
    private const val NAME = "home-preview"

    fun ensureScheduled(context: Context) {
        val request = PeriodicWorkRequestBuilder<HomeRefreshWorker>(6, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
            )
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }
}
