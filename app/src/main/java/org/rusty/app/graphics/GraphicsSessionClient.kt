package org.rusty.app.graphics

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import android.view.Surface
import java.io.File
import java.io.RandomAccessFile
import org.json.JSONObject
import org.rusty.app.BuildConfig
import org.rusty.app.GraphicsExit

/**
 * Main-process client for [GraphicsSessionService] (separate `:gfx` process).
 * Owns the visible session lifecycle, streams program stdout/stderr + frame stats back to
 * the editor, and reconciles outcomes/crashes through the shared result file and
 * ApplicationExitInfo if the `:gfx` process dies.
 */
class GraphicsSessionClient(
    context: Context,
    private val projectName: String,
) {
    data class Config(
        val programPath: String,
        val resultPath: String,
        val statsPath: String,
        val outputPath: String,
        val windowMs: Int = 3000,
    )

    var onStarted: (() -> Unit)? = null
    var onOutcome: ((String) -> Unit)? = null
    var onOutput: ((String) -> Unit)? = null
    var onStats: ((JSONObject?) -> Unit)? = null
    /** Called when the old Surface was destroyed (app backgrounded) and a new one exists. */
    var onSurfaceRestored: (() -> Unit)? = null

    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val incoming = Messenger(Handler(Looper.getMainLooper()) { msg ->
        when (msg.what) {
            GraphicsSessionService.MSG_STARTED -> {
                if (active) onStarted?.invoke()
            }
            GraphicsSessionService.MSG_OUTCOME -> {
                if (active && !outcomeHandled) {
                    finishOutcome(msg.data.getString(GraphicsSessionService.KEY_OUTCOME).orEmpty())
                }
            }
        }
        true
    })

    private var service: Messenger? = null
    private var bound = false
    private var active = false
    private var startSent = false
    private var outcomeHandled = false
    private var config: Config? = null
    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var surfaceLost = false
    private var startedAt = 0L
    private var outputOffset = 0
    private var lastStatsText: String? = null
    private val pendingStartOnce = Runnable { maybeStart() }

    private var connection: ServiceConnection? = null

    private fun isCurrent(conn: ServiceConnection): Boolean = connection === conn

    private inner class Connection : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (!isCurrent(this)) return
            service = Messenger(binder)
            maybeStart()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            if (!isCurrent(this)) return
            service = null
            // The :gfx process died (crash/kill). Drop the binding so a later Run or
            // Restart binds a fresh process instead of reusing a dead connection.
            unbindQuietly()
            if (active && !outcomeHandled) finishFromDisconnect()
        }

        override fun onBindingDied(name: ComponentName) {
            if (!isCurrent(this)) return
            service = null
            unbindQuietly()
            if (active && !outcomeHandled) finishFromDisconnect()
        }

        override fun onNullBinding(name: ComponentName) {
            if (!isCurrent(this)) return
            service = null
            unbindQuietly()
            finishOutcome("failed to start graphics service")
        }
    }

    private val poll = object : Runnable {
        override fun run() {
            if (!active) return
            pollOutputs(flush = false)
            pollStats()
            if (active) handler.postDelayed(this, 150)
        }
    }

    fun isActive(): Boolean = active

    fun start(
        newConfig: Config,
        initialSurface: Surface? = null,
        initialWidth: Int = 0,
        initialHeight: Int = 0,
    ) {
        config = newConfig
        File(newConfig.resultPath).parentFile?.mkdirs()
        File(newConfig.statsPath).parentFile?.mkdirs()
        File(newConfig.outputPath).parentFile?.mkdirs()
        File(newConfig.resultPath).delete()
        File("${newConfig.resultPath}.hb").delete()
        File(newConfig.statsPath).delete()
        File(newConfig.outputPath).delete()
        outputOffset = 0
        lastStatsText = null
        active = true
        startSent = false
        outcomeHandled = false
        surfaceLost = false
        startedAt = System.currentTimeMillis()
        if (initialSurface != null) {
            surface = initialSurface
            width = initialWidth
            height = initialHeight
        }
        onStats?.invoke(null)
        bindService()
        maybeStart()
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, 100)
    }

    /** Start again after a prior run ended (no rebuild): reuses the current Surface. */
    fun restart(newConfig: Config) = start(newConfig, surface, width, height)

    fun onSurfaceAvailable(newSurface: Surface, w: Int, h: Int) {
        val wasLost = surfaceLost && startSent && active
        surface = newSurface
        if (w > 0) width = w
        if (h > 0) height = h
        surfaceLost = false
        if (wasLost) {
            onSurfaceRestored?.invoke()
        } else {
            maybeStart()
        }
    }

    fun onSurfaceChanged(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val changed = w != width || h != height
        width = w
        height = h
        if (!active) return
        if (!startSent) {
            maybeStart()
            return
        }
        if (changed) {
            val bundle = Bundle().apply {
                putInt(GraphicsSessionService.KEY_WIDTH, w)
                putInt(GraphicsSessionService.KEY_HEIGHT, h)
            }
            send(Message.obtain(null, GraphicsSessionService.MSG_RESIZE).apply { this.data = bundle })
        }
    }

    fun onSurfaceDestroyed() {
        if (active && startSent) {
            send(Message.obtain(null, GraphicsSessionService.MSG_PAUSE))
        }
        surface = null
        if (active && startSent) surfaceLost = true
    }

    /** Forward a touch event (surface pixels) to the `:gfx` program. */
    fun touch(kind: Int, pointerId: Int, x: Float, y: Float) {
        if (BuildConfig.DEBUG) testTouchObserver?.invoke(kind, pointerId, x, y)
        if (!active || !startSent) return
        val bundle = Bundle().apply {
            putInt(GraphicsSessionService.KEY_TOUCH_KIND, kind)
            putInt(GraphicsSessionService.KEY_POINTER_ID, pointerId)
            putFloat(GraphicsSessionService.KEY_TOUCH_X, x)
            putFloat(GraphicsSessionService.KEY_TOUCH_Y, y)
        }
        send(Message.obtain(null, GraphicsSessionService.MSG_TOUCH).apply { data = bundle })
    }

    fun pause() {
        if (active && startSent) send(Message.obtain(null, GraphicsSessionService.MSG_PAUSE))
    }

    fun resume() {
        if (active && startSent) send(Message.obtain(null, GraphicsSessionService.MSG_RESUME))
    }

    fun stop() {
        if (active && !outcomeHandled) {
            if (service != null) {
                send(Message.obtain(null, GraphicsSessionService.MSG_STOP))
            } else {
                finishFromDisconnect()
            }
        }
    }

    fun release() {
        handler.removeCallbacks(poll)
        handler.removeCallbacks(pendingStartOnce)
        if (active && !outcomeHandled && service != null) {
            send(Message.obtain(null, GraphicsSessionService.MSG_STOP))
        }
        active = false
        outcomeHandled = true
        surface = null
        config = null
        unbindQuietly()
    }

    private fun bindService() {
        if (bound) return
        val intent = Intent(appContext, GraphicsSessionService::class.java)
        val conn = Connection()
        connection = conn
        bound = runCatching {
            appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) {
            if (connection === conn) connection = null
            finishOutcome("failed to start graphics service")
        }
    }

    private fun unbindQuietly() {
        val conn = connection
        connection = null
        if (bound && conn != null) {
            runCatching { appContext.unbindService(conn) }
        }
        bound = false
    }

    private fun maybeStart() {
        val cfg = config ?: return
        val svc = service ?: return
        val surf = surface ?: return
        if (!active || startSent || width <= 0 || height <= 0) return
        val data = Bundle().apply {
            putString(GraphicsSessionService.KEY_PROGRAM, cfg.programPath)
            putString(GraphicsSessionService.KEY_PROJECT, projectName)
            putParcelable(GraphicsSessionService.KEY_SURFACE, surf)
            putInt(GraphicsSessionService.KEY_WIDTH, width)
            putInt(GraphicsSessionService.KEY_HEIGHT, height)
            putString(GraphicsSessionService.KEY_RESULT_PATH, cfg.resultPath)
            putString(GraphicsSessionService.KEY_STATS_PATH, cfg.statsPath)
            putString(GraphicsSessionService.KEY_OUTPUT_PATH, cfg.outputPath)
            putInt(GraphicsSessionService.KEY_WINDOW_MS, cfg.windowMs)
        }
        val msg = Message.obtain(null, GraphicsSessionService.MSG_START).apply {
            this.data = data
            replyTo = incoming
        }
        if (send(msg)) startSent = true
    }

    private fun send(msg: Message): Boolean {
        val svc = service ?: return false
        return runCatching {
            svc.send(msg)
            true
        }.getOrDefault(false)
    }

    private fun pollOutputs(flush: Boolean) {
        val cfg = config ?: return
        if (cfg.outputPath.isEmpty()) return
        val file = File(cfg.outputPath)
        if (!file.isFile) return
        val raf = runCatching { RandomAccessFile(file, "r") }.getOrNull() ?: return
        try {
            while (true) {
                val length = raf.length()
                if (length < outputOffset) outputOffset = 0
                if (length <= outputOffset) return
                val available = (length - outputOffset).coerceAtMost(64 * 1024).toInt()
                raf.seek(outputOffset.toLong())
                val buf = ByteArray(available)
                var read = 0
                while (read < available) {
                    val n = raf.read(buf, read, available - read)
                    if (n <= 0) break
                    read += n
                }
                if (read <= 0) return
                var end = read
                if (!flush) {
                    var nl = read - 1
                    while (nl >= 0 && buf[nl] != '\n'.code.toByte()) nl--
                    if (nl < 0) return
                    end = nl + 1
                }
                val delta = String(buf, 0, end, Charsets.UTF_8)
                outputOffset += end
                if (delta.isNotEmpty()) onOutput?.invoke(delta)
                if (!flush) return
            }
        } catch (_: Throwable) {
            // Partial reads/writes while the :gfx process is being killed are ignored.
        } finally {
            runCatching { raf.close() }
        }
    }

    private fun pollStats() {
        val cfg = config ?: return
        if (cfg.statsPath.isEmpty()) return
        val file = File(cfg.statsPath)
        if (!file.isFile) return
        val text = runCatching { file.readText() }.getOrNull() ?: return
        if (text == lastStatsText) return
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
        lastStatsText = text
        onStats?.invoke(obj)
    }

    private fun finishFromDisconnect() {
        val cfg = config
        val fileOutcome = cfg?.resultPath?.let { path ->
            File(path).takeIf { it.isFile }?.let { f ->
                runCatching { f.readText().trim().lines().lastOrNull().orEmpty() }.getOrNull()
            }
        }.orEmpty()
        val outcome = fileOutcome.ifBlank {
            GraphicsExit.describe(appContext, startedAt) ?: "program crashed (graphics process exited)"
        }
        finishOutcome(outcome)
    }

    private fun finishOutcome(rawOutcome: String) {
        if (outcomeHandled) return
        outcomeHandled = true
        pollOutputs(flush = true)
        pollStats()
        active = false
        handler.removeCallbacks(poll)
        val outcome = rawOutcome.trim().ifEmpty {
            "program exited without an outcome (no result recorded)"
        }
        onOutcome?.invoke(outcome)
    }

    companion object {
        /** Test-only observer for touch forwarding; never used in production paths. */
        @Volatile
        var testTouchObserver: ((Int, Int, Float, Float) -> Unit)? = null
    }

}
