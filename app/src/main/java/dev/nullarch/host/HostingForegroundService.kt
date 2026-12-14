package dev.nullarch.host
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
class HostingForegroundService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL_ID, "Локальный хостинг", NotificationManager.IMPORTANCE_LOW))
        }
        val power = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NullarcHost::Hosting").apply { setReferenceCounted(false); acquire() }
        startForeground(NOTIFICATION_ID, notification(0))
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) stopSelf() else {
            val count = intent?.getIntExtra(EXTRA_ACTIVE_COUNT, 0) ?: 0
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(count))
        }
        return START_STICKY
    }
    private fun notification(count: Int): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID) else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder.setContentTitle("NullarcHost").setContentText("Активных серверов: $count")
            .setSmallIcon(android.R.drawable.stat_notify_sync).setOngoing(true).build()
    }
    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
    companion object {
        const val ACTION_START = "dev.nullarch.host.action.START"
        const val ACTION_STOP = "dev.nullarch.host.action.STOP"
        const val EXTRA_ACTIVE_COUNT = "active_count"
        private const val CHANNEL_ID = "hosting_status"
        private const val NOTIFICATION_ID = 4101
    }
}
