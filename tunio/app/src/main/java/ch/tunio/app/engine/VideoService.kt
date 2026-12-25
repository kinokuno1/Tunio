package ch.tunio.app.engine

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import ch.tunio.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Keeps video making going when Tunio is in the background, the screen is off or the app was swiped away:
 * "Making the video · 45%". If Android stops it anyway, it starts again and continues where it was.
 * (Step 2, the phone downloading the finished MP4, is done by Android's own downloader.)
 */
class VideoService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Video downloads", NotificationManager.IMPORTANCE_LOW),
            )
        }
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(VideoMode.making.value, VideoMode.pendingCount.value),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        acquireLocks()
        VideoMode.resume() // after a restart by Android: pick the work up again
        if (watcher == null) {
            watcher = scope.launch {
                combine(VideoMode.making, VideoMode.pendingCount) { m, n -> m to n }.collectLatest { (m, n) ->
                    if (n <= 0) stopSelf()
                    else getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(m, n))
                }
            }
        }
        return START_STICKY
    }

    private fun notification(m: VideoMode.Making?, waiting: Int) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(m?.title ?: "Video downloads")
        .setContentText(
            when {
                m == null -> "Waiting for the home server…"
                m.waiting -> "Making the video…"
                else -> "Making the video · ${(m.progress * 100).toInt()}%"
            } + if (waiting > 1) " · ${waiting - 1} more after this" else "",
        )
        .setProgress(100, ((m?.progress ?: 0f) * 100).toInt(), m == null || m.waiting)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .build()

    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tunio:videos")
                .apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) }
        }
        if (wifiLock == null) {
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(mode, "tunio:videos")
                .apply { setReferenceCounted(false); acquire() }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { wakeLock?.release() }
        runCatching { wifiLock?.release() }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "video_downloads"
        private const val NOTIFICATION_ID = 9

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, VideoService::class.java)) }
        }
    }
}
