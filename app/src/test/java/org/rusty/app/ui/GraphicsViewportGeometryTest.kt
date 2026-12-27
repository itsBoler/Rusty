package org.rusty.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GraphicsViewportGeometryTest {
    private fun assertOnScreen(r: WindowRect, cw: Float, ch: Float) {
        assertTrue("left ${r.left} < 0", r.left >= 0f)
        assertTrue("top ${r.top} < 0", r.top >= 0f)
        assertTrue("right ${r.right} > $cw", r.right <= cw + 0.01f)
        assertTrue("bottom ${r.bottom} > $ch", r.bottom <= ch + 0.01f)
        assertTrue("width ${r.width} <= 0", r.width > 0f)
        assertTrue("height ${r.height} <= 0", r.height > 0f)
    }

    @Test fun clampKeepsWindowOnScreenAndMinimumSize() {
        val r = GraphicsViewportGeometry.clampWindow(-50f, 500f, 20f, 10f, 400f, 600f, 180f, 140f)
        assertOnScreen(r, 400f, 600f)
        assertEquals(180f, r.width, 0.01f)
        assertEquals(140f, r.height, 0.01f)
        assertEquals(0f, r.left, 0.01f)
        assertEquals(460f, r.top, 0.01f)
    }

    @Test fun moveCannotLeaveContainer() {
        val start = WindowRect(100f, 100f, 200f, 150f)
        val moved = GraphicsViewportGeometry.move(start, 9999f, 9999f, 400f, 500f, 120f, 100f)
        assertOnScreen(moved, 400f, 500f)
        assertEquals(200f, moved.left, 0.01f)
        assertEquals(350f, moved.top, 0.01f)
        val back = GraphicsViewportGeometry.move(start, -9999f, -9999f, 400f, 500f, 120f, 100f)
        assertEquals(0f, back.left, 0.01f)
        assertEquals(0f, back.top, 0.01f)
    }

    @Test fun resizeFromAllEdgesRespectsMinimumAndContainer() {
        val start = WindowRect(100f, 100f, 200f, 150f)
        val left = GraphicsViewportGeometry.resize(start, ResizeEdge.LEFT, 150f, 0f, 400f, 500f, 120f, 100f)
        assertEquals(120f, left.width, 0.01f) // clamped to min width when dragged too far
        val right = GraphicsViewportGeometry.resize(start, ResizeEdge.RIGHT, 999f, 0f, 400f, 500f, 120f, 100f)
        assertEquals(300f, right.width, 0.01f)
        assertOnScreen(right, 400f, 500f)
        val bottom = GraphicsViewportGeometry.resize(start, ResizeEdge.BOTTOM, 0f, 999f, 400f, 500f, 120f, 100f)
        assertEquals(400f, bottom.height, 0.01f)
        val topLeft = GraphicsViewportGeometry.resize(start, ResizeEdge.TOP_LEFT, -50f, -60f, 400f, 500f, 120f, 100f)
        assertEquals(50f, topLeft.left, 0.01f)
        assertEquals(40f, topLeft.top, 0.01f)
        assertEquals(250f, topLeft.width, 0.01f)
        assertEquals(210f, topLeft.height, 0.01f)
    }

    @Test fun snapWindowSnapsNearEdges() {
        val r = GraphicsViewportGeometry.snapWindow(WindowRect(5f, 500f, 200f, 80f), 400f, 600f, 20f)
        assertEquals(0f, r.left, 0.01f)
        assertEquals(520f, r.top, 0.01f)
        val right = GraphicsViewportGeometry.snapWindow(WindowRect(195f, 10f, 200f, 80f), 400f, 600f, 20f)
        assertEquals(200f, right.left, 0.01f)
        assertEquals(0f, right.top, 0.01f)
    }

    @Test fun buttonSnapsToNearestSideAndNeverOffscreen() {
        val left = GraphicsViewportGeometry.snapButtonToEdge(10f, 9999f, 42f, 400f, 600f)
        assertEquals(0f, left.first, 0.01f)
        assertEquals(558f, left.second, 0.01f)
        val right = GraphicsViewportGeometry.snapButtonToEdge(350f, -20f, 42f, 400f, 600f)
        assertEquals(358f, right.first, 0.01f)
        assertEquals(0f, right.second, 0.01f)
    }

    @Test fun viewportOrientationDefaultsLandscapeAndToggles() {
        assertEquals(ViewportOrientation.LANDSCAPE, ViewportOrientation.fromStorage(null))
        assertEquals(ViewportOrientation.LANDSCAPE, ViewportOrientation.fromStorage("bogus"))
        assertEquals(ViewportOrientation.LANDSCAPE, ViewportOrientation.fromStorage("landscape"))
        assertEquals(ViewportOrientation.PORTRAIT, ViewportOrientation.fromStorage("portrait"))
        assertEquals(ViewportOrientation.PORTRAIT, ViewportOrientation.LANDSCAPE.toggled())
        assertEquals(ViewportOrientation.LANDSCAPE, ViewportOrientation.PORTRAIT.toggled())
        assertEquals("landscape", ViewportOrientation.LANDSCAPE.storageValue)
        assertEquals("portrait", ViewportOrientation.PORTRAIT.storageValue)
    }

    @Test fun orientedFloatingWindowHasRequestedShapeAndStaysOnScreen() {
        for ((cw, ch) in listOf(1080f to 2340f, 2340f to 1080f)) {
            val land = GraphicsViewportGeometry.orientedWindow(
                ViewportOrientation.LANDSCAPE, cw / 2f, ch / 2f, cw, ch, 200f, 150f,
            )
            assertOnScreen(land, cw, ch)
            assertTrue("landscape must be wider than tall", land.width > land.height)
            assertEquals(16f / 9f, land.width / land.height, 0.02f)
            val port = GraphicsViewportGeometry.orientedWindow(
                ViewportOrientation.PORTRAIT, cw / 2f, ch / 2f, cw, ch, 200f, 150f,
            )
            assertOnScreen(port, cw, ch)
            assertTrue("portrait must be taller than wide", port.height > port.width)
            assertEquals(9f / 16f, port.width / port.height, 0.02f)
        }
    }

    @Test fun fitWindowNormSwitchesShapeAndClampsWhenContainerChanges() {
        val norm = WindowNorm(x = 0.9f, y = 0.9f, w = 0.72f, h = 0.42f)
        val port = GraphicsViewportGeometry.fitWindowNorm(
            norm, ViewportOrientation.PORTRAIT, 1080f, 2340f, 200f, 150f,
        )
        val portRect = GraphicsViewportGeometry.toPixels(port, 1080f, 2340f, 200f, 150f)
        assertOnScreen(portRect, 1080f, 2340f)
        assertTrue(portRect.height > portRect.width)
        val landscape = GraphicsViewportGeometry.fitWindowNorm(
            port, ViewportOrientation.LANDSCAPE, 2340f, 1080f, 200f, 150f,
        )
        val landRect = GraphicsViewportGeometry.toPixels(landscape, 2340f, 1080f, 200f, 150f)
        assertOnScreen(landRect, 2340f, 1080f)
        assertTrue(landRect.width > landRect.height)
    }

    @Test fun buttonNormIsRememberablePerOrientation() {
        val (nx, ny) = GraphicsViewportGeometry.buttonToNorm(358f, 200f, 42f, 400f, 600f)
        assertEquals(1f, nx, 0.001f)
        val (px, py) = GraphicsViewportGeometry.buttonToPixels(nx, ny, 42f, 268f, 374f)
        assertEquals(226f, px, 0.01f)
        assertEquals(200f / 558f * 332f, py, 0.05f)
    }
}
