package tv.playlist.app

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import tv.playlist.app.sync.ChannelSync

class SyncJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread({
            val retry = try {
                ChannelSync(this).sync(includePlaceholders = false).retry
            } catch (_: Exception) {
                Log.w(TAG, "sync failed")
                true
            }
            jobFinished(params, retry)
        }, "playlist-sync-job").apply { isDaemon = true }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true

    companion object {
        private const val JOB_ID = 0x7057
        private const val TAG = "PlaylistTV"

        fun schedule(context: Context) {
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, SyncJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(15_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build()
            context.getSystemService(JobScheduler::class.java).schedule(job)
        }
    }
}
