package org.rusty.app.projects

import java.io.File

/**
 * One-time startup cleanup for build folders left behind by the archived standard
 * winit work. The SDK-only app has no UI that references these private standard target
 * directories, so remove them once (off the UI thread) and record a marker so later
 * startups do not touch the filesystem.
 */
object StandardCleanup {
    private const val MARKER = ".standard-cleanup-done"

    /** Returns true when cleanup ran (even if the folders were already absent). */
    fun runIfNeeded(filesDir: File): Boolean {
        val marker = File(filesDir, "rusty/$MARKER")
        if (marker.isFile) return false
        val dirs = listOf(
            File(filesDir, "rusty/project-target"),
            File(filesDir, "rusty/standard-warm"),
        )
        var ok = true
        for (dir in dirs) {
            if (!dir.exists()) continue
            if (!dir.deleteRecursively()) ok = false
        }
        if (ok) {
            marker.parentFile?.mkdirs()
            runCatching { marker.writeText("v1") }
        }
        return ok
    }
}
