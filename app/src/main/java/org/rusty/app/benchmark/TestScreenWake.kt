package org.rusty.app.benchmark

import android.content.Context
import android.os.PowerManager

/** Test-mode-only screen wake lock used to keep automated M5 benchmark runs interactive. */
object TestScreenWake {
    private var lock: PowerManager.WakeLock? = null

    @Synchronized
    fun set(context: Context, on: Boolean): Boolean {
        if (!on) {
            release()
            return true
        }
        if (lock?.isHeld == true) return true
        val pm = context.applicationContext.getSystemService(PowerManager::class.java) ?: return false
        return runCatching {
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "Rusty:m5-test-screen",
            )
            wl.setReferenceCounted(false)
            wl.acquire(30 * 60 * 1000L)
            lock = wl
            true
        }.getOrDefault(false)
    }

    @Synchronized
    fun release() {
        runCatching { if (lock?.isHeld == true) lock?.release() }
        lock = null
    }
}
