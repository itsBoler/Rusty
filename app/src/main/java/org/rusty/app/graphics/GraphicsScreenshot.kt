package org.rusty.app.graphics

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/** Captures the currently displayed frame of the embedded graphics SurfaceView. */
object GraphicsScreenshot {
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "rusty-gfx-shot") }

    fun capture(
        context: Context,
        view: SurfaceView,
        projectName: String,
        onResult: (String?) -> Unit,
    ) {
        val main = Handler(Looper.getMainLooper())
        if (view.width <= 0 || view.height <= 0) {
            onResult(null)
            return
        }
        val bitmap = runCatching {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        }.getOrNull()
        if (bitmap == null) {
            onResult(null)
            return
        }
        runCatching {
            PixelCopy.request(view, bitmap, { result ->
                if (result != PixelCopy.SUCCESS) {
                    bitmap.recycle()
                    onResult(null)
                } else {
                    io.execute {
                        val saved = runCatching {
                            val out = ByteArrayOutputStream()
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                            bitmap.recycle()
                            val safe = projectName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "graphics" }
                            val name = "$safe-visible-${System.currentTimeMillis()}.png"
                            val bytes = out.toByteArray()
                            // Keep an app-private copy for automation/tests too.
                            val privateDir = java.io.File(context.filesDir, "mcp/gfx/screenshots").apply { mkdirs() }
                            val privateFile = java.io.File(privateDir, name)
                            privateFile.writeBytes(bytes)
                            GfxDownloads.saveBytes(context, name, "image/png", bytes)
                        }.getOrNull()
                        main.post { onResult(saved) }
                    }
                }
            }, main)
        }.onFailure {
            bitmap.recycle()
            onResult(null)
        }
    }
}
