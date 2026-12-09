package org.rusty.app

import android.system.Os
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
 * write them to `filesDir` and load them. Three separate Android mechanisms may
 * interfere: SELinux (`execute` on `app_data_file`), the linker namespace
 * (permitted paths), and Android 14+ read-only dynamic-code-loading (a writable
 * code file may be refused). This POC measures the actual behavior instead of
 * assuming, over a writable-vs-read-only matrix, using both the real native host
 * loader (production path) and `System.load` (classloader namespace).
 *
 * It records results rather than asserting them: findings land in Logcat as
 * `RUSTY_POC_RESULT` and in `getExternalFilesDir()/poc/result.txt`.
 */
@RunWith(AndroidJUnit4::class)
class FilesDirLoadingPocTest {

    private val results = StringBuilder()

    private fun record(line: String) {
        Log.i(TAG, "RUSTY_POC_RESULT $line")
        results.appendLine(line)
    }

    private suspend fun hostLoad(runtime: File, lib: File): Pair<String, String> {
        val controller = ExecutionController(runtime, lib)
        controller.runSample()
        val state = withTimeout(20_000) {
            controller.state.first { it is ExecutionState.Finished || it is ExecutionState.Failed }
        }.toString()
        val output = controller.output.value.trim().replace("\n", " | ")
        return state to output
    }

    private fun makeReadOnly(file: File) {
        Os.chmod(file.absolutePath, "444".toInt(8))
    }

    @Test
    fun loadsCompilerProducedSoFromFilesDir() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val runtimeLib = File(nativeDir, "librusty_runtime.so")
        val programLib = File(nativeDir, "libhello.so")

        val pocDir = File(context.filesDir, "poc").apply { mkdirs() }
        record("device sdk=${android.os.Build.VERSION.SDK_INT} abi=${android.os.Build.SUPPORTED_ABIS[0]}")

        // --- Writable copy in filesDir ---
        val writable = File(pocDir, "libhello-writable.so")
        programLib.copyTo(writable, overwrite = true)
        writable.setWritable(true, true)
        record("writable copy: exists=${writable.exists()} canWrite=${writable.canWrite()}")

        val (wState, wOut) = hostLoad(runtimeLib, writable)
        record("host dlopen (writable) -> $wState | ${wOut.take(200)}")
        record("host dlopen (writable) ${if (wOut.contains("Hello from Rusty!")) "SUCCEEDED" else "FAILED"}")

        val wJava = runCatching { System.load(writable.absolutePath) }
        record("System.load (writable) -> ${wJava.exceptionOrNull()?.let { it::class.java.simpleName + ": " + it.message } ?: "SUCCEEDED"}")

        // --- Read-only copy in filesDir (Android 14+ requirement) ---
        val readonly = File(pocDir, "libhello-readonly.so")
        programLib.copyTo(readonly, overwrite = true)
        makeReadOnly(readonly)
        record("readonly copy: exists=${readonly.exists()} canWrite=${readonly.canWrite()}")

        val (rState, rOut) = hostLoad(runtimeLib, readonly)
        record("host dlopen (readonly) -> $rState | ${rOut.take(200)}")
        record("host dlopen (readonly) ${if (rOut.contains("Hello from Rusty!")) "SUCCEEDED" else "FAILED"}")

        val rJava = runCatching { System.load(readonly.absolutePath) }
        record("System.load (readonly) -> ${rJava.exceptionOrNull()?.let { it::class.java.simpleName + ": " + it.message } ?: "SUCCEEDED"}")

        // --- Execute a binary from filesDir (expected to fail: W^X) ---
        val execCopy = File(pocDir, "runtime-exec.so")
        runtimeLib.copyTo(execCopy, overwrite = true)
        makeReadOnly(execCopy)
        val execResult = runCatching {
            ProcessBuilder(execCopy.absolutePath).redirectErrorStream(true).start().waitFor()
        }
        record("exec(filesDir) -> ${execResult.exceptionOrNull()?.let { it::class.java.simpleName + ": " + it.message } ?: "started, exit=${execResult.getOrNull()}"}")

        val outFile = File(context.getExternalFilesDir(null), "poc/result.txt")
        outFile.parentFile?.mkdirs()
        outFile.writeText(results.toString())
        Log.i(TAG, "RUSTY_POC_RESULT written to ${outFile.absolutePath}")
        Unit
    }

    private companion object {
        const val TAG = "RustyPoc"
    }
}
