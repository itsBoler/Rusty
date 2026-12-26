package org.rusty.app.ui

/** Normalized floating-window rectangle stored per project (fractions of the app area). */
data class WindowNorm(
    val x: Float = 0.08f,
    val y: Float = 0.20f,
    val w: Float = 0.72f,
    val h: Float = 0.42f,
)

/** Pixel rectangle inside the editor root. All geometry is clamped to stay on-screen. */
data class WindowRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
}

enum class ResizeEdge { LEFT, TOP, RIGHT, BOTTOM, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

object GraphicsViewportGeometry {
    fun clampWindow(
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        containerW: Float,
        containerH: Float,
        minW: Float,
        minH: Float,
    ): WindowRect {
        val cw = containerW.coerceAtLeast(1f)
        val ch = containerH.coerceAtLeast(1f)
        val ww = width.coerceIn(minW.coerceAtMost(cw), cw)
        val hh = height.coerceIn(minH.coerceAtMost(ch), ch)
        val x = left.coerceIn(0f, (cw - ww).coerceAtLeast(0f))
        val y = top.coerceIn(0f, (ch - hh).coerceAtLeast(0f))
        return WindowRect(x, y, ww, hh)
    }

    fun toPixels(
        norm: WindowNorm,
        containerW: Float,
        containerH: Float,
        minW: Float,
        minH: Float,
    ): WindowRect = clampWindow(
        norm.x * containerW,
        norm.y * containerH,
        norm.w * containerW,
        norm.h * containerH,
        containerW,
        containerH,
        minW,
        minH,
    )

    fun toNorm(rect: WindowRect, containerW: Float, containerH: Float): WindowNorm {
        val cw = containerW.coerceAtLeast(1f)
        val ch = containerH.coerceAtLeast(1f)
        return WindowNorm(
            x = (rect.left / cw).coerceIn(0f, 1f),
            y = (rect.top / ch).coerceIn(0f, 1f),
            w = (rect.width / cw).coerceIn(0f, 1f),
            h = (rect.height / ch).coerceIn(0f, 1f),
        )
    }

    fun move(
        start: WindowRect,
        dx: Float,
        dy: Float,
        containerW: Float,
        containerH: Float,
        minW: Float,
        minH: Float,
    ): WindowRect = clampWindow(
        start.left + dx,
        start.top + dy,
        start.width,
        start.height,
        containerW,
        containerH,
        minW,
        minH,
    )

    fun resize(
        start: WindowRect,
        edge: ResizeEdge,
        dx: Float,
        dy: Float,
        containerW: Float,
        containerH: Float,
        minW: Float,
        minH: Float,
    ): WindowRect {
        val cw = containerW.coerceAtLeast(1f)
        val ch = containerH.coerceAtLeast(1f)
        val mw = minW.coerceAtMost(cw)
        val mh = minH.coerceAtMost(ch)
        var left = start.left
        var top = start.top
        var right = start.right
        var bottom = start.bottom
        if (edge == ResizeEdge.LEFT || edge == ResizeEdge.TOP_LEFT || edge == ResizeEdge.BOTTOM_LEFT) {
            left = (start.left + dx).coerceIn(0f, right - mw)
        }
        if (edge == ResizeEdge.RIGHT || edge == ResizeEdge.TOP_RIGHT || edge == ResizeEdge.BOTTOM_RIGHT) {
            right = (start.right + dx).coerceIn(left + mw, cw)
        }
        if (edge == ResizeEdge.TOP || edge == ResizeEdge.TOP_LEFT || edge == ResizeEdge.TOP_RIGHT) {
            top = (start.top + dy).coerceIn(0f, bottom - mh)
        }
        if (edge == ResizeEdge.BOTTOM || edge == ResizeEdge.BOTTOM_LEFT || edge == ResizeEdge.BOTTOM_RIGHT) {
            bottom = (start.bottom + dy).coerceIn(top + mh, ch)
        }
        return clampWindow(left, top, right - left, bottom - top, cw, ch, mw, mh)
    }

    fun snapWindow(
        rect: WindowRect,
        containerW: Float,
        containerH: Float,
        thresholdPx: Float,
    ): WindowRect {
        val cw = containerW.coerceAtLeast(1f)
        val ch = containerH.coerceAtLeast(1f)
        var left = rect.left
        var top = rect.top
        if (left <= thresholdPx) left = 0f
        if (rect.right >= cw - thresholdPx) left = (cw - rect.width).coerceAtLeast(0f)
        if (top <= thresholdPx) top = 0f
        if (rect.bottom >= ch - thresholdPx) top = (ch - rect.height).coerceAtLeast(0f)
        return clampWindow(left, top, rect.width, rect.height, cw, ch, 1f, 1f)
    }

    /**
     * Floating button position is stored as normalized travel along each axis:
     * 0 = snapped to the left/top edge, 1 = snapped to the right/bottom edge.
     */
    fun buttonToPixels(
        normX: Float,
        normY: Float,
        buttonSize: Float,
        containerW: Float,
        containerH: Float,
    ): Pair<Float, Float> {
        val rangeX = (containerW - buttonSize).coerceAtLeast(0f)
        val rangeY = (containerH - buttonSize).coerceAtLeast(0f)
        return normX.coerceIn(0f, 1f) * rangeX to normY.coerceIn(0f, 1f) * rangeY
    }

    fun buttonToNorm(
        px: Float,
        py: Float,
        buttonSize: Float,
        containerW: Float,
        containerH: Float,
    ): Pair<Float, Float> {
        val rangeX = (containerW - buttonSize).coerceAtLeast(1f)
        val rangeY = (containerH - buttonSize).coerceAtLeast(1f)
        return (px / rangeX).coerceIn(0f, 1f) to (py / rangeY).coerceIn(0f, 1f)
    }

    /** Snap the three-dot button to the nearest left/right edge; y stays clamped on-screen. */
    fun snapButtonToEdge(
        px: Float,
        py: Float,
        buttonSize: Float,
        containerW: Float,
        containerH: Float,
    ): Pair<Float, Float> {
        val rangeX = (containerW - buttonSize).coerceAtLeast(0f)
        val rangeY = (containerH - buttonSize).coerceAtLeast(0f)
        val x = if (px + buttonSize / 2f <= containerW / 2f) 0f else rangeX
        val y = py.coerceIn(0f, rangeY)
        return x to y
    }
}
