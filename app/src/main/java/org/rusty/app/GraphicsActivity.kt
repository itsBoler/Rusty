package org.rusty.app

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import java.io.File
import org.json.JSONObject
import org.rusty.app.graphics.GfxStatusStore
import org.rusty.app.graphics.GraphicsHost
import org.rusty.app.export.StandaloneExport
import org.rusty.app.graphics.GraphicsTouch

/**
 * Graphics viewport. Runs in a **separate process** (`android:process=":gfx"`) so a
 * panic, abort, segfault or hang in user graphics code can only kill `:gfx`, never the
 * editor. The user code runs on a host worker thread; Stop signals it, then (if it does
 * not exit) kills the `:gfx` process. The outcome is returned to the editor so it is
 * never silent.
 *
 * This is crash isolation, **not** a security sandbox.
 */
class GraphicsActivity : ComponentActivity(), SurfaceHolder.Callback {

    private lateinit var surfaceView: SurfaceView
    private var status: TextView? = null
    private var exportMode = false
    private lateinit var programPath: String
    private var projectName: String = ""
    private var statsPath: String = ""
    private var lastPublishedStats: String? = null
    private var resultPath: String = ""
    private var lastWidth = 0
    private var lastHeight = 0
    private var stopping = false
    private var paused = false
    private var autoStopMs = 0L
    private var startedThisActivity = false
    private val handler = Handler(Looper.getMainLooper())

    private val poll = object : Runnable {
        override fun run() {
            if (GraphicsHost.started && GraphicsHost.exited()) {
                val outcome = readOutcome()
                    ?: "program exited without an outcome (no result recorded)"
                publishStatsIfPresent()
                val state = when {
                    outcome.startsWith("program panicked") || outcome.startsWith("program crashed") -> "crashed"
                    outcome.startsWith("stopped by user") -> "stopped"
                    else -> "finished"
                }
                val crash = if (state == "crashed") GraphicsExit.humanize(outcome) else null
                if (exportMode) {
                    if (state == "crashed") {
                        Log.e(StandaloneExport.LOG_TAG, "program crashed: ${crash ?: outcome} ($outcome)")
                    } else {
                        Log.i(StandaloneExport.LOG_TAG, "program ended: $outcome")
                    }
                } else {
                    GfxStatusStore.updateVisible(
                        this@GraphicsActivity, state,
                        project = projectName.ifEmpty { null },
                        outcome = outcome,
                        crashReason = crash,
                    )
                    setStatus(outcome)
                    setResult(RESULT_OK, Intent().putExtra(EXTRA_OUTCOME, outcome))
                }
                finishViewport()
                return
            }
            publishStatsIfPresent()
            if (!stopping) watchdog()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        programPath = intent.getStringExtra(EXTRA_PROGRAM)
            ?: GraphicsHost.bundledProgram(this, "libgfx_triangle.so")
        projectName = intent.getStringExtra(EXTRA_PROJECT) ?: ""
        resultPath = intent.getStringExtra(EXTRA_RESULT_PATH) ?: ""
        autoStopMs = intent.getLongExtra(EXTRA_AUTO_STOP_MS, 0L)
        exportMode = intent.getBooleanExtra(EXTRA_EXPORT_MODE, false)
        // The :gfx process is reused across programs; clear the previous run's state and
        // outcome so this activity always starts its own program.
        GraphicsHost.reset()
        startedThisActivity = false
        if (resultPath.isNotEmpty()) {
            File(resultPath).delete()
            File("$resultPath.hb").delete()
        }
        statsPath = File(filesDir, "mcp/gfx/visible-${projectName.ifEmpty { "gfx" }}.json").absolutePath
        File(statsPath).delete()
        lastPublishedStats = null

        if (exportMode) {
            StandaloneExport.enableImmersive(this)
            onBackPressedDispatcher.addCallback(
                this,
                object : OnBackPressedCallback(true) {
                    override fun handleOnBackPressed() {
                        closeExport()
                    }
                },
            )
        }
        surfaceView = SurfaceView(this)
        if (exportMode) surfaceView.setBackgroundColor(Color.BLACK)
        surfaceView.holder.addCallback(this)
        surfaceView.setOnTouchListener { view, event ->
            if (GraphicsHost.started && !GraphicsHost.exited()) {
                GraphicsTouch.forward(event, view.width, view.height, lastWidth, lastHeight) { kind, id, x, y ->
                    GraphicsHost.touch(kind, id, x, y)
                }
            }
            true
        }

        if (exportMode) {
            // Exported graphics apps show only the program's surface: no status text or
            // Stop/Restart controls (those belong to Run inside Rusty's editor).
            setContentView(surfaceView)
        } else {
            val statusView = TextView(this).apply {
                setTextColor(Color.parseColor("#C9CFD9"))
                setTypeface(Typeface.MONOSPACE)
                textSize = 13f
                setPadding(dp(16), dp(10), dp(16), dp(4))
                text = "Idle"
            }
            status = statusView
            val stop = controlButton("Stop", primary = false).apply { setOnClickListener { stopProgram() } }
            val restart = controlButton("Restart", primary = true).apply { setOnClickListener { restart() } }
            val controls = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(6), dp(12), dp(16))
                addView(stop, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
                addView(restart, LinearLayout.LayoutParams(0, dp(48), 1f))
            }
            val root = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#0B0D10"))
                addView(
                    surfaceView,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
                )
                addView(statusView)
                addView(controls)
            }
            setContentView(root)
        }
        handler.post(poll)
    }

    private fun controlButton(text: String, primary: Boolean): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 15f
            setTextColor(if (primary) Color.parseColor("#1B0F09") else Color.parseColor("#ECEEF2"))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                if (primary) {
                    setColor(Color.parseColor("#E58A5E"))
                } else {
                    setColor(Color.parseColor("#1E232A"))
                    setStroke(2, Color.parseColor("#303744"))
                }
            }
            stateListAnimator = null
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(10), 0, dp(10), 0)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun readOutcome(): String? {
        if (resultPath.isEmpty()) return null
        val file = File(resultPath)
        if (!file.isFile) return null
        return file.readText().trim().lines().lastOrNull()?.ifBlank { null }
    }

    private fun watchdog() {
        if (paused || resultPath.isEmpty() || !GraphicsHost.started) return
        val hb = File("$resultPath.hb")
        if (hb.isFile && System.currentTimeMillis() - hb.lastModified() > 10_000) {
            setStatus("program not responding — tap Stop")
        }
    }

    private fun setStatus(text: String) {
        if (exportMode) return
        runOnUiThread { status?.text = text }
    }

    private fun finishViewport() {
        if (exportMode) finishAndRemoveTask() else finish()
    }

    private fun closeExport() {
        stopping = true
        if (resultPath.isNotEmpty() && !GraphicsHost.exited()) {
            runCatching { File(resultPath).writeText("stopped by user\n") }
        }
        GraphicsHost.stop()
        finishViewport()
        // If the user program ignores stop, make sure the exported app still closes.
        Thread {
            Thread.sleep(1500)
            if (!GraphicsHost.exited()) Process.killProcess(Process.myPid())
        }.start()
    }

    private fun startProgram(width: Int, height: Int) {
        stopping = false
        startedThisActivity = true
        // Clear any outcome from a previous run so a crash that never writes one cannot
        // surface a stale message.
        if (resultPath.isNotEmpty()) {
            File(resultPath).delete()
            File("$resultPath.hb").delete()
        }
        statsPath = File(filesDir, "mcp/gfx/visible-${projectName.ifEmpty { "gfx" }}.json").absolutePath
        File(statsPath).delete()
        lastPublishedStats = null
        val ok = GraphicsHost.start(programPath, surfaceView.holder.surface, width, height, resultPath, statsPath, 3000)
        if (ok) {
            GfxStatusStore.updateVisible(this, "running", project = projectName.ifEmpty { null })
        }
        setStatus(if (ok) "Running" else "Failed to load program")
        if (!ok) {
            if (exportMode) {
                Log.e(StandaloneExport.LOG_TAG, "failed to load graphics program: $programPath")
            } else {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_OUTCOME, "failed to load graphics program"))
            }
            handler.postDelayed({ finishViewport() }, 400)
            return
        }
        // Test hook: stop ourselves after a delay so the hang/kill path is exercisable
        // without driving the UI (the instrumentation test process is separate from :gfx).
        if (ok && autoStopMs > 0) {
            handler.postDelayed({ stopProgram() }, autoStopMs)
        }
    }

    private fun publishStatsIfPresent() {
        val stats = GfxStatusStore.readStatsFile(File(statsPath)) ?: return
        val text = stats.toString()
        if (text == lastPublishedStats) return
        lastPublishedStats = text
        GfxStatusStore.updateVisible(
            this, if (GraphicsHost.exited()) "finished" else "running",
            project = projectName.ifEmpty { null }, frameStats = stats,
        )
    }

    private fun stopProgram() {
        if (stopping) return
        stopping = true
        // Record a user stop so the editor can distinguish it from a crash.
        if (resultPath.isNotEmpty() && !GraphicsHost.exited()) {
            runCatching { File(resultPath).writeText("stopped by user\n") }
        }
        GraphicsHost.stop()
        setStatus("Stopping…")
        handler.postDelayed({
            if (!GraphicsHost.exited()) {
                // User code is hung; kill the whole :gfx process. The editor survives.
                Process.killProcess(Process.myPid())
            }
        }, 2_000)
    }

    private fun restart() {
        GraphicsHost.stop()
        handler.postDelayed({
            val w = if (lastWidth > 0) lastWidth else surfaceView.width
            val h = if (lastHeight > 0) lastHeight else surfaceView.height
            when {
                GraphicsHost.exited() && w > 0 && h > 0 -> startProgram(w, h)
                !GraphicsHost.exited() -> Process.killProcess(Process.myPid())
            }
        }, 800)
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        lastWidth = width
        lastHeight = height
        if (!startedThisActivity) {
            startProgram(width, height)
        } else {
            GraphicsHost.event(GraphicsHost.EVENT_RESIZED, width, height)
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        GraphicsHost.event(GraphicsHost.EVENT_DESTROYED)
    }

    override fun onPause() {
        super.onPause()
        paused = true
        GraphicsHost.event(GraphicsHost.EVENT_PAUSE)
    }

    override fun onResume() {
        super.onResume()
        paused = false
        if (exportMode) StandaloneExport.hideSystemBars(this)
        GraphicsHost.event(GraphicsHost.EVENT_RESUME)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (exportMode && hasFocus) StandaloneExport.hideSystemBars(this)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        GraphicsHost.stop()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PROGRAM = "program"
        const val EXTRA_PROJECT = "project"
        const val EXTRA_RESULT_PATH = "resultPath"
        const val EXTRA_OUTCOME = "outcome"
        /** Test-only: stop the program automatically after this many milliseconds. */
        const val EXTRA_AUTO_STOP_MS = "autoStopMs"
        /** Exported-app mode: surface only, immersive, no status/Stop/Restart controls. */
        const val EXTRA_EXPORT_MODE = "exportMode"
    }
}