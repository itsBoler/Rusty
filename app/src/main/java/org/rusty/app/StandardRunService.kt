package org.rusty.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * Foreground notification with Stop/Restart actions for a standard project Run started
 * from Rusty's editor. `NativeActivity` owns the window surface, so Java Views cannot be
 * drawn over it; this notification is the control surface. Exported APKs never start it.
 */
class StandardRunService : Service() {
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(
            NotificationChannel(CHANNEL, "Standard app runs", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Stop and restart a standard winit app running from Rusty"
                setShowBadge(false)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                StandardRunRegistry.stop(applicationContext)
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                StandardRunRegistry.restart(applicationContext)
                return START_NOT_STICKY
            }
        }
        val project = intent?.getStringExtra(EXTRA_PROJECT) ?: "standard app"
        val ok = runCatching {
            startForeground(NOTIF_ID, notification(project))
        }.onFailure {
            android.util.Log.e(TAG, "StandardRunService startForeground failed", it)
        }.isSuccess
        if (!ok) stopSelf()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopForeground(true)
        super.onDestroy()
    }

    private fun actionIntent(action: String): PendingIntent {
        val intent = Intent(this, StandardRunService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            action.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun notification(project: String): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Rusty · $project")
            .setContentText("Standard winit app running")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", actionIntent(ACTION_STOP))
            .addAction(android.R.drawable.ic_menu_rotate, "Restart", actionIntent(ACTION_RESTART))
            .build()

    companion object {
        const val CHANNEL = "rusty-standard-run"
        const val NOTIF_ID = 4201
        const val ACTION_STOP = "org.rusty.app.action.STANDARD_RUN_STOP"
        const val ACTION_RESTART = "org.rusty.app.action.STANDARD_RUN_RESTART"
        private const val EXTRA_PROJECT = "project"
        private const val TAG = "StandardRunService"

        fun start(context: Context, project: String) {
            runCatching {
                context.startForegroundService(
                    Intent(context, StandardRunService::class.java).putExtra(EXTRA_PROJECT, project),
                )
            }.onFailure { android.util.Log.w(TAG, "could not start run notification", it) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, StandardRunService::class.java)) }
        }
    }
}
