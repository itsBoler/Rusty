package org.rusty.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Validates the Android graphics-host plumbing **without wgpu**: a `SurfaceView` surface
 * becomes an `ANativeWindow`, the bundled `gfx_probe` cdylib is `dlopen`ed, its graphics
 * entry point runs, and it stops itself after a few frames. `GraphicsActivity` runs in the
 * `:gfx` process, so the outcome is observed through the result file the program writes.
 */
@RunWith(AndroidJUnit4::class)
class GraphicsHostTest {

    @Test
    fun surfaceHostRunsBundledGraphicsProgram() {
        val result = GraphicsTestSupport.resultFile("probe")
        GraphicsTestSupport.launch(GraphicsTestSupport.program("gfx_probe"), result)

        val text = GraphicsTestSupport.awaitResult(result) { it.startsWith("ok frames=") }
        assertTrue("unexpected outcome: $text", text.startsWith("ok frames="))
        assertTrue("main process must survive graphics runs", GraphicsTestSupport.mainProcessAlive())
    }
}