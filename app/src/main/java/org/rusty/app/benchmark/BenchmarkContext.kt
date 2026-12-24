package org.rusty.app.benchmark

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import org.json.JSONObject
import org.rusty.app.BuildConfig

/** Device/activity context snapshot attached to every M5 benchmark result. */
object BenchmarkContext {
    data class State(
        val timestampMs: Long,
        val appVersion: String,
        val androidSdk: Int,
        val abi: String,
        val deviceModel: String,
        val batteryLevelPct: Int,
        val charging: Boolean,
        val thermalStatus: String,
        val screenInteractive: Boolean,
        val rustyForeground: Boolean,
        val lastInputAgeMs: Long,
        val availableMemoryBytes: Long,
        val lowMemory: Boolean,
        val inputCount: Long,
        val appPauseCount: Long,
        val testNoiseCount: Long,
    )

    fun snapshot(context: Context): State {
        val app = context.applicationContext
        val nowElapsed = SystemClock.elapsedRealtime()
        val activity = UserActivity.state()
        val pm = app.getSystemService(PowerManager::class.java)
        val am = app.getSystemService(ActivityManager::class.java)

        var battery = -1
        var charging = false
        val bm = app.getSystemService(BatteryManager::class.java)
        if (bm != null) {
            val cap = runCatching { bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }.getOrDefault(-1)
            if (cap in 0..100) battery = cap
            charging = runCatching { bm.isCharging }.getOrDefault(false)
        }
        if (battery !in 0..100) {
            val sticky = runCatching {
                @Suppress("DEPRECATION")
                app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            }.getOrNull()
            if (sticky != null) {
                val level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                if (level >= 0 && scale > 0) battery = (level * 100 / scale).coerceIn(0, 100)
                val status = sticky.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                if (status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
                ) charging = true
            }
        }

        val mem = ActivityManager.MemoryInfo()
        runCatching { am?.getMemoryInfo(mem) }
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            thermalName(runCatching { pm?.currentThermalStatus ?: 0 }.getOrDefault(0))
        } else {
            "unknown"
        }
        return State(
            timestampMs = System.currentTimeMillis(),
            appVersion = BuildConfig.VERSION_NAME,
            androidSdk = Build.VERSION.SDK_INT,
            abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown",
            deviceModel = listOf(Build.MANUFACTURER, Build.MODEL).filter { it.isNotBlank() }.joinToString(" "),
            batteryLevelPct = battery,
            charging = charging,
            thermalStatus = thermal,
            screenInteractive = runCatching { pm?.isInteractive ?: true }.getOrDefault(true),
            rustyForeground = activity.resumed,
            lastInputAgeMs = UserActivity.lastInputAgeMs(nowElapsed),
            availableMemoryBytes = mem.availMem,
            lowMemory = mem.lowMemory,
            inputCount = activity.inputCount,
            appPauseCount = activity.appPauseCount,
            testNoiseCount = activity.testNoiseCount,
        )
    }

    fun toJson(s: State): JSONObject = JSONObject()
        .put("timestampMs", s.timestampMs)
        .put("appVersion", s.appVersion)
        .put("androidSdk", s.androidSdk)
        .put("abi", s.abi)
        .put("deviceModel", s.deviceModel)
        .put("batteryLevelPct", s.batteryLevelPct)
        .put("charging", s.charging)
        .put("thermalStatus", s.thermalStatus)
        .put("screenInteractive", s.screenInteractive)
        .put("rustyForeground", s.rustyForeground)
        .put("lastInputAgeMs", s.lastInputAgeMs)
        .put("availableMemoryBytes", s.availableMemoryBytes)
        .put("lowMemory", s.lowMemory)
        .put("inputCount", s.inputCount)
        .put("appPauseCount", s.appPauseCount)
        .put("foregroundApp", if (s.rustyForeground) "rusty" else "other/unknown")

    fun thermalName(status: Int): String = when (status) {
        0 -> "none"
        1 -> "light"
        2 -> "moderate"
        3 -> "severe"
        4 -> "critical"
        5 -> "emergency"
        6 -> "shutdown"
        else -> "unknown"
    }

    fun thermalRank(name: String): Int = when (name) {
        "none" -> 0
        "light" -> 1
        "moderate" -> 2
        "severe" -> 3
        "critical" -> 4
        "emergency" -> 5
        "shutdown" -> 6
        else -> 0
    }
}
