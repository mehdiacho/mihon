package mihon.data.lansync

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import eu.kanade.tachiyomi.R
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * Keeps the sender's [LanSyncServer] socket alive on Android 17 while the user switches back
 * to the receiving Mihon variant during a same-device or Wi-Fi Smart Switch migration.
 *
 * Stops automatically when [stop] is called on completion/cancellation or after a 10-minute
 * idle timeout.
 */
class LanSyncMigrationService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val timeoutRunnable = Runnable { stopSelf() }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mihon)
            .setContentTitle("Transferring Mihon library")
            .setContentText("Keeping migration server active for transfer")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIF_ID, notification, type)
        } catch (e: SecurityException) {
            // Gracefully handle denied POST_NOTIFICATIONS or restricted FGS start without crashing
            logcat(LogPriority.WARN, e) { "Could not start migration foreground service" }
            stopSelf()
            return START_NOT_STICKY
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Failed to promote LanSyncMigrationService to foreground" }
            stopSelf()
            return START_NOT_STICKY
        }

        handler.removeCallbacks(timeoutRunnable)
        handler.postDelayed(timeoutRunnable, IDLE_TIMEOUT_MS)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(timeoutRunnable)
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        runCatching {
            val manager = NotificationManagerCompat.from(this)
            val channel = NotificationChannelCompat.Builder(
                CHANNEL_ID,
                NotificationManagerCompat.IMPORTANCE_LOW,
            )
                .setName("Device migration")
                .setDescription("Keeps local library transfer active in the background")
                .setShowBadge(false)
                .build()
            manager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID = "lansync_migration"
        const val NOTIF_ID = 27193
        private const val IDLE_TIMEOUT_MS = 10L * 60L * 1000L
        private const val ACTION_STOP = "mihon.data.lansync.ACTION_STOP_MIGRATION_SERVICE"

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, LanSyncMigrationService::class.java),
                )
            }.onFailure {
                logcat(LogPriority.WARN, it) { "Unable to start LanSyncMigrationService" }
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, LanSyncMigrationService::class.java))
            }
        }
    }
}
