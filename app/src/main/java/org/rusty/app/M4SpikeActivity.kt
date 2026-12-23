package org.rusty.app

import android.app.Activity
import android.app.Application
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Gravity
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.rusty.app.graphics.GraphicsHost

/**
 * Throwaway M4 spike: prove an unmodified user wgpu program (bundled libgfx_triangle.so,
 * built by the normal graphics template + SDK) renders offscreen through an
 * ImageReader-backed Surface handed to the existing graphics host in :gfx, and read the
 * frame back to PNG. Writes PNG + report to Download/RustyM4Spike. NOT production code.
 */
class M4SpikeActivity : Activity() {
    private lateinit var status: TextView
    private val main = Handler(Looper.getMainLooper())
    private val done = AtomicBoolean(false)
    private val imagesSeen = AtomicInteger(0)
    private var reader: ImageReader? = null
    private var bgThread: HandlerThread? = null
    private var resultPath = ""
    private var programPath = ""
    private var startedOk = false
    private var t0 = 0L
    private var savedPng = ""
    private var savedReport = ""

    private val width = 640
    private val height = 480

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.BLACK)
            textSize = 13f
            setPadding(28, 28, 28, 28)
            gravity = Gravity.TOP or Gravity.START
        }
        setContentView(status)
        programPath = GraphicsHost.bundledProgram(this, "libgfx_triangle.so")
        resultPath = File(filesDir, "m4spike/result.txt").apply {
            parentFile?.mkdirs()
            delete()
        }.absolutePath
        File("$resultPath.hb").delete()
        status.text = "M4 spike: ImageReader offscreen probe\n" +
            "process=${Application.getProcessName()}\n" +
            "program=$programPath\n" +
            "starting ${width}x${height} RGBA_8888…"
        try {
            val ir = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            reader = ir
            val ht = HandlerThread("m4spike-ir").apply { start() }
            bgThread = ht
            t0 = SystemClock.elapsedRealtime()
            ir.setOnImageAvailableListener({ r ->
                val image = runCatching { r.acquireLatestImage() }.getOrNull()
                    ?: return@setOnImageAvailableListener
                val n = imagesSeen.incrementAndGet()
                if (!done.compareAndSet(false, true)) {
                    image.close()
                    return@setOnImageAvailableListener
                }
                val captureMs = SystemClock.elapsedRealtime() - t0
                val captureInfo = runCatching { captureAndSave(image, captureMs, n) }
                image.close()
                GraphicsHost.stop()
                Thread {
                    val end = SystemClock.elapsedRealtime() + 3_000
                    while (!GraphicsHost.exited() && SystemClock.elapsedRealtime() < end) {
                        Thread.sleep(20)
                    }
                    val outcome = runCatching {
                        if (File(resultPath).isFile) File(resultPath).readText().trim() else "no-result"
                    }.getOrDefault("no-result")
                    val extra = captureInfo.getOrElse { "capture error: ${it.javaClass.simpleName}: ${it.message}" }
                    val report = buildString {
                        appendLine("M4 SPIKE — ImageReader-backed Surface via GraphicsHost (unmodified libgfx_triangle.so)")
                        appendLine("status=CAPTURED")
                        appendLine("process=${Application.getProcessName()}")
                        appendLine("androidSdk=${Build.VERSION.SDK_INT}")
                        appendLine("program=$programPath")
                        appendLine("size=${width}x${height} imageReaderFormat=RGBA_8888")
                        appendLine("started=$startedOk")
                        appendLine("captureMs=$captureMs imagesSeen=$n")
                        appendLine("png=$savedPng")
                        appendLine("outcome=$outcome")
                        append(extra)
                    }
                    savedReport = runCatching { saveBytes("m4_spike_report.txt", "text/plain", report.toByteArray()) }
                        .getOrElse { "save failed: ${it.message}" }
                    main.post {
                        status.text = "M4 spike CAPTURED\n" +
                            "png=$savedPng\nreport=$savedReport\n\n$report"
                    }
                }.start()
            }, Handler(ht.looper))

            GraphicsHost.reset()
            startedOk = GraphicsHost.start(programPath, ir.surface, width, height, resultPath)
            status.append("\nstarted=$startedOk reader=${ir.width}x${ir.height} surface=${ir.surface}")
            main.postDelayed({
                if (done.compareAndSet(false, true)) {
                    val ms = SystemClock.elapsedRealtime() - t0
                    GraphicsHost.stop()
                    val outcome = runCatching {
                        if (File(resultPath).isFile) File(resultPath).readText().trim() else "no-result"
                    }.getOrDefault("no-result")
                    val report = buildString {
                        appendLine("M4 SPIKE — ImageReader-backed Surface via GraphicsHost (unmodified libgfx_triangle.so)")
                        appendLine("status=CAPTURE_TIMEOUT")
                        appendLine("process=${Application.getProcessName()}")
                        appendLine("androidSdk=${Build.VERSION.SDK_INT}")
                        appendLine("program=$programPath")
                        appendLine("size=${width}x${height} imageReaderFormat=RGBA_8888")
                        appendLine("started=$startedOk")
                        appendLine("timeoutMs=$ms imagesSeen=${imagesSeen.get()} outcome=$outcome")
                    }
                    savedReport = runCatching { saveBytes("m4_spike_report.txt", "text/plain", report.toByteArray()) }
                        .getOrElse { "save failed: ${it.message}" }
                    status.text = "M4 spike TIMEOUT\nreport=$savedReport\n$report"
                }
            }, 10_000)
        } catch (t: Throwable) {
            val report = "M4 SPIKE — ImageReader offscreen probe\nstatus=ERROR\nprocess=${Application.getProcessName()}\n" +
                "error=${t.javaClass.simpleName}: ${t.message}\n"
            savedReport = runCatching { saveBytes("m4_spike_report.txt", "text/plain", report.toByteArray()) }
                .getOrElse { "save failed: ${it.message}" }
            status.text = "M4 spike ERROR\n$report\n$savedReport"
        }
    }

    override fun onDestroy() {
        runCatching { if (done.get() && startedOk) GraphicsHost.stop() }
        runCatching { reader?.close() }
        runCatching { bgThread?.quitSafely() }
        super.onDestroy()
    }

    private fun captureAndSave(image: Image, captureMs: Long, n: Int): String {
        val plane = image.planes[0]
        val buf = plane.buffer
        val iw = image.width
        val ih = image.height
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val pixels = IntArray(iw * ih)
        val row = ByteArray(rowStride)
        var nonBackground = 0
        var cornerR = -1
        var cornerG = -1
        var cornerB = -1
        var centerR = -1
        var centerG = -1
        var centerB = -1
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
                if (x == 0 && y == 0) {
                    cornerR = r; cornerG = g; cornerB = b
                }
                if (x == iw / 2 && y == ih / 2) {
                    centerR = r; centerG = g; centerB = b
                }
                if (kotlin.math.abs(r - cornerR) + kotlin.math.abs(g - cornerG) + kotlin.math.abs(b - cornerB) > 30) {
                    nonBackground++
                }
            }
        }
        val bmp = Bitmap.createBitmap(pixels, iw, ih, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        val png = out.toByteArray()
        savedPng = saveBytes("m4_spike_triangle_${iw}x${ih}.png", "image/png", png)
        return buildString {
            appendLine("image=${image.width}x${image.height} format=${image.format} planeCount=${image.planes.size}")
            appendLine("rowStride=$rowStride pixelStride=$pixelStride")
            appendLine("cornerRgb=$cornerR,$cornerG,$cornerB centerRgb=$centerR,$centerG,$centerB nonBackgroundPixels=$nonBackground")
            appendLine("pngBytes=${png.size} captureImagesSeen=$n captureAtMs=$captureMs")
            appendLine("bitmap=${bmp.width}x${bmp.height} config=${bmp.config}")
        }
    }

    private fun saveBytes(name: String, mime: String, bytes: ByteArray): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val dir = File(getExternalFilesDir(null), "RustyM4Spike").apply { mkdirs() }
            val file = File(dir, name)
            file.writeBytes(bytes)
            return file.absolutePath
        }
        val resolver = contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/RustyM4Spike")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MediaStore insert failed for $name")
        resolver.openOutputStream(uri)?.use { it.write(bytes) }
            ?: throw IllegalStateException("openOutputStream failed for $name")
        val doneValues = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        resolver.update(uri, doneValues, null, null)
        return "Download/RustyM4Spike/$name"
    }
}
