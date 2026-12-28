package org.rusty.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * Kill/liveness helpers for the dedicated `:gfxna` NativeActivity process. A winit event
 * loop can only be created once per process, so every Run starts from a fresh process.
 */
object StandardProcess {
    const val ACTION_KILL = "org.rusty.app.action.STANDARD_GFXNA_KILL"

    fun processName(context: Context): String = "${context.packageName}:gfxna"

    fun isAlive(context: Context): Boolean {
        val am = context.getSystemService(ActivityManager::class.java) ?: return false
        return runCatching {
            am.runningAppProcesses?.any { it.processName == processName(context) } == true
        }.getOrDefault(false)
    }

    /** Ask the `:gfxna` receiver to exit itself, with ActivityManager as a backup. */
    fun kill(context: Context) {
        if (!isAlive(context)) return
        runCatching {
            context.sendBroadcast(
                Intent(context, StandardGfxnaControlReceiver::class.java).setAction(ACTION_KILL),
            )
        }
        runCatching {
            context.getSystemService(ActivityManager::class.java)?.killBackgroundProcesses(processName(context))
        }
    }

    /** Kill the old process and wait until it is gone (or [timeoutMs] elapses). */
    fun killAndAwaitGone(context: Context, timeoutMs: Long = 5_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            kill(context)
            if (!isAlive(context)) return true
            if (System.currentTimeMillis() >= deadline) return false
            Thread.sleep(75)
        }
    }

    /** Native crash/signal/system-kill reason for the most recent `:gfxna` exit, if any. */
    fun exitReason(context: Context, sinceMs: Long): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return ExitInfo.reason(context, sinceMs)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private object ExitInfo {
        fun reason(context: Context, sinceMs: Long): String? {
            val am = context.getSystemService(ActivityManager::class.java) ?: return null
            val proc = processName(context)
            val info = runCatching {
                am.getHistoricalProcessExitReasons(null, 0, 8)
                    .filter { it.processName == proc && it.timestamp >= sinceMs }
                    .maxByOrNull { it.timestamp }
            }.getOrNull() ?: return null
            return when (info.reason) {
                ApplicationExitInfo.REASON_CRASH_NATIVE,
                ApplicationExitInfo.REASON_SIGNALED -> if (info.status > 0) {
                    "program crashed (signal ${info.status})"
                } else {
                    "program crashed"
                }
                ApplicationExitInfo.REASON_ANR -> "program not responding (killed by the system)"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "program killed (low memory)"
                ApplicationExitInfo.REASON_CRASH -> "program crashed"
                else -> null
            }
        }
    }
}
