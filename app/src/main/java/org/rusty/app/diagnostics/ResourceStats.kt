package org.rusty.app.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.os.SystemClock

/**
 * Lightweight resource sampling for Settings: per-process PSS (main and `:gfx`), system
 * memory and the main process's CPU percentage. Sampled off the UI thread, only while the
 * screen is visible. No permissions.
 */
object ResourceStats {

    data class Snapshot(
        /** Main-process PSS in kB. */
        val mainPssKb: Long,
        /** `:gfx`-process PSS in kB, or null when that process is not running. */
        val gfxPssKb: Long?,
        val availMemBytes: Long,
        val totalMemBytes: Long,
        val lowMemory: Boolean,
        /** Main-process CPU since the previous sample (100% = one core). */
        val cpuPercent: Double,
    )

    fun sample(context: Context, prevCpuMs: Long, prevWallMs: Long): Snapshot {
        val am = context.getSystemService(ActivityManager::class.java)
        val mainPid = Process.myPid()
        val gfxPid = am?.runningAppProcesses
            ?.firstOrNull { it.processName == "${context.packageName}:gfx" }
            ?.pid
        val pids = if (gfxPid != null) intArrayOf(mainPid, gfxPid) else intArrayOf(mainPid)
        val infos = runCatching { am?.getProcessMemoryInfo(pids) }.getOrNull()
        val mainPss = infos?.getOrNull(0)?.totalPss?.toLong() ?: 0L
        val gfxPss = if (gfxPid != null) infos?.getOrNull(1)?.totalPss?.toLong() ?: 0L else null

        val memory = ActivityManager.MemoryInfo()
        runCatching { am?.getMemoryInfo(memory) }

        val cpuNow = Process.getElapsedCpuTime()
        val wallNow = SystemClock.elapsedRealtime()
        return Snapshot(
            mainPssKb = mainPss,
            gfxPssKb = gfxPss,
            availMemBytes = memory.availMem,
            totalMemBytes = memory.totalMem,
            lowMemory = memory.lowMemory,
            cpuPercent = cpuPercent(prevCpuMs, prevWallMs, cpuNow, wallNow),
        )
    }

    /** PSS of a named app process in kB, or null when that process is not running. */
    fun processPssKb(context: Context, processName: String): Long? {
        val am = context.getSystemService(ActivityManager::class.java) ?: return null
        val pid = am.runningAppProcesses
            ?.firstOrNull { it.processName == processName }
            ?.pid
            ?: return null
        val infos = runCatching { am.getProcessMemoryInfo(intArrayOf(pid)) }.getOrNull() ?: return null
        return infos.getOrNull(0)?.totalPss?.toLong()
    }

    /** PSS of the isolated headless graphics process (:gfxshot) in kB. */
    fun gfxshotPssKb(context: Context): Long? =
        processPssKb(context, "${context.packageName}:gfxshot")

    /** CPU percent between two samples; 100% is one fully busy core. */
    fun cpuPercent(prevCpuMs: Long, prevWallMs: Long, cpuMs: Long, wallMs: Long): Double {
        val wall = (wallMs - prevWallMs).coerceAtLeast(1)
        val cpu = (cpuMs - prevCpuMs).coerceAtLeast(0)
        return cpu.toDouble() / wall * 100.0
    }
}