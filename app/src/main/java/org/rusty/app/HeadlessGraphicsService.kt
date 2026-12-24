package org.rusty.app

import android.app.Service
import android.app.Application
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
import android.os.SystemClock
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.rusty.app.graphics.GfxDownloads
import org.rusty.app.graphics.GraphicsHost

/**
 * M4 headless graphics process (`:gfxshot`) — step-1 concurrency gate scaffold.
 * Bound Messenger JSON request/reply; creates an ImageReader-backed Surface, runs the
 * compiled user program through the same GraphicsHost JNI in this separate process, and
 * captures one frame to PNG. No Activity/SurfaceView/focus/keyboard.
 */
class HeadlessGraphicsService : Service() {
    private lateinit var worker: HandlerThread
    private var replyMessenger: Messenger? = null

    override fun onCreate() {
        super.onCreate()
        worker = HandlerThread("gfxshot-worker").apply { start() }
        val handler = Handler(worker.looper) { msg ->
            val replyTo = msg.replyTo
            val request = msg.data.getString(KEY_REQUEST) ?: "{}"
            val response = runCatching { handle(request) }.getOrElse {
                JSONObject()
                    .put("ok", false)
                    .put("code", "gfx_init_failed")
                    .put("message", "${it.javaClass.simpleName}: ${it.message}")
            }
            replyTo?.let { messenger ->
                val reply = Message.obtain(null, MSG_RESPONSE).apply {
                    data = Bundle().apply { putString(KEY_RESPONSE, response.toString()) }
                }
                runCatching { messenger.send(reply) }
            }
            true
        }
        replyMessenger = Messenger(handler)
    }

    override fun onBind(intent: Intent?): IBinder? = replyMessenger?.binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        runCatching { worker.quitSafely() }
        super.onDestroy()
    }

    private fun handle(requestJson: String): JSONObject {
        val startedAt = SystemClock.elapsedRealtime()
        val req = JSONObject(requestJson)
        val requestId = req.optString("requestId", "step1")
        val program = req.getString("program")
        val width = req.getInt("width")
        val height = req.getInt("height")
        val timeoutMs = req.optLong("timeoutMs", 8000L)
        val resultPath = req.optString("resultPath")
        val safeProgram = File(program).canonicalFile
        val appDir = filesDir.canonicalFile
        val nativeDir = File(applicationInfo.nativeLibraryDir).canonicalFile
        val allowed = safeProgram.path.startsWith(appDir.path) || safeProgram.path.startsWith(nativeDir.path)
        if (!allowed || !safeProgram.name.endsWith(".so")) {
            return JSONObject().put("ok", false).put("code", "invalid_argument")
                .put("message", "program must be an app-private or bundled compiled .so")
        }
        val runDir = File(filesDir, "mcp/gfxshot/$requestId").apply {
            deleteRecursively()
            mkdirs()
        }
        val workResult = if (resultPath.isNotEmpty()) resultPath else File(runDir, "result.txt").absolutePath
        File(workResult).apply { parentFile?.mkdirs(); delete() }
        File("$workResult.hb").delete()

        val imagesSeen = AtomicInteger(0)
        val captured = AtomicBoolean(false)
        val captureRef = AtomicReference<Captured?>()
        val captureLatch = CountDownLatch(1)
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        val irThread = HandlerThread("gfxshot-ir").apply { start() }
        val irHandler = Handler(irThread.looper)
        reader.setOnImageAvailableListener({ r ->
            val image = runCatching { r.acquireLatestImage() }.getOrNull()
                ?: return@setOnImageAvailableListener
            imagesSeen.incrementAndGet()
            if (!captured.compareAndSet(false, true)) {
                image.close()
                return@setOnImageAvailableListener
            }
            try {
                captureRef.set(copyImage(image))
                captureLatch.countDown()
            } finally {
                image.close()
            }
        }, irHandler)

        var startOk = false
        var timedOut = false
        try {
            GraphicsHost.reset()
            startOk = GraphicsHost.start(program, reader.surface, width, height, workResult)
            if (!startOk) {
                return JSONObject().put("ok", false).put("code", "gfx_init_failed")
                    .put("message", "GraphicsHost.start returned false")
            }
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (SystemClock.elapsedRealtime() < deadline) {
                if (captureLatch.await(50, TimeUnit.MILLISECONDS)) break
                if (GraphicsHost.exited()) break
            }
            if (captureLatch.count == 1L) timedOut = true
            val capture = captureRef.get()
            val outcome = readOutcome(workResult)
            if (capture == null) {
                val code = when {
                    outcome.startsWith("program panicked") -> "program_panicked"
                    outcome.startsWith("program crashed") -> "program_crashed"
                    outcome.startsWith("wgpu init failed") -> "gfx_init_failed"
                    timedOut -> "gfx_timeout"
                    else -> "no_frame"
                }
                return JSONObject().put("ok", false).put("code", code)
                    .put("outcome", outcome.ifEmpty { "no-result" })
                    .put("imagesSeen", imagesSeen.get())
                    .put("elapsedMs", SystemClock.elapsedRealtime() - startedAt)
            }
            // Graceful stop and wait briefly before replying.
            GraphicsHost.stop()
            val stopEnd = SystemClock.elapsedRealtime() + 2000
            while (!GraphicsHost.exited() && SystemClock.elapsedRealtime() < stopEnd) {
                Thread.sleep(20)
            }
            val finalOutcome = readOutcome(workResult).ifEmpty { outcome }
            val captureMs = SystemClock.elapsedRealtime() - startedAt
            val png = GfxDownloads.encodePng(capture.pixels, width, height)
            val saved = GfxDownloads.saveBytes(this, "m4_step1_gfxshot.png", "image/png", png)
            val serviceReport = buildString {
                appendLine("M4 STEP1 — :gfxshot ImageReader screenshot")
                appendLine("process=${Application.getProcessName()}")
                appendLine("status=CAPTURED")
                appendLine("size=${width}x${height}")
                appendLine("imagesSeen=${imagesSeen.get()}")
                appendLine("captureMs=$captureMs")
                appendLine("rowStride=${capture.rowStride} pixelStride=${capture.pixelStride}")
                appendLine("cornerRgb=${capture.cornerRgb} centerRgb=${capture.centerRgb} nonBackgroundPixels=${capture.nonBackground}")
                appendLine("pngSaved=$saved pngBytes=${png.size} pngSha256=${GfxDownloads.sha256(png)}")
                appendLine("outcome=$finalOutcome")
            }
            GfxDownloads.saveBytes(this, "m4_step1_gfxshot_report.txt", "text/plain", serviceReport.toByteArray())
            return JSONObject()
                .put("ok", true)
                .put("status", "captured")
                .put("process", Application.getProcessName())
                .put("started", startOk)
                .put("width", width)
                .put("height", height)
                .put("imagesSeen", imagesSeen.get())
                .put("captureMs", captureMs)
                .put("elapsedMs", SystemClock.elapsedRealtime() - startedAt)
                .put("rowStride", capture.rowStride)
                .put("pixelStride", capture.pixelStride)
                .put("cornerRgb", capture.cornerRgb)
                .put("centerRgb", capture.centerRgb)
                .put("nonBackgroundPixels", capture.nonBackground)
                .put("pngSaved", saved)
                .put("pngBytes", png.size)
                .put("pngSha256", GfxDownloads.sha256(png))
                .put("outcome", finalOutcome)
        } finally {
            runCatching { if (GraphicsHost.started && !GraphicsHost.exited()) GraphicsHost.stop() }
            runCatching { reader.close() }
            runCatching { irThread.quitSafely() }
        }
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
        return Captured(pixels, image.width, image.height, rowStride, pixelStride, nonBackground, corner, center)
    }

    private fun readOutcome(path: String): String {
        val file = File(path)
        return if (file.isFile) file.readText().trim() else ""
    }

    private data class Captured(
        val pixels: IntArray,
        val width: Int,
        val height: Int,
        val rowStride: Int,
        val pixelStride: Int,
        val nonBackground: Int,
        val cornerRgb: List<Int>,
        val centerRgb: List<Int>,
        val captureMs: Long = 0,
    )

    companion object {
        const val KEY_REQUEST = "request"
        const val KEY_RESPONSE = "response"
        const val MSG_RESPONSE = 2
    }
}
