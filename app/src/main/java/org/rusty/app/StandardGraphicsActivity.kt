package org.rusty.app

import android.app.NativeActivity
import android.os.Bundle
import android.os.Process
import android.system.Os
import android.util.Log
import java.io.File

/**
 * Hosts a standard `winit` + `android-activity` program in the dedicated `:gfxna` process.
 *
 * `NativeActivity` loads `librusty_trampoline.so` (declared via `android.app.lib_name`
 * meta-data). Before `super.onCreate`, we point the trampoline at the compiled user
 * library, project directory, output log and result file; the trampoline forwards
 * `ANativeActivity_onCreate` to the user `.so`, which owns the window and the real
 * `winit` event loop.
 */
class StandardGraphicsActivity : NativeActivity() {
    private var resultPath: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        val program = intent.getStringExtra(EXTRA_PROGRAM).orEmpty()
        if (program.isEmpty()) {
            Log.e(LOG_TAG, "missing EXTRA_PROGRAM for StandardGraphicsActivity")
            writeResultIfAbsent("Failed: missing program")
            finish()
            return
        }
        resultPath = intent.getStringExtra(EXTRA_RESULT_PATH).orEmpty()
        Os.setenv("RUSTY_USER_LIB", program, false)
        intent.getStringExtra(EXTRA_PROJECT_DIR)
            ?.takeIf { it.isNotEmpty() }
            ?.let { Os.setenv("RUSTY_PROJECT_DIR", it, false) }
        intent.getStringExtra(EXTRA_OUTPUT_PATH)
            ?.takeIf { it.isNotEmpty() }
            ?.let { Os.setenv("RUSTY_OUTPUT_PATH", it, false) }
        intent.getStringExtra(EXTRA_RESULT_PATH)
            ?.takeIf { it.isNotEmpty() }
            ?.let { Os.setenv("RUSTY_RESULT_PATH", it, false) }
        Log.i(LOG_TAG, "starting standard winit program: $program")
        super.onCreate(savedInstanceState)
    }

    private fun writeResultIfAbsent(value: String) {
        if (resultPath.isEmpty()) return
        runCatching {
            val file = File(resultPath)
            if (!file.exists()) {
                file.parentFile?.mkdirs()
                file.writeText("$value\n")
            }
        }.onFailure { Log.w(LOG_TAG, "could not write standard result", it) }
    }

    override fun onDestroy() {
        // Normal exit (including a caught winit panic) finishes the Activity; a native
        // crash never reaches here and is classified from process death/exit reasons.
        writeResultIfAbsent("finished")
        super.onDestroy()
        // This process is dedicated to the standard graphics session. A winit event loop
        // can only be created once per process, so exit it for the next Run.
        Process.killProcess(Process.myPid())
    }

    companion object {
        private const val LOG_TAG = "RustyStandard"
        const val EXTRA_PROGRAM = "program"
        const val EXTRA_PROJECT_DIR = "projectDir"
        const val EXTRA_OUTPUT_PATH = "outputPath"
        const val EXTRA_RESULT_PATH = "resultPath"
    }
}
