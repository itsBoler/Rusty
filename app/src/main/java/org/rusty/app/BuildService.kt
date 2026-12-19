package org.rusty.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keeps a long compile/warm-up alive while the app is in the background by running it
 * under a foreground service with an ongoing notification. Android can otherwise kill a
 * backgrounded build (especially a warm one) for low memory.
 */
class BuildService : Service() {
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Builds", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Compiling and preparing graphics"
                setShowBadge(false)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "Building…"
        // If Android refuses the foreground promotion (e.g. a restricted background
        // start), stop rather than crash; the build itself continues.
        runCatching { startForeground(NOTIF_ID, notification(text)) }
            .onFailure { stopSelf() }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopForeground(true)
        super.onDestroy()
    }

    private fun notification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Rusty")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    companion object {
        const val CHANNEL = "rusty-builds"
        const val NOTIF_ID = 4101
        const val EXTRA_TEXT = "text"
    }
}

/** Ref-counted start/stop of [BuildService] around compiles and warm-ups. */
object BuildForeground {
    private val active = AtomicInteger(0)

    fun start(context: Context, text: String) {
        if (active.incrementAndGet() != 1) return
        runCatching {
            // TargetSdk 28 / API 28+: startForegroundService is always available. Guarded
            // because Android 12+ may reject a background start; the build then proceeds
            // without the foreground protection.
            context.startForegroundService(
                Intent(context, BuildService::class.java).putExtra(BuildService.EXTRA_TEXT, text),
            )
        }
    }

    fun stop(context: Context) {
        if (active.decrementAndGet() > 0) return
        active.set(0)
        runCatching { context.stopService(Intent(context, BuildService::class.java)) }
    }
}