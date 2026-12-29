package org.rusty.app

import android.app.NativeActivity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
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
 * `winit` event loop. The window itself is sized like Rusty's graphics viewport and the
 * viewport chrome is layered above it by [StandardViewportChrome].
 */
class StandardGraphicsActivity : NativeActivity() {
    private var resultPath: String = ""
    private var chrome: StandardViewportChrome? = null
    private var geometryReceiverRegistered = false

    private val geometryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_VIEWPORT_GEOMETRY) return
            chrome?.updateGeometry(
                StandardEditorGeometry(
                    width = intent.getIntExtra(EXTRA_EDITOR_WIDTH, 0),
                    height = intent.getIntExtra(EXTRA_EDITOR_HEIGHT, 0),
                    originX = intent.getIntExtra(EXTRA_EDITOR_ORIGIN_X, 0),
                    originY = intent.getIntExtra(EXTRA_EDITOR_ORIGIN_Y, 0),
                    density = intent.getFloatExtra(EXTRA_EDITOR_DENSITY, 0f),
                ),
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val program = intent.getStringExtra(EXTRA_PROGRAM).orEmpty()
        resultPath = intent.getStringExtra(EXTRA_RESULT_PATH).orEmpty()
        if (program.isEmpty()) {
            Log.e(LOG_TAG, "missing EXTRA_PROGRAM for StandardGraphicsActivity")
            writeResultIfAbsent("Failed: missing program")
            finish()
            return
        }
        val launchId = intent.getStringExtra(EXTRA_LAUNCH_ID).orEmpty()
        // Always overwrite stale RUSTY_* values. If Android ever recreates this Activity
        // in the same process (or an old process was not fully gone), setenv(..., false)
        // would keep the previous project's library path and silently run the wrong .so.
        setEnv("RUSTY_USER_LIB", program)
        setEnv("RUSTY_PROJECT_DIR", intent.getStringExtra(EXTRA_PROJECT_DIR))
        setEnv("RUSTY_OUTPUT_PATH", intent.getStringExtra(EXTRA_OUTPUT_PATH))
        setEnv("RUSTY_RESULT_PATH", intent.getStringExtra(EXTRA_RESULT_PATH))
        setEnv("RUSTY_LAUNCH_ID", launchId)

        val projectName = intent.getStringExtra(EXTRA_PROJECT_NAME)
            ?.takeIf { it.isNotEmpty() }
            ?: "standard app"
        val initialState = StandardViewportState.fromJson(
            intent.getStringExtra(EXTRA_VIEWPORT_STATE),
        ) ?: StandardViewportState()
        val initialGeometry = StandardEditorGeometry(
            width = intent.getIntExtra(EXTRA_EDITOR_WIDTH, 0),
            height = intent.getIntExtra(EXTRA_EDITOR_HEIGHT, 0),
            originX = intent.getIntExtra(EXTRA_EDITOR_ORIGIN_X, 0),
            originY = intent.getIntExtra(EXTRA_EDITOR_ORIGIN_Y, 0),
            density = intent.getFloatExtra(EXTRA_EDITOR_DENSITY, 0f),
        )
        val statePath = intent.getStringExtra(EXTRA_VIEWPORT_STATE_PATH).orEmpty()
        val probePath = intent.getStringExtra(EXTRA_VIEWPORT_PROBE_PATH).orEmpty()

        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        Log.i(
            LOG_TAG,
            "starting standard winit program: $program launch=${launchId.ifEmpty { "-" }} pid=${Process.myPid()}",
        )
        super.onCreate(savedInstanceState)

        val controller = StandardViewportChrome(
            activity = this,
            initialState = initialState,
            initialGeometry = initialGeometry,
            stateFilePath = statePath,
            probeFilePath = probePath,
            projectName = projectName,
            onStop = { sendRunCommand(StandardRunCommandReceiver.ACTION_STOP) },
            onRestart = { sendRunCommand(StandardRunCommandReceiver.ACTION_RESTART) },
        )
        chrome = controller
        controller.applyInitialLayout()
        runCatching {
            registerReceiver(geometryReceiver, IntentFilter(ACTION_VIEWPORT_GEOMETRY))
            geometryReceiverRegistered = true
        }.onFailure { Log.w(LOG_TAG, "could not register viewport geometry receiver", it) }
        window.decorView.post { controller.attachIfReady() }
    }

    private fun setEnv(key: String, value: String?) {
        runCatching {
            val clean = value?.takeIf { it.isNotEmpty() }
            if (clean != null) {
                Os.setenv(key, clean, true)
            } else {
                Os.unsetenv(key)
            }
        }.onFailure { Log.w(LOG_TAG, "could not update $key", it) }
    }

    private fun sendRunCommand(action: String) {
        runCatching {
            sendBroadcast(
                Intent(this, StandardRunCommandReceiver::class.java).setAction(action),
            )
        }.onFailure { Log.w(LOG_TAG, "could not send standard run command $action", it) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        chrome?.onWindowFocusChanged(hasFocus)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        chrome?.onConfigurationChanged()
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
        if (geometryReceiverRegistered) {
            geometryReceiverRegistered = false
            runCatching { unregisterReceiver(geometryReceiver) }
        }
        chrome?.dispose()
        chrome = null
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
        const val EXTRA_LAUNCH_ID = "launchId"
        const val EXTRA_PROJECT_DIR = "projectDir"
        const val EXTRA_OUTPUT_PATH = "outputPath"
        const val EXTRA_RESULT_PATH = "resultPath"
        const val EXTRA_PROJECT_NAME = "projectName"
        const val EXTRA_VIEWPORT_STATE = "viewportState"
        const val EXTRA_VIEWPORT_STATE_PATH = "viewportStatePath"
        const val EXTRA_VIEWPORT_PROBE_PATH = "viewportProbePath"
        const val EXTRA_EDITOR_WIDTH = "editorWidth"
        const val EXTRA_EDITOR_HEIGHT = "editorHeight"
        const val EXTRA_EDITOR_ORIGIN_X = "editorOriginX"
        const val EXTRA_EDITOR_ORIGIN_Y = "editorOriginY"
        const val EXTRA_EDITOR_DENSITY = "editorDensity"
        const val ACTION_VIEWPORT_GEOMETRY = "org.rusty.app.action.STANDARD_VIEWPORT_GEOMETRY"
    }
}
