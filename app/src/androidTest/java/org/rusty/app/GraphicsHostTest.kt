package org.rusty.app

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.graphics.GraphicsHost

/**
 * Validates the Android graphics-host plumbing end-to-end **without wgpu**: a
 * `SurfaceView` surface becomes an `ANativeWindow`, the bundled `gfx_probe` cdylib is
 * `dlopen`ed, its graphics entry point runs, and the surface lifecycle drives
 * start/stop.
 */
@RunWith(AndroidJUnit4::class)
class GraphicsHostTest {

    @Test
    fun surfaceHostRunsBundledGraphicsProgram() {
        ActivityScenario.launch(GraphicsActivity::class.java).use { scenario ->
            runBlocking {
                withTimeout(20_000) {
                    while (!GraphicsHost.started) delay(100)
                }
            }
            assertTrue("graphics host did not start the program", GraphicsHost.started)

            scenario.onActivity { it.finish() }
            runBlocking {
                withTimeout(10_000) {
                    while (!GraphicsHost.stopped) delay(50)
                }
            }
            assertTrue("graphics host did not stop cleanly", GraphicsHost.stopped)
        }
    }
}
