package org.rusty.app

import org.json.JSONObject
import org.rusty.app.ui.ViewportOrientation
import org.rusty.app.ui.WindowNorm

/**
 * Viewport chrome state shared by the editor workspace, [StandardRunSession] and the
 * `:gfxna` NativeActivity window. Kept as plain data so it can be written to a small
 * state file between processes and mirrored back into the editor's workspace.
 */
data class StandardViewportState(
    val mode: String = "floating",
    val norm: WindowNorm = WindowNorm(),
    val maximized: Boolean = false,
    val minimized: Boolean = false,
    val buttonPortraitX: Float = 1f,
    val buttonPortraitY: Float = 0.28f,
    val buttonLandscapeX: Float = 1f,
    val buttonLandscapeY: Float = 0.18f,
    val orientation: ViewportOrientation = ViewportOrientation.LANDSCAPE,
    val fpsOverlay: Boolean = false,
) {
    fun activeButtonX(landscape: Boolean): Float =
        if (landscape) buttonLandscapeX else buttonPortraitX

    fun activeButtonY(landscape: Boolean): Float =
        if (landscape) buttonLandscapeY else buttonPortraitY

    fun withButton(x: Float, y: Float, landscape: Boolean): StandardViewportState =
        if (landscape) {
            copy(buttonLandscapeX = x.coerceIn(0f, 1f), buttonLandscapeY = y.coerceIn(0f, 1f))
        } else {
            copy(buttonPortraitX = x.coerceIn(0f, 1f), buttonPortraitY = y.coerceIn(0f, 1f))
        }

    fun normalized(): StandardViewportState = copy(
        mode = if (mode == "fullscreen") "fullscreen" else "floating",
        norm = WindowNorm(
            x = norm.x.coerceIn(0f, 1f),
            y = norm.y.coerceIn(0f, 1f),
            w = norm.w.coerceIn(0.2f, 1f),
            h = norm.h.coerceIn(0.18f, 1f),
        ),
        buttonPortraitX = buttonPortraitX.coerceIn(0f, 1f),
        buttonPortraitY = buttonPortraitY.coerceIn(0f, 1f),
        buttonLandscapeX = buttonLandscapeX.coerceIn(0f, 1f),
        buttonLandscapeY = buttonLandscapeY.coerceIn(0f, 1f),
    )

    fun toJson(): String = JSONObject()
        .put("mode", mode)
        .put("normX", norm.x.toDouble())
        .put("normY", norm.y.toDouble())
        .put("normW", norm.w.toDouble())
        .put("normH", norm.h.toDouble())
        .put("maximized", maximized)
        .put("minimized", minimized)
        .put("buttonPortraitX", buttonPortraitX.toDouble())
        .put("buttonPortraitY", buttonPortraitY.toDouble())
        .put("buttonLandscapeX", buttonLandscapeX.toDouble())
        .put("buttonLandscapeY", buttonLandscapeY.toDouble())
        .put("orientation", orientation.storageValue)
        .put("fpsOverlay", fpsOverlay)
        .toString()

    companion object {
        fun fromJson(text: String?): StandardViewportState? {
            if (text.isNullOrBlank()) return null
            return runCatching {
                val obj = JSONObject(text)
                StandardViewportState(
                    mode = obj.optString("mode", "floating"),
                    norm = WindowNorm(
                        x = obj.optDouble("normX", 0.08).toFloat(),
                        y = obj.optDouble("normY", 0.20).toFloat(),
                        w = obj.optDouble("normW", 0.72).toFloat(),
                        h = obj.optDouble("normH", 0.42).toFloat(),
                    ),
                    maximized = obj.optBoolean("maximized", false),
                    minimized = obj.optBoolean("minimized", false),
                    buttonPortraitX = obj.optDouble("buttonPortraitX", 1.0).toFloat(),
                    buttonPortraitY = obj.optDouble("buttonPortraitY", 0.28).toFloat(),
                    buttonLandscapeX = obj.optDouble("buttonLandscapeX", 1.0).toFloat(),
                    buttonLandscapeY = obj.optDouble("buttonLandscapeY", 0.18).toFloat(),
                    orientation = ViewportOrientation.fromStorage(obj.optString("orientation", "landscape")),
                    fpsOverlay = obj.optBoolean("fpsOverlay", false),
                ).normalized()
            }.getOrNull()
        }
    }
}

/** Editor root rectangle in screen pixels; positions the floating `:gfxna` window. */
data class StandardEditorGeometry(
    val width: Int = 0,
    val height: Int = 0,
    val originX: Int = 0,
    val originY: Int = 0,
    val density: Float = 0f,
)
