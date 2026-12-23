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
        val foregroundOk = runCatching {
            startForeground(NOTIF_ID, notification(text))
        }.onFailure {
            android.util.Log.e(TAG, "BuildService startForeground failed", it)
        }.isSuccess
        if (!foregroundOk) {
            BuildForeground.onServiceStartFailed()
            stopSelf()
            return START_NOT_STICKY
        }
        // A stop may have raced with the start; only now that startForeground() has
        // actually been called is it safe to stop (avoids FGS start timeout crash).
        if (BuildForeground.onServiceStarted()) stopSelf()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        BuildForeground.onServiceDestroyed()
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
        private const val TAG = "BuildService"
    }
}

/** Ref-counted start/stop of [BuildService] around compiles and warm-ups. */
object BuildForeground {
    private val lock = Any()
    private val state = BuildForegroundState()

    fun start(context: Context, text: String) {
        val shouldStart = synchronized(lock) { state.onStart() }
        if (!shouldStart) return
        runCatching {
            // TargetSdk 28 / API 28+: startForegroundService is always available. Guarded
            // because Android 12+ may reject a background start; the build then proceeds
            // without the foreground protection.
            context.startForegroundService(
                Intent(context, BuildService::class.java).putExtra(BuildService.EXTRA_TEXT, text),
            )
        }.onFailure {
            synchronized(lock) { state.onStartFailed() }
            android.util.Log.w(TAG, "startForegroundService rejected; continuing without foreground", it)
        }
    }

    fun stop(context: Context) {
        val shouldStop = synchronized(lock) { state.onStop() }
        if (!shouldStop) return
        runCatching { context.stopService(Intent(context, BuildService::class.java)) }
    }

    /** Called by [BuildService] once startForeground() succeeded. */
    internal fun onServiceStarted(): Boolean = synchronized(lock) { state.onServiceStarted() }

    internal fun onServiceStartFailed() {
        synchronized(lock) { state.onServiceStartFailed() }
    }

    internal fun onServiceDestroyed() {
        synchronized(lock) { state.onServiceDestroyed() }
    }

    private const val TAG = "BuildForeground"
}