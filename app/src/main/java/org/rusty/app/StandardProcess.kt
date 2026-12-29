package org.rusty.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi

/**
 * Kill/liveness helpers for the dedicated `:gfxna` NativeActivity process. A winit event
 * loop can only be created once per process, so every Run starts from a fresh process.
 */
object StandardProcess {
    const val ACTION_KILL = "org.rusty.app.action.STANDARD_GFXNA_KILL"

    const val EXTRA_TARGET_PID = "targetPid"

    fun processName(context: Context): String = "${context.packageName}:gfxna"

    fun currentPid(context: Context): Int? {
        val am = context.getSystemService(ActivityManager::class.java) ?: return null
        return runCatching {
            am.runningAppProcesses?.firstOrNull { it.processName == processName(context) }?.pid
        }.getOrNull()
    }

    fun isAlive(context: Context): Boolean = currentPid(context) != null

    @Volatile
    private var lastKillPid = -1

    @Volatile
    private var lastKillAt = 0L

    /**
     * Ask the `:gfxna` receiver to exit itself, with ActivityManager as a backup.
     * The broadcast carries the target PID so a stale/queued kill can never hit a freshly
     * launched process, and repeat requests for the same PID in a short window are deduped.
     */
    @Synchronized
    private fun requestKill(context: Context, pid: Int) {
        val now = System.currentTimeMillis()
        if (pid == lastKillPid && now - lastKillAt < 1_500) return
        lastKillPid = pid
        lastKillAt = now
        runCatching {
            context.sendBroadcast(
                Intent(context, StandardGfxnaControlReceiver::class.java)
                    .setAction(ACTION_KILL)
                    .putExtra(EXTRA_TARGET_PID, pid),
            )
        }
        runCatching {
            context.getSystemService(ActivityManager::class.java)?.killBackgroundProcesses(processName(context))
        }
        // The editor and :gfxna run under the same app UID, so a direct SIGKILL is a
        // reliable fallback when broadcast delivery is delayed or blocked. Without this,
        // a surviving :gfxna process could recreate the Activity with stale state.
        runCatching { Os.kill(pid, OsConstants.SIGKILL) }
    }

    fun kill(context: Context) {
        val pid = currentPid(context) ?: return
        requestKill(context, pid)
    }

    /** Wait for the current `:gfxna` process to exit without requesting a kill. */
    fun awaitGone(context: Context, timeoutMs: Long = 2_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (isAlive(context)) {
            if (System.currentTimeMillis() >= deadline) return false
            Thread.sleep(50)
        }
        return true
    }

    /** Kill the old process and wait until it is gone (or [timeoutMs] elapses). */
    fun killAndAwaitGone(context: Context, timeoutMs: Long = 5_000): Boolean {
        val targetPid = currentPid(context) ?: return true
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val current = currentPid(context)
            if (current != targetPid) return true
            requestKill(context, targetPid)
            if (System.currentTimeMillis() >= deadline) return false
            Thread.sleep(75)
        }
    }

    /** True while a StandardGraphicsActivity record is still the top activity of one of our tasks. */
    fun standardActivityOnTop(context: Context): Boolean {
        val am = context.getSystemService(ActivityManager::class.java) ?: return false
        return runCatching {
            am.appTasks.any { task ->
                val info = task.taskInfo ?: return@any false
                info.topActivity?.className == StandardGraphicsActivity::class.java.name
            }
        }.getOrDefault(false)
    }

    /** Wait for the previous crashed/finished activity record to leave the task stack. */
    fun awaitStandardActivityGone(context: Context, timeoutMs: Long = 1_500): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!standardActivityOnTop(context)) return true
            Thread.sleep(50)
        }
        return !standardActivityOnTop(context)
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
