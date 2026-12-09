package org.rusty.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.exec.ExecutionController
import org.rusty.app.exec.ExecutionState

/**
 * Proof-of-concept: can a compiler-produced `.so` be loaded from app-private
 * storage (`filesDir`) on this device/API level?
 *
 * The designed-but-unverified path for on-device compiled user libraries is to
 * write them to `filesDir` and `dlopen` them. Android's SELinux policy retains
 * `file:execute` on `app_data_file` for `targetSdk >= 29`, but the linker
 * namespace and read-only-code-loading rules may still block it. This POC runs
 * the real native loader against a `filesDir` copy and records the actual result
 * (to Logcat and to a file) instead of assuming.
 *
 * It deliberately does not assert a specific outcome: its job is to record
 * evidence. Results appear in Logcat as `RUSTY_POC_RESULT` and in
 * `getExternalFilesDir()/poc/result.txt`.
 */
@RunWith(AndroidJUnit4::class)
class FilesDirLoadingPocTest {

    private val results = StringBuilder()

    private fun record(line: String) {
        Log.i(TAG, line)
        results.appendLine(line)
    }

    @Test
    fun loadsCompilerProducedSoFromFilesDir() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val runtimeLib = File(nativeDir, "librusty_runtime.so")
        val programLib = File(nativeDir, "libhello.so")

        val pocDir = File(context.filesDir, "poc").apply { mkdirs() }
        val programCopy = File(pocDir, "libhello.so")
        programLib.copyTo(programCopy, overwrite = true)
        record("RUSTY_POC_RESULT copied compiler-produced .so to ${programCopy.absolutePath}")
        record("RUSTY_POC_RESULT filesDir copy exists=${programCopy.exists()} canRead=${programCopy.canRead()} canExecute=${programCopy.canExecute()}")

        // 1) Load from filesDir through the real native host loader (the production path).
        val controller = ExecutionController(runtimeLib, programCopy)
        controller.runSample()
        val state = withTimeout(20_000) {
            controller.state.first { it is ExecutionState.Finished || it is ExecutionState.Failed }
        }
        val output = controller.output.value
        record("RUSTY_POC_RESULT host-from-filesDir state=$state exit=${(state as? ExecutionState.Finished)?.exitCode}")
        record("RUSTY_POC_RESULT host-from-filesDir output=${output.trim().replace("\n", " | ")}")
        record("RUSTY_POC_RESULT filesDir dlopen ${if (output.contains("Hello from Rusty!")) "SUCCEEDED" else "FAILED"}")

        // 2) Load the same copy via the Java loader (System.load -> dlopen).
        val javaLoad = runCatching { System.load(programCopy.absolutePath) }
        record("RUSTY_POC_RESULT System.load(filesDir) = ${javaLoad.exceptionOrNull()?.toString() ?: "SUCCEEDED"}")

        // 3) Attempt to execute a binary copied into filesDir (expected to fail: W^X).
        val execCopy = File(pocDir, "librusty_runtime.so")
        runtimeLib.copyTo(execCopy, overwrite = true)
        val execResult = runCatching {
            ProcessBuilder(execCopy.absolutePath).redirectErrorStream(true).start().waitFor()
        }
        record("RUSTY_POC_RESULT exec(filesDir) = ${execResult.exceptionOrNull()?.toString() ?: "started, exit=${execResult.getOrNull()}"}")

        val outFile = File(context.getExternalFilesDir(null), "poc/result.txt")
        outFile.parentFile?.mkdirs()
        outFile.writeText(results.toString())
        Log.i(TAG, "RUSTY_POC_RESULT written to ${outFile.absolutePath}")
    }

    private companion object {
        const val TAG = "RustyPoc"
    }
}
