package org.rusty.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.rusty.app.graphics.GfxDownloads
import org.rusty.app.graphics.GfxStatusStore
import org.rusty.app.graphics.GraphicsHost

/**
 * M4 headless graphics process (`:gfxshot`). Bound Messenger JSON request/reply; creates
 * an ImageReader-backed Surface and runs the compiled user program through GraphicsHost in
 * this separate process (never touches visible :gfx / UI). Modes:
 *  - screenshot: capture one PNG frame
 *  - frame_stats: run the fixed measurement window and return SDK stats
 *  - run: drain frames until program exits or stop is signaled
 */
class HeadlessGraphicsService : Service() {
    private lateinit var worker: HandlerThread
    private lateinit var handler: Handler
    private var replyMessenger: Messenger? = null
    private val busy = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)
    private val activeRequestId = AtomicReference<String?>(null)
    private val activeWorkResult = AtomicReference<String?>(null)

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(
            NotificationChannel(CHANNEL, "AI graphics", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            },
        )
        worker = HandlerThread("gfxshot-worker").apply { start() }
        handler = Handler(worker.looper) { msg ->
            when (msg.what) {
                MSG_REQUEST -> {
                    val replyTo = msg.replyTo
                    val request = msg.data.getString(KEY_REQUEST) ?: "{}"
                    Thread {
                        val response = try {
                            handle(request)
                        } catch (t: Throwable) {
                            errorJson("gfx_init_failed", "${t.javaClass.simpleName}: ${t.message}")
                        }
                        replyTo?.let { m ->
                            runCatching {
                                m.send(
                                    Message.obtain(null, MSG_RESPONSE).apply {
                                        data = Bundle().apply { putString(KEY_RESPONSE, response.toString()) }
                                    },
                                )
                            }
                        }
                    }.start()
                }
                MSG_STOP -> {
                    stopRequested.set(true)
                    runCatching { GraphicsHost.stop() }
                    val rid = msg.data.getString(KEY_REQUEST_ID) ?: activeRequestId.get()
                    // If the program ignores the stop event, kill only :gfxshot after grace.
                    handler.postDelayed({
                        if (GraphicsHost.started && !GraphicsHost.exited()) {
                            activeWorkResult.get()?.let { rp ->
                                runCatching { File("$rp.watchdog").writeText("stopped") }
                            }
                            runCatching {
                                GfxStatusStore.updateHeadless(
                                    this, "stopped", requestId = rid,
                                    error = errorJson("stopped", "headless graphics stop grace expired"),
                                )
                            }
                            Process.killProcess(Process.myPid())
                        }
                    }, 2000)
                }
            }
            true
        }
        replyMessenger = Messenger(handler)
    }

    override fun onBind(intent: Intent?): IBinder? = replyMessenger?.binder
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        runCatching { stopForeground(true) }
        runCatching { GraphicsHost.stop() }
        runCatching { worker.quitSafely() }
        super.onDestroy()
    }

    private fun errorJson(code: String, message: String): JSONObject =
        JSONObject().put("ok", false).put("code", code).put("message", message)

    private fun handle(requestJson: String): JSONObject {
        val req = JSONObject(requestJson)
        val requestId = req.optString("requestId", "req")
        val mode = req.optString("mode", "screenshot")
        val project = req.optString("project")
        if (!busy.compareAndSet(false, true)) {
            return errorJson("gfxshot_busy", "Another headless graphics operation is active")
        }
        activeRequestId.set(requestId)
        stopRequested.set(false)
        val startedAt = SystemClock.elapsedRealtime()
        val program = req.getString("program")
        val width = req.getInt("width")
        val height = req.getInt("height")
        val timeoutMs = req.optLong("timeoutMs", 10_000L)
        val windowMs = req.optInt("measurementWindowMs", 3000).coerceIn(500, 10_000)
        val resultPath = req.optString("resultPath")
        val statsPath = req.optString("statsPath")
        val safeProgram = File(program).canonicalFile
        val appDir = filesDir.canonicalFile
        val nativeDir = File(applicationInfo.nativeLibraryDir).canonicalFile
        val allowed = safeProgram.path.startsWith(appDir.path) || safeProgram.path.startsWith(nativeDir.path)
        if (!allowed || !safeProgram.name.endsWith(".so")) {
            busy.set(false)
            return errorJson("invalid_argument", "program must be an app-private or bundled compiled .so")
        }
        val runDir = File(filesDir, "mcp/gfx/$requestId").apply { mkdirs() }
        val workResult = resultPath.ifEmpty { File(runDir, "result.txt").absolutePath }
        activeWorkResult.set(workResult)
        File("$workResult.watchdog").delete()
        File(workResult).apply { parentFile?.mkdirs(); delete() }
        File("$workResult.hb").delete()
        val workStats = statsPath.ifEmpty {
            if (mode == "screenshot") "" else File(runDir, "stats.json").absolutePath
        }
        if (workStats.isNotEmpty()) File(workStats).delete()

        if (mode == "run") {
            runCatching { startForeground(NOTIF_ID, foregroundNotification(project)) }
        }
        GfxStatusStore.updateHeadless(
            this, "running", project = project.ifEmpty { null }, mode = mode,
            requestId = requestId, error = null,
        )

        val imagesSeen = AtomicInteger(0)
        val captured = AtomicBoolean(false)
        val captureRef = AtomicReference<Captured?>()
        val captureLatch = CountDownLatch(1)
        val drainOnly = mode != "screenshot"
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        val irThread = HandlerThread("gfxshot-ir").apply { start() }
        val irHandler = Handler(irThread.looper)
        val frameIndex = req.optInt("frameIndex", 0)
        val timeOffsetMs = req.optLong("timeOffsetMs", 0L)
        val startAt = SystemClock.elapsedRealtime()
        reader.setOnImageAvailableListener({ r ->
            val image = runCatching { r.acquireLatestImage() }.getOrNull()
                ?: return@setOnImageAvailableListener
            val n = imagesSeen.incrementAndGet()
            try {
                if (drainOnly) return@setOnImageAvailableListener
                val elapsed = SystemClock.elapsedRealtime() - startAt
                val targetReached = if (frameIndex > 0) {
                    n - 1 >= frameIndex
                } else {
                    elapsed >= timeOffsetMs
                }
                if (targetReached && captured.compareAndSet(false, true)) {
                    captureRef.set(copyImage(image))
                    captureLatch.countDown()
                }
            } finally {
                image.close()
            }
        }, irHandler)

        var startOk = false
        try {
            GraphicsHost.reset()
            startOk = GraphicsHost.start(safeProgram.absolutePath, reader.surface, width, height, workResult, workStats, windowMs)
            if (!startOk) {
                return finishHeadlessError(requestId, project, mode, "gfx_init_failed", "GraphicsHost.start returned false", imagesSeen, startedAt)
            }
            return when (mode) {
                "screenshot" -> doScreenshot(
                    requestId, project, program, width, height, timeoutMs, frameIndex, timeOffsetMs,
                    workResult, workStats, reader, imagesSeen, captureRef, captureLatch, startedAt,
                )
                "frame_stats" -> doFrameStats(
                    requestId, project, width, height, windowMs, timeoutMs, workResult, workStats,
                    imagesSeen, startedAt,
                )
                "run" -> doRun(
                    requestId, project, width, height, windowMs, workResult, workStats, imagesSeen, startedAt,
                )
                else -> finishHeadlessError(requestId, project, mode, "invalid_argument", "Unknown mode: $mode", imagesSeen, startedAt)
            }
        } finally {
            runCatching { if (GraphicsHost.started && !GraphicsHost.exited()) GraphicsHost.stop() }
            runCatching { reader.close() }
            runCatching { irThread.quitSafely() }
            if (mode == "run") runCatching { stopForeground(true) }
            busy.set(false)
            activeRequestId.set(null)
            activeWorkResult.set(null)
        }
    }

    private fun doScreenshot(
        requestId: String, project: String, program: String, width: Int, height: Int, timeoutMs: Long,
        frameIndex: Int, timeOffsetMs: Long, workResult: String, workStats: String, reader: ImageReader,
        imagesSeen: AtomicInteger, captureRef: AtomicReference<Captured?>, captureLatch: CountDownLatch,
        startedAt: Long,
    ): JSONObject {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var timedOut = false
        while (SystemClock.elapsedRealtime() < deadline) {
            if (captureLatch.await(50, TimeUnit.MILLISECONDS)) break
            if (GraphicsHost.exited()) break
        }
        if (captureLatch.count == 1L) timedOut = true
        val capture = captureRef.get()
        val outcome = readOutcome(workResult)
        if (capture == null) {
            if (timedOut) runCatching { File("$workResult.watchdog").writeText("gfx_timeout") }
            val code = when {
                outcome.startsWith("program panicked") -> "program_panicked"
                outcome.startsWith("program crashed") -> "program_crashed"
                outcome.startsWith("wgpu init failed") -> "gfx_init_failed"
                timedOut -> "gfx_timeout"
                else -> "no_frame"
            }
            stopAndWaitOrKill()
            return finishHeadlessError(requestId, project, "screenshot", code, outcome.ifEmpty { code }, imagesSeen, startedAt)
        }
        stopAndWaitOrKill()
        val finalOutcome = readOutcome(workResult).ifEmpty { outcome }
        val png = GfxDownloads.encodePng(capture.pixels, width, height)
        if (png.size > MAX_PNG_BYTES) {
            return finishHeadlessError(requestId, project, "screenshot", "screenshot_too_large", "PNG exceeds 8 MiB; reduce width/height", imagesSeen, startedAt)
        }
        val safeProject = project.ifEmpty { "graphics" }.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val stamp = System.currentTimeMillis()
        val pngName = "$safeProject-$stamp-${width}x${height}.png"
        val saved = GfxDownloads.saveBytes(this, pngName, "image/png", png)
        val privatePng = File(filesDir, "mcp/gfx/screenshots/$requestId.png").apply {
            parentFile?.mkdirs()
            writeBytes(png)
        }
        val captureMs = capture.captureMs.takeIf { it > 0 } ?: (SystemClock.elapsedRealtime() - startedAt)
        val meta = JSONObject()
            .put("project", project)
            .put("width", width)
            .put("height", height)
            .put("pngBytes", png.size)
            .put("pngSha256", GfxDownloads.sha256(png))
            .put("savedPath", saved)
            .put("capturedAtMs", captureMs)
            .put("frameIndex", frameIndex)
            .put("imagesSeen", imagesSeen.get())
            .put("imageFormat", "RGBA_8888")
            .put("rowStride", capture.rowStride)
            .put("pixelStride", capture.pixelStride)
            .put("cornerRgb", capture.cornerRgb)
            .put("centerRgb", capture.centerRgb)
            .put("nonBackgroundPixels", capture.nonBackground)
            .put("elapsedMs", SystemClock.elapsedRealtime() - startedAt)
        GfxStatusStore.updateHeadless(
            this, "finished", project = project.ifEmpty { null }, mode = "screenshot",
            requestId = requestId, outcome = finalOutcome.ifEmpty { "captured" }, screenshot = meta, error = null,
        )
        return JSONObject()
            .put("ok", true)
            .put("metadata", meta)
            .put("pngPrivate", privatePng.absolutePath)
            .put("outcome", finalOutcome)
    }

    private fun doFrameStats(
        requestId: String, project: String, width: Int, height: Int, windowMs: Int, timeoutMs: Long,
        workResult: String, workStats: String, imagesSeen: AtomicInteger, startedAt: Long,
    ): JSONObject {
        val deadline = SystemClock.elapsedRealtime() + windowMs + maxOf(timeoutMs, 15_000L)
        var stats: JSONObject? = null
        var timedOut = false
        while (SystemClock.elapsedRealtime() < deadline) {
            val s = GfxStatusStore.readStatsFile(File(workStats))
            if (s != null && s.optBoolean("windowComplete", false)) {
                stats = s
                break
            }
            if (GraphicsHost.exited()) {
                stats = GfxStatusStore.readStatsFile(File(workStats))
                break
            }
            Thread.sleep(50)
        }
        if (stats == null && !GraphicsHost.exited()) {
            timedOut = true
            runCatching { File("$workResult.watchdog").writeText("gfx_timeout") }
        }
        stopAndWaitOrKill()
        val outcome = readOutcome(workResult)
        if (outcome.startsWith("program panicked")) {
            return finishHeadlessError(requestId, project, "frame_stats", "program_panicked", outcome, imagesSeen, startedAt)
        }
        if (outcome.startsWith("program crashed")) {
            return finishHeadlessError(requestId, project, "frame_stats", "program_crashed", outcome, imagesSeen, startedAt)
        }
        stats = stats ?: GfxStatusStore.readStatsFile(File(workStats))
        if (stats == null && timedOut) {
            return finishHeadlessError(requestId, project, "frame_stats", "gfx_timeout",
                "Headless graphics frame-stats window timed out", imagesSeen, startedAt)
        }
        if (stats == null) {
            return finishHeadlessError(requestId, project, "frame_stats", "stats_unavailable",
                if (outcome.isNotEmpty()) outcome else "program produced no frame stats", imagesSeen, startedAt)
        }
        val intervals = stats.optInt("intervals", 0)
        if (intervals <= 0 && !stats.optBoolean("windowComplete", false)) {
            return finishHeadlessError(requestId, project, "frame_stats", "no_frames", outcome.ifEmpty { "no frames" }, imagesSeen, startedAt)
        }
        val result = JSONObject(stats.toString())
            .put("project", project)
            .put("width", width)
            .put("height", height)
            .put("elapsedMs", SystemClock.elapsedRealtime() - startedAt)
        GfxStatusStore.updateHeadless(
            this, "finished", project = project.ifEmpty { null }, mode = "frame_stats",
            requestId = requestId, outcome = outcome.ifEmpty { "finished" }, frameStats = stats, error = null,
        )
        return JSONObject().put("ok", true).put("stats", result)
    }

    private fun doRun(
        requestId: String, project: String, width: Int, height: Int, windowMs: Int, workResult: String,
        workStats: String, imagesSeen: AtomicInteger, startedAt: Long,
    ): JSONObject {
        val deadline = SystemClock.elapsedRealtime() + 24L * 3600 * 1000 // stop/crash drives end
        while (!GraphicsHost.exited() && SystemClock.elapsedRealtime() < deadline && !stopRequested.get()) {
            val stats = GfxStatusStore.readStatsFile(File(workStats))
            if (stats != null && stats.optBoolean("windowComplete", false)) {
                GfxStatusStore.updateHeadless(
                    this, "running", project = project.ifEmpty { null }, mode = "run",
                    requestId = requestId, frameStats = stats,
                )
            }
            Thread.sleep(100)
        }
        if (stopRequested.get() && !GraphicsHost.exited()) {
            stopAndWaitOrKill()
        }
        val outcome = when {
            stopRequested.get() -> "stopped by user"
            readOutcome(workResult).isNotEmpty() -> readOutcome(workResult)
            else -> if (GraphicsHost.exited()) "program exited without an outcome" else "stopped by user"
        }
        val stats = GfxStatusStore.readStatsFile(File(workStats))
        val failed = outcome.startsWith("program panicked") || outcome.startsWith("program crashed") ||
            outcome.startsWith("wgpu init failed") || outcome.startsWith("no host window")
        val state = if (stopRequested.get()) "stopped" else if (failed) "crashed" else "finished"
        val crash = if (failed) GraphicsExit.humanize(outcome) else null
        GfxStatusStore.updateHeadless(
            this, state, project = project.ifEmpty { null }, mode = "run", requestId = requestId,
            outcome = outcome, crashReason = crash, frameStats = stats,
        )
        val resp = JSONObject()
            .put("ok", true)
            .put("outcome", outcome)
            .put("state", state)
            .put("failed", failed)
            .put("imagesSeen", imagesSeen.get())
            .put("elapsedMs", SystemClock.elapsedRealtime() - startedAt)
        stats?.let { resp.put("stats", it) }
        return resp
    }

    private fun stopAndWaitOrKill() {
        runCatching { GraphicsHost.stop() }
        val end = SystemClock.elapsedRealtime() + 2000
        while (!GraphicsHost.exited() && SystemClock.elapsedRealtime() < end) {
            Thread.sleep(20)
        }
        // Hung user program that ignores stop: kill only :gfxshot.
        if (!GraphicsHost.exited()) {
            Process.killProcess(Process.myPid())
        }
    }

    private fun finishHeadlessError(
        requestId: String, project: String, mode: String, code: String, message: String,
        imagesSeen: AtomicInteger, startedAt: Long,
    ): JSONObject {
        val err = errorJson(code, message)
        GfxStatusStore.updateHeadless(
            this, if (code == "program_crashed" || code == "program_panicked") "crashed" else "finished",
            project = project.ifEmpty { null }, mode = mode, requestId = requestId,
            outcome = message, crashReason = if (code == "program_crashed") GraphicsExit.humanize(message) else null,
            error = err,
        )
        return err.put("imagesSeen", imagesSeen.get())
            .put("elapsedMs", SystemClock.elapsedRealtime() - startedAt)
    }

    private fun copyImage(image: Image): Captured {
        val plane = image.planes[0]
        val buf = plane.buffer
        val iw = image.width
        val ih = image.height
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val pixels = IntArray(iw * ih)
        val row = ByteArray(rowStride)
        var nonBackground = 0
        var corner = listOf(0, 0, 0)
        var center = listOf(0, 0, 0)
        val limit = buf.limit()
        for (y in 0 until ih) {
            val base = y * rowStride
            val len = minOf(rowStride, limit - base)
            if (len <= 0) break
            buf.position(base)
            buf.get(row, 0, len)
            for (x in 0 until iw) {
                val off = x * pixelStride
                val r = if (off + 3 < len) row[off].toInt() and 0xff else 0
                val g = if (off + 3 < len) row[off + 1].toInt() and 0xff else 0
                val b = if (off + 3 < len) row[off + 2].toInt() and 0xff else 0
                val a = if (off + 3 < len) row[off + 3].toInt() and 0xff else 255
                pixels[y * iw + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                if (x == 0 && y == 0) corner = listOf(r, g, b)
                if (x == iw / 2 && y == ih / 2) center = listOf(r, g, b)
                if (kotlin.math.abs(r - corner[0]) + kotlin.math.abs(g - corner[1]) + kotlin.math.abs(b - corner[2]) > 30) {
                    nonBackground++
                }
            }
        }
        return Captured(
            pixels, image.width, image.height, rowStride, pixelStride, nonBackground, corner, center, 0L,
        )
    }

    private fun readOutcome(path: String): String {
        val file = File(path)
        return if (file.isFile) file.readText().trim() else ""
    }

    private fun foregroundNotification(project: String?): android.app.Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Rusty")
            .setContentText("AI graphics run" + (project?.let { ": $it" } ?: ""))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    private data class Captured(
        val pixels: IntArray,
        val width: Int,
        val height: Int,
        val rowStride: Int,
        val pixelStride: Int,
        val nonBackground: Int,
        val cornerRgb: List<Int>,
        val centerRgb: List<Int>,
        val captureMs: Long,
    )

    companion object {
        const val CHANNEL = "rusty-gfxshot"
        const val NOTIF_ID = 4201
        const val KEY_REQUEST = "request"
        const val KEY_RESPONSE = "response"
        const val KEY_REQUEST_ID = "requestId"
        const val MSG_REQUEST = 1
        const val MSG_RESPONSE = 2
        const val MSG_STOP = 3
        const val MAX_PNG_BYTES = 8 * 1024 * 1024
    }
}
