package org.rusty.app.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Release-visible crash evidence: the previous exit reason of the app's processes
 * (`ApplicationExitInfo`, API 30+) and uncaught JVM exceptions. Persisted under
 * `filesDir/rusty/diagnostics/` so a phone-only user can Copy/Share them.
 */
object CrashStore {

    data class ExitRecord(
        val timestampMs: Long,
        val processName: String,
        val reason: String,
        val status: Int,
        val importance: Int,
        val description: String,
    )

    private const val MAX_EXITS = 20
    private const val MAX_CRASH_BYTES = 64 * 1024

    private fun dir(context: Context) = File(context.filesDir, "rusty/diagnostics")
    private fun exitsFile(context: Context) = File(dir(context), "last-exits.tsv")
    private fun crashesFile(context: Context) = File(dir(context), "crashes.log")

    /** Install a handler that persists uncaught exceptions (then delegates). */
    fun installUncaughtHandler(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { appendCrash(context, thread.name, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun appendCrash(context: Context, threadName: String, throwable: Throwable) {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val entry = "${DiagnosticsStore.formatTime(System.currentTimeMillis())} " +
            "thread=$threadName\n$sw\n"
        val file = crashesFile(context)
        file.parentFile?.mkdirs()
        val existing = if (file.isFile) file.readText() else ""
        val combined = (existing + entry)
        file.writeText(if (combined.length > MAX_CRASH_BYTES) combined.takeLast(MAX_CRASH_BYTES) else combined)
    }

    /** Record this app's previous process exits (main + :gfx), de-duplicated. */
    fun capturePreviousExits(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching { ExitInfo.capture(context) }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private object ExitInfo {
        fun capture(context: Context) {
            val am = context.getSystemService(ActivityManager::class.java) ?: return
            val gfx = "${context.packageName}:gfx"
            val records = am.getHistoricalProcessExitReasons(null, 0, 12)
                .filter { it.processName == context.packageName || it.processName == gfx }
                .sortedBy { it.timestamp }
            if (records.isEmpty()) return

            val file = exitsFile(context)
            file.parentFile?.mkdirs()
            val existing = if (file.isFile) file.readLines() else emptyList()
            val known = existing.mapNotNull { line ->
                val p = line.split("\t")
                if (p.size < 3) null else "${p[2]}@${p[1]}"
            }.toHashSet()
            val added = records.mapNotNull { info ->
                val signature = "${info.processName}@${info.timestamp}"
                if (signature in known) return@mapNotNull null
                listOf(
                    "X",
                    info.timestamp.toString(),
                    info.processName,
                    reasonName(info.reason),
                    info.status.toString(),
                    info.importance.toString(),
                    (info.description ?: "").replace('\t', ' ').replace('\n', ' '),
                ).joinToString("\t")
            }
            if (added.isEmpty()) return
            file.writeText((existing + added).takeLast(MAX_EXITS).joinToString("\n") + "\n")
        }

        private fun reasonName(reason: Int): String = when (reason) {
            ApplicationExitInfo.REASON_EXIT_SELF -> "exit-self"
            ApplicationExitInfo.REASON_SIGNALED -> "signaled"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "low-memory"
            ApplicationExitInfo.REASON_CRASH -> "crash"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "native-crash"
            ApplicationExitInfo.REASON_ANR -> "anr"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "init-failure"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission-change"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive-resources"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "user-requested"
            ApplicationExitInfo.REASON_USER_STOPPED -> "user-stopped"
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency-died"
            ApplicationExitInfo.REASON_OTHER -> "other"
            else -> "reason-$reason"
        }
    }

    fun readExits(context: Context): List<ExitRecord> {
        val file = exitsFile(context)
        if (!file.isFile) return emptyList()
        return file.readLines().mapNotNull { line ->
            val p = line.split("\t")
            if (p.size < 7 || p[0] != "X") return@mapNotNull null
            ExitRecord(
                timestampMs = p[1].toLongOrNull() ?: 0L,
                processName = p[2],
                reason = p[3],
                status = p[4].toIntOrNull() ?: 0,
                importance = p[5].toIntOrNull() ?: 0,
                description = p[6],
            )
        }
    }

    fun readCrashes(context: Context): String {
        val file = crashesFile(context)
        return if (file.isFile) file.readText() else ""
    }

    /** Human label; a cached/background process killed for memory is not a crash. */
    fun exitLabel(e: ExitRecord): String =
        if (e.importance >= 400) "killed in background (${e.reason})" else e.reason

    /** Human-readable exits + crashes for the Diagnostics Copy/Share payload. */
    fun summaryText(context: Context): String = buildString {
        appendLine("previous process exits (most recent last):")
        val exits = readExits(context)
        if (exits.isEmpty()) {
            appendLine("  (none recorded)")
        } else {
            exits.forEach { e ->
                appendLine(
                    "  ${DiagnosticsStore.formatTime(e.timestampMs)} ${e.processName} " +
                        "reason=${exitLabel(e)} status=${e.status} importance=${e.importance}" +
                        if (e.description.isNotEmpty()) " — ${e.description}" else "",
                )
            }
        }
        appendLine("  (importance >= 400 means Android killed a background/cached process for")
        appendLine("   memory; that is not a crash.)")
        appendLine()
        appendLine("uncaught exceptions:")
        val crashes = readCrashes(context).trim()
        if (crashes.isEmpty()) {
            appendLine("  (none recorded)")
        } else {
            crashes.lineSequence().forEach { appendLine("  $it") }
        }
    }
}