package app.bingepilot.offline

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import app.bingepilot.MainActivity
import app.bingepilot.R
import app.bingepilot.data.Locales
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The downloads go on with the app out of sight until they end (Android 14). Before it, only for some minutes at a time. */
val goesOnAway get() = Build.VERSION.SDK_INT >= 34

/**
 * Keeps the app running for its downloads while it is out of sight, as a job the user started. No foreground service and
 * no notifications permission: the system shows the job only in its list of active apps. The work itself is in [Offline].
 */
class DownloadJob : JobService() {
    private var line: Job? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Locales.wrap(base))

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onStartJob(p: JobParameters): Boolean {
        val off = Offline.of(this)
        running = true
        if (goesOnAway) setNotification(p, ID, note(), JOB_END_NOTIFICATION_POLICY_REMOVE)
        line = off.work.launch(Dispatchers.Main) {
            // Started again by the system, perhaps in a new process: nothing is going on yet
            if (!off.busy.value) { off.kick(); withTimeoutOrNull(START_MS) { off.busy.first { it } } }
            // From one file to the next there is a moment with nothing
            off.busy.mapLatest { if (!it) delay(2_500); it }.first { !it }
            running = false
            jobFinished(p, false)
        }
        return true
    }

    /** The network is gone, or the time is up. True: again when it can. */
    override fun onStopJob(p: JobParameters): Boolean {
        line?.cancel(); running = false
        return Offline.of(this).waiting()
    }

    /** Android asks for one with every such job. */
    private fun note(): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.m_downloads), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download).setContentIntent(open)
            .setContentTitle(getString(R.string.m_downloads)).setContentText(getString(R.string.m_dl_now)).build()
    }

    companion object {
        private const val CHANNEL = "downloads"
        const val ID = 7
        /** Finding the server again takes some seconds. */
        private const val START_MS = 60_000L
        @Volatile private var running = false

        /** Something began. Android takes a job of the user's only while the app is on screen. */
        fun start(off: Offline) {
            if (running) return
            val job = JobInfo.Builder(ID, ComponentName(off.ctx, DownloadJob::class.java))
                .setRequiredNetworkType(if (off.memo.mobileData || off.metered()) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED)
                .apply { if (goesOnAway && off.visible) setUserInitiated(true) }.build()
            runCatching { off.ctx.getSystemService(JobScheduler::class.java).schedule(job) }
                .onFailure { android.util.Log.w("BingePilot", "downloads job: $it") }
        }
    }
}
