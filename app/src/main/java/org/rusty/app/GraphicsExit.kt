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

    /** Turn raw `program crashed (signal N)` into a friendlier explanation. */
    fun humanize(text: String): String =
        Regex("program crashed \\(signal (\\d+)\\)").replace(text) { match ->
            "program crashed (${signalName(match.groupValues[1].toIntOrNull() ?: 0)})"
        }

    /** Signal names/explanations for crashes. */
    fun signalName(signal: Int): String = when (signal) {
        11 -> "SIGSEGV, e.g. stack overflow or invalid memory access"
        6 -> "SIGABRT"
        4 -> "SIGILL"
        8 -> "SIGFPE"
        9 -> "SIGKILL"
        15 -> "SIGTERM"
        else -> "signal $signal"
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
                    "program crashed (${signalName(info.status)})"
                } else {
                    "program crashed"
                }

                ApplicationExitInfo.REASON_ANR ->
                    "program not responding (killed by the system)"

                ApplicationExitInfo.REASON_LOW_MEMORY ->
                    "program killed (low memory)"

                ApplicationExitInfo.REASON_CRASH ->
                    "program crashed"

                else -> null
            }
        }
    }
}