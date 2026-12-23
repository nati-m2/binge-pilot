package app.bingepilot.offline

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import app.bingepilot.MainActivity
import app.bingepilot.R
import app.bingepilot.core.ItemType
import app.bingepilot.data.Locales
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Keeps the phone awake for the downloads, and says so, while the app is out of sight. The work itself is in [Offline]. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var awake: PowerManager.WakeLock? = null
    @Suppress("DEPRECATION") private var wifi: WifiManager.WifiLock? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Locales.wrap(base))
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val off = Offline.of(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.m_downloads), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        // Refused when the app has just left the screen: the download goes on as long as the process does
        if (runCatching { startForeground(ID, note(off), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }.isFailure) { stopSelf(); return START_NOT_STICKY }
        if (awake != null) return START_NOT_STICKY
        awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bingepilot:downloads").apply { acquire(6 * 3_600_000L) }
        @Suppress("DEPRECATION")
        wifi = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "bingepilot:downloads").apply { acquire() }
        scope.launch {
            combine(off.going, off.preparing) { a, b -> a to b }.collect { nm.notify(ID, note(off)); delay(900) }
        }
        scope.launch { off.busy.collectLatest { if (!it) { delay(2_500); stopSelf() } } }
        return START_NOT_STICKY
    }

    private fun note(off: Offline): Notification {
        val g = off.going.value
        val m = off.saved(g?.id ?: off.preparing.value)?.item
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra(OPEN, true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .setContentTitle(m?.let { if (it.type == ItemType.Episode) listOfNotNull(it.showTitle, getString(R.string.season_episode, it.parentIndex ?: 0, it.index ?: 0)).joinToString(" · ") else it.title }
                ?: getString(R.string.m_downloads))
            .setContentText(getString(if (g == null && off.preparing.value != null) R.string.m_dl_subs else R.string.m_dl_now))
            .apply { if (g != null && g.size > 0) setProgress(1000, (g.got * 1000 / g.size).toInt(), false) else if (off.busy.value) setProgress(0, 0, true) }
            .build()
    }

    /** Android's daily limit for this kind of work: it goes on when the app is opened. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        runCatching { awake?.release() }; runCatching { wifi?.release() }
        super.onDestroy()
    }

    companion object {
        const val OPEN = "downloads"
        private const val CHANNEL = "downloads"
        private const val ID = 7

        /** Android lets it start only while the app is on screen. */
        fun start(off: Offline) {
            if (off.visible) runCatching { off.ctx.startForegroundService(Intent(off.ctx, DownloadService::class.java)) }
        }
    }
}
