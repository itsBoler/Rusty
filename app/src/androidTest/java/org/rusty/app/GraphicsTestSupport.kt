package org.rusty.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

/**
 * Helpers for driving `GraphicsActivity`, which runs in the separate `:gfx` process.
 *
 * The instrumentation process is the app's **main** process, so it cannot read the
 * graphics process's statics. Tests therefore observe outcomes through shared files and
 * the process list: a result file proves the program ran/ended, and the survival of the
 * main process proves a user-program crash was contained.
 */
object GraphicsTestSupport {
    val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    fun resultFile(name: String): File =
        File(context.filesDir, "validation/gfx/$name.txt").apply { parentFile?.mkdirs() }

    fun program(name: String): File =
        File(context.applicationInfo.nativeLibraryDir, "lib$name.so")

    /** Launch the viewport for [program], optionally auto-stopping after [autoStopMs]. */
    fun launch(
        program: File,
        result: File,
        autoStopMs: Long = 0,
        exportMode: Boolean = false,
        probePath: File? = null,
    ) {
        runCatching { awaitGfxGone(30_000) }
        result.delete()
        File("${result.absolutePath}.hb").delete()
        val intent = Intent(context, GraphicsActivity::class.java)
            .putExtra(GraphicsActivity.EXTRA_PROGRAM, program.absolutePath)
            .putExtra(GraphicsActivity.EXTRA_RESULT_PATH, result.absolutePath)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (autoStopMs > 0) intent.putExtra(GraphicsActivity.EXTRA_AUTO_STOP_MS, autoStopMs)
        if (exportMode) intent.putExtra(GraphicsActivity.EXTRA_EXPORT_MODE, true)
        if (probePath != null) intent.putExtra(GraphicsActivity.EXTRA_TEST_PROBE_PATH, probePath.absolutePath)
        context.startActivity(intent)
    }

    /** Wait until the result file satisfies [predicate] (default: non-empty). */
    fun awaitResult(
        result: File,
        timeoutMs: Long = 30_000,
        predicate: (String) -> Boolean = { it.isNotEmpty() },
    ): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last = ""
        while (System.currentTimeMillis() < deadline) {
            if (result.isFile) {
                last = result.readText().trim()
                if (predicate(last)) return last
            }
            Thread.sleep(100)
        }
        throw AssertionError("timed out waiting for ${result.name} (last='$last')")
    }

    fun gfxProcessAlive(): Boolean {
        val am = context.getSystemService(ActivityManager::class.java) ?: return false
        val name = "${context.packageName}:gfx"
        return am.runningAppProcesses?.any { it.processName == name } == true
    }

    fun mainProcessAlive(): Boolean {
        val am = context.getSystemService(ActivityManager::class.java) ?: return false
        return am.runningAppProcesses?.any { it.processName == context.packageName } == true
    }

    fun awaitGfxStarted(timeoutMs: Long = 10_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (gfxProcessAlive()) return
            Thread.sleep(100)
        }
        throw AssertionError(":gfx process did not start")
    }

    fun awaitGfxGone(timeoutMs: Long = 30_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!gfxProcessAlive()) return
            Thread.sleep(100)
        }
        throw AssertionError(":gfx process did not exit")
    }
}