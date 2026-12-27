package org.rusty.app.graphics

import android.view.MotionEvent

/**
 * Converts Android MotionEvents into Rusty ABI touch events in **surface pixels**.
 * Multi-touch moves are emitted for every active pointer so game code sees all fingers.
 */
object GraphicsTouch {
    fun forward(
        event: MotionEvent,
        viewWidth: Int,
        viewHeight: Int,
        surfaceWidth: Int,
        surfaceHeight: Int,
        send: (kind: Int, pointerId: Int, x: Float, y: Float) -> Unit,
    ) {
        val sw = if (surfaceWidth > 0) surfaceWidth.toFloat() else viewWidth.toFloat()
        val sh = if (surfaceHeight > 0) surfaceHeight.toFloat() else viewHeight.toFloat()
        fun emit(kind: Int, index: Int) {
            if (index !in 0 until event.pointerCount) return
            val vx = event.getX(index)
            val vy = event.getY(index)
            val sx = if (viewWidth > 0 && sw > 0f) vx * sw / viewWidth else vx
            val sy = if (viewHeight > 0 && sh > 0f) vy * sh / viewHeight else vy
            send(kind, event.getPointerId(index), sx, sy)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> emit(GraphicsHost.EVENT_TOUCH_DOWN, 0)
            MotionEvent.ACTION_POINTER_DOWN -> emit(GraphicsHost.EVENT_TOUCH_DOWN, event.actionIndex)
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) emit(GraphicsHost.EVENT_TOUCH_MOVE, i)
            }
            MotionEvent.ACTION_UP -> emit(GraphicsHost.EVENT_TOUCH_UP, event.actionIndex)
            MotionEvent.ACTION_POINTER_UP -> emit(GraphicsHost.EVENT_TOUCH_UP, event.actionIndex)
            MotionEvent.ACTION_CANCEL -> {
                for (i in 0 until event.pointerCount) emit(GraphicsHost.EVENT_TOUCH_CANCEL, i)
            }
        }
    }
}
