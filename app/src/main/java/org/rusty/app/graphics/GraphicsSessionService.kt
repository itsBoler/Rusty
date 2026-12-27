package org.rusty.app.graphics

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import androidx.core.os.BundleCompat
import java.io.File
import org.json.JSONObject
import org.rusty.app.GraphicsExit

/**
 * Visible graphics viewport host. Runs in **its own `:gfx` process** so a panic, abort,
 * segfault or hang in user graphics code can only kill this process, never the editor.
 * The main process owns the SurfaceView and sends its Surface + resize/pause/resume/stop
 * messages over a Messenger; the program keeps running across split/fullscreen mode
 * changes, layout resizes and rotation (same Surface, resize events only).
 */
class GraphicsSessionService : Service() {
    private lateinit var worker: HandlerThread
    private lateinit var handler: Handler
    private var reply: Messenger? = null
    private var replyMessenger: Messenger? = null

    private var active = false
    private var outcomeSent = false
    private var projectName = ""
    private var programPath = ""
    private var resultPath = ""
    private var statsPath = ""
    private var outputPath = ""
    private var lastPublishedStats: String? = null
    private var startedAt = 0L

    private val poll = object : Runnable {
        override fun run() {
            if (!active) return
            publishStatsIfPresent()
            if (GraphicsHost.exited()) {
                finishWithOutcome()
                return
            }
            handler.postDelayed(this, 150)
        }
    }

    private val stopKill = Runnable {
        if (active && !GraphicsHost.exited()) {
            // Hung user program: kill only this :gfx process; the editor survives.
            Process.killProcess(Process.myPid())
        }
    }

    override fun onCreate() {
        super.onCreate()
        worker = HandlerThread("rusty-gfx-session").apply { start() }
        handler = Handler(worker.looper) { msg ->
            when (msg.what) {
                MSG_START -> handleStart(msg)
                MSG_RESIZE -> {
                    if (GraphicsHost.started && !GraphicsHost.exited()) {
                        GraphicsHost.event(
                            GraphicsHost.EVENT_RESIZED,
                            msg.data.getInt(KEY_WIDTH),
                            msg.data.getInt(KEY_HEIGHT),
                        )
                    }
                }
                MSG_PAUSE -> if (GraphicsHost.started && !GraphicsHost.exited()) {
                    GraphicsHost.event(GraphicsHost.EVENT_PAUSE)
                }
                MSG_RESUME -> if (GraphicsHost.started && !GraphicsHost.exited()) {
                    GraphicsHost.event(GraphicsHost.EVENT_RESUME)
                }
                MSG_TOUCH -> {
                    if (GraphicsHost.started && !GraphicsHost.exited()) {
                        val d = msg.data
                        GraphicsHost.touch(
                            d.getInt(KEY_TOUCH_KIND),
                            d.getInt(KEY_POINTER_ID),
                            d.getFloat(KEY_TOUCH_X),
                            d.getFloat(KEY_TOUCH_Y),
                        )
                    }
                }
                MSG_STOP -> handleStop()
            }
            true
        }
        replyMessenger = Messenger(handler)
    }

    override fun onBind(intent: Intent?): IBinder? = replyMessenger?.binder
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        handler.removeCallbacks(poll)
        handler.removeCallbacks(stopKill)
        if (active) {
            if (resultPath.isNotEmpty() && !GraphicsHost.exited()) {
                runCatching { File(resultPath).writeText("stopped by user\n") }
            }
            runCatching {
                GfxStatusStore.updateVisible(
                    this, "stopped", project = projectName.ifEmpty { null },
                    outcome = "stopped by user", crashReason = null,
                )
            }
            runCatching { GraphicsHost.stop() }
            // Leaving the editor/unbinding while a program is still rendering: do not
            // leave a hung user loop running in a cached :gfx process.
            if (!GraphicsHost.exited()) Process.killProcess(Process.myPid())
        }
        active = false
        runCatching { GraphicsHost.reset() }
        runCatching { worker.quitSafely() }
        super.onDestroy()
        // The service's process is dedicated to graphics hosting. Once the client has
        // unbound (editor closed / session torn down), terminate it so no idle `:gfx`
        // process lingers and the next graphics run starts from a clean native state.
        Process.killProcess(Process.myPid())
    }

    private fun handleStart(msg: Message) {
        val data = msg.data
        val surface = BundleCompat.getParcelable(data, KEY_SURFACE, Surface::class.java)
        val program = data.getString(KEY_PROGRAM)
        if (surface == null || program.isNullOrEmpty()) {
            sendOutcome("failed to load graphics program (missing surface or program)")
            return
        }
        reply = msg.replyTo
        projectName = data.getString(KEY_PROJECT).orEmpty()
        programPath = program
        resultPath = data.getString(KEY_RESULT_PATH).orEmpty()
        statsPath = data.getString(KEY_STATS_PATH).orEmpty()
        outputPath = data.getString(KEY_OUTPUT_PATH).orEmpty()
        val width = data.getInt(KEY_WIDTH, 0).coerceAtLeast(1)
        val height = data.getInt(KEY_HEIGHT, 0).coerceAtLeast(1)
        val windowMs = data.getInt(KEY_WINDOW_MS, 3000)

        handler.removeCallbacks(poll)
        handler.removeCallbacks(stopKill)
        if (resultPath.isNotEmpty()) {
            File(resultPath).delete()
            File("$resultPath.hb").delete()
        }
        if (statsPath.isNotEmpty()) {
            File(statsPath).parentFile?.mkdirs()
            File(statsPath).delete()
        }
        if (resultPath.isNotEmpty()) File(resultPath).parentFile?.mkdirs()
        lastPublishedStats = null
        outcomeSent = false
        active = true
        startedAt = SystemClock.elapsedRealtime()

        GraphicsHost.reset()
        if (outputPath.isNotEmpty()) {
            File(outputPath).parentFile?.mkdirs()
            runCatching { GraphicsHost.redirectOutput(outputPath) }
        }
        val ok = runCatching {
            GraphicsHost.start(programPath, surface, width, height, resultPath, statsPath, windowMs)
        }.getOrDefault(false)
        if (!ok) {
            active = false
            GfxStatusStore.updateVisible(
                this, "crashed", project = projectName.ifEmpty { null },
                outcome = "failed to load graphics program",
                crashReason = "failed to load graphics program",
            )
            sendOutcome("failed to load graphics program")
            return
        }
        GfxStatusStore.updateVisible(
            this, "running", project = projectName.ifEmpty { null },
            crashReason = null,
        )
        runCatching {
            reply?.send(Message.obtain(null, MSG_STARTED).apply { replyTo = null })
        }
        handler.postDelayed(poll, 100)
    }

    private fun handleStop() {
        if (!active) return
        if (resultPath.isNotEmpty() && !GraphicsHost.exited()) {
            runCatching { File(resultPath).writeText("stopped by user\n") }
        }
        GraphicsHost.stop()
        handler.removeCallbacks(stopKill)
        handler.postDelayed(stopKill, 2_000)
    }

    private fun publishStatsIfPresent() {
        if (statsPath.isEmpty()) return
        val stats = GfxStatusStore.readStatsFile(File(statsPath)) ?: return
        val text = stats.toString()
        if (text == lastPublishedStats) return
        lastPublishedStats = text
        GfxStatusStore.updateVisible(
            this, if (GraphicsHost.exited()) "finished" else "running",
            project = projectName.ifEmpty { null }, frameStats = stats,
        )
    }

    private fun finishWithOutcome() {
        if (!active || outcomeSent) return
        outcomeSent = true
        active = false
        handler.removeCallbacks(poll)
        handler.removeCallbacks(stopKill)
        publishStatsIfPresent()
        val outcome = readOutcome(resultPath)
            .ifEmpty { "program exited without an outcome (no result recorded)" }
        val state = when {
            outcome.startsWith("program panicked") || outcome.startsWith("program crashed") ||
                outcome.startsWith("wgpu init failed") || outcome.startsWith("failed") -> "crashed"
            outcome.startsWith("stopped by user") -> "stopped"
            else -> "finished"
        }
        val crash = if (state == "crashed") GraphicsExit.humanize(outcome) else null
        val stats = if (statsPath.isNotEmpty()) GfxStatusStore.readStatsFile(File(statsPath)) else null
        GfxStatusStore.updateVisible(
            this, state, project = projectName.ifEmpty { null },
            outcome = outcome, crashReason = crash, frameStats = stats,
        )
        sendOutcome(outcome)
    }

    private fun sendOutcome(outcome: String) {
        runCatching {
            reply?.send(
                Message.obtain(null, MSG_OUTCOME).apply {
                    data = Bundle().apply { putString(KEY_OUTCOME, outcome) }
                },
            )
        }
    }

    private fun readOutcome(path: String): String {
        if (path.isEmpty()) return ""
        val file = File(path)
        if (!file.isFile) return ""
        return runCatching { file.readText().trim().lines().lastOrNull().orEmpty() }.getOrDefault("")
    }

    companion object {
        const val MSG_START = 1
        const val MSG_RESIZE = 2
        const val MSG_PAUSE = 3
        const val MSG_RESUME = 4
        const val MSG_STOP = 5
        const val MSG_TOUCH = 6
        const val MSG_STARTED = 10
        const val MSG_OUTCOME = 11

        const val KEY_PROGRAM = "program"
        const val KEY_PROJECT = "project"
        const val KEY_SURFACE = "surface"
        const val KEY_WIDTH = "width"
        const val KEY_HEIGHT = "height"
        const val KEY_RESULT_PATH = "resultPath"
        const val KEY_STATS_PATH = "statsPath"
        const val KEY_OUTPUT_PATH = "outputPath"
        const val KEY_WINDOW_MS = "windowMs"
        const val KEY_OUTCOME = "outcome"
        const val KEY_TOUCH_KIND = "touchKind"
        const val KEY_POINTER_ID = "pointerId"
        const val KEY_TOUCH_X = "touchX"
        const val KEY_TOUCH_Y = "touchY"
    }
}
