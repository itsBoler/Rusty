package org.rusty.app

import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.graphics.GraphicsHost
import org.rusty.app.graphics.GraphicsTouch

/** Touch forwarding turns Android multi-pointer events into surface-pixel ABI events. */
@RunWith(AndroidJUnit4::class)
class GraphicsTouchTest {
    private data class Emitted(val kind: Int, val pointerId: Int, val x: Float, val y: Float)

    private fun multiTouchEvent(
        action: Int,
        pointers: List<Pair<Int, Pair<Float, Float>>>,
    ): MotionEvent {
        val props = Array(pointers.size) { i ->
            MotionEvent.PointerProperties().apply {
                id = pointers[i].first
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(pointers.size) { i ->
            MotionEvent.PointerCoords().apply {
                x = pointers[i].second.first
                y = pointers[i].second.second
                pressure = 1f
                size = 1f
            }
        }
        return MotionEvent.obtain(
            0L, 0L, action, pointers.size, props, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
    }

    private fun forward(
        action: Int,
        pointers: List<Pair<Int, Pair<Float, Float>>>,
        viewW: Int,
        viewH: Int,
        surfaceW: Int,
        surfaceH: Int,
    ): List<Emitted> {
        val out = mutableListOf<Emitted>()
        val event = multiTouchEvent(action, pointers)
        try {
            GraphicsTouch.forward(event, viewW, viewH, surfaceW, surfaceH) { k, id, x, y ->
                out += Emitted(k, id, x, y)
            }
        } finally {
            event.recycle()
        }
        return out
    }

    private fun assertEmitted(expected: Emitted, actual: Emitted) {
        assertEquals(expected.kind, actual.kind)
        assertEquals(expected.pointerId, actual.pointerId)
        assertEquals(expected.x, actual.x, 0.01f)
        assertEquals(expected.y, actual.y, 0.01f)
    }

    @Test
    fun twoFingerPortraitAndLandscapeCoordinatesMapToSurfacePixels() {
        // Portrait: view 500x1000 -> surface 1080x2160.
        val down0 = forward(
            MotionEvent.ACTION_DOWN,
            listOf(0 to (100f to 200f)),
            500, 1000, 1080, 2160,
        )
        assertEquals(1, down0.size)
        assertEmitted(Emitted(GraphicsHost.EVENT_TOUCH_DOWN, 0, 216f, 432f), down0[0])

        val down1 = forward(
            MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            listOf(0 to (100f to 200f), 1 to (250f to 750f)),
            500, 1000, 1080, 2160,
        )
        assertEquals(1, down1.size)
        assertEmitted(Emitted(GraphicsHost.EVENT_TOUCH_DOWN, 1, 540f, 1620f), down1[0])

        val move = forward(
            MotionEvent.ACTION_MOVE,
            listOf(0 to (150f to 250f), 1 to (300f to 800f)),
            500, 1000, 1080, 2160,
        )
        assertEquals(2, move.size)
        assertEmitted(Emitted(GraphicsHost.EVENT_TOUCH_MOVE, 0, 324f, 540f), move[0])
        assertEmitted(Emitted(GraphicsHost.EVENT_TOUCH_MOVE, 1, 648f, 1728f), move[1])

        val up1 = forward(
            MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            listOf(0 to (150f to 250f), 1 to (300f to 800f)),
            500, 1000, 1080, 2160,
        )
        assertEquals(1, up1.size)
        assertEmitted(Emitted(GraphicsHost.EVENT_TOUCH_UP, 1, 648f, 1728f), up1[0])

        // Landscape: view 1000x500 -> surface 2160x1080.
        val landscapeMove = forward(
            MotionEvent.ACTION_MOVE,
            listOf(0 to (100f to 100f), 1 to (900f to 400f)),
            1000, 500, 2160, 1080,
        )
        assertEquals(2, landscapeMove.size)
        assertEmitted(Emitted(GraphicsHost.EVENT_TOUCH_MOVE, 0, 216f, 216f), landscapeMove[0])
        assertEmitted(Emitted(GraphicsHost.EVENT_TOUCH_MOVE, 1, 1944f, 864f), landscapeMove[1])

        // Cancel emits cancel for every active finger.
        val cancel = forward(
            MotionEvent.ACTION_CANCEL,
            listOf(0 to (10f to 20f), 1 to (30f to 40f)),
            1000, 500, 2160, 1080,
        )
        assertEquals(2, cancel.size)
        assertEquals(GraphicsHost.EVENT_TOUCH_CANCEL, cancel[0].kind)
        assertEquals(GraphicsHost.EVENT_TOUCH_CANCEL, cancel[1].kind)
    }
}
