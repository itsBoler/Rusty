package org.rusty.app

import android.app.NativeActivity
import android.os.Bundle
import android.os.Process
import android.system.Os
import android.util.Log

/**
 * Hosts a standard `winit` + `android-activity` program in the dedicated `:gfxna` process.
 *
 * `NativeActivity` loads `librusty_trampoline.so` (declared via `android.app.lib_name`
 * meta-data). Before `super.onCreate`, we point the trampoline at the compiled user
 * library; the trampoline forwards `ANativeActivity_onCreate` to the user `.so`, which
 * owns the window and the real `winit` event loop.
 */
class StandardGraphicsActivity : NativeActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val program = intent.getStringExtra(EXTRA_PROGRAM).orEmpty()
        if (program.isEmpty()) {
            Log.e(LOG_TAG, "missing EXTRA_PROGRAM for StandardGraphicsActivity")
            finish()
            return
        }
        Os.setenv("RUSTY_USER_LIB", program, false)
        intent.getStringExtra(EXTRA_PROJECT_DIR)
            ?.takeIf { it.isNotEmpty() }
            ?.let { Os.setenv("RUSTY_PROJECT_DIR", it, false) }
        Log.i(LOG_TAG, "starting standard winit program: $program")
        super.onCreate(savedInstanceState)
    }

    override fun onDestroy() {
        super.onDestroy()
        // This process is dedicated to the standard graphics session. A winit event loop
        // can only be created once per process, so exit it for the next Run.
        Process.killProcess(Process.myPid())
    }

    companion object {
        private const val LOG_TAG = "RustyStandard"
        const val EXTRA_PROGRAM = "program"
        const val EXTRA_PROJECT_DIR = "projectDir"
    }
}
