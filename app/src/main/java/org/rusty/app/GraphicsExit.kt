package org.rusty.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * Explains why the `:gfx` process died when it did not leave a result file (segfault,
 * stack overflow, system kill). Uses `ApplicationExitInfo` on API 30+; the API-30 code is
 * kept in a separate object so it is never loaded on older devices.
 */
object GraphicsExit {

    fun describe(context: Context, sinceMs: Long): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return ExitInfo.describe(context, sinceMs)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private object ExitInfo {
        fun describe(context: Context, sinceMs: Long): String? {
            val am = context.getSystemService(ActivityManager::class.java) ?: return null
            val gfx = "${context.packageName}:gfx"
            val info = runCatching {
                am.getHistoricalProcessExitReasons(null, 0, 8)
                    .filter { it.processName == gfx && it.timestamp >= sinceMs - 2_000 }
                    .maxByOrNull { it.timestamp }
            }.getOrNull() ?: return null

            return when (info.reason) {
                ApplicationExitInfo.REASON_CRASH_NATIVE,
                ApplicationExitInfo.REASON_SIGNALED -> if (info.status > 0) {
                    "graphics program crashed (signal ${info.status})"
                } else {
                    "graphics program crashed"
                }

                ApplicationExitInfo.REASON_ANR ->
                    "graphics program not responding (killed by the system)"

                ApplicationExitInfo.REASON_LOW_MEMORY ->
                    "graphics program killed (low memory)"

                ApplicationExitInfo.REASON_CRASH ->
                    "graphics program crashed"

                else -> null
            }
        }
    }
}