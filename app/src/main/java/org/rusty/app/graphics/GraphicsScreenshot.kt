package org.rusty.app.graphics

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/** Captures the currently displayed frame of the embedded TextureView graphics surface. */
object GraphicsScreenshot {
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "rusty-gfx-shot") }

    fun capture(
        context: Context,
        view: TextureView,
        projectName: String,
        onResult: (String?) -> Unit,
    ) {
        val main = Handler(Looper.getMainLooper())
        if (!view.isAvailable || view.width <= 0 || view.height <= 0) {
            onResult(null)
            return
        }
        val bitmap = runCatching { view.bitmap }.getOrNull()
        if (bitmap == null) {
            onResult(null)
            return
        }
        io.execute {
            val saved = runCatching {
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                bitmap.recycle()
                val safe = projectName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "graphics" }
                val name = "$safe-visible-${System.currentTimeMillis()}.png"
                val bytes = out.toByteArray()
                val privateDir = java.io.File(context.filesDir, "mcp/gfx/screenshots").apply { mkdirs() }
                java.io.File(privateDir, name).writeBytes(bytes)
                GfxDownloads.saveBytes(context, name, "image/png", bytes)
            }.getOrNull()
            main.post { onResult(saved) }
        }
    }
}
