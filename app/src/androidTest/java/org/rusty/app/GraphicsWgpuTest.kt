package org.rusty.app

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.graphics.GraphicsHost

/**
 * Loads and runs a wgpu-linked graphics program (`gfx_clear`) against the device
 * surface and verifies clean start/stop. Whether a GPU adapter is available is
 * environment-dependent (emulator SwiftShader vs. real device Vulkan); this test
 * asserts the program loads and the lifecycle completes, and the per-run wgpu
 * result is visible in logcat (`rusty-wgpu: end code=…`).
 */
@RunWith(AndroidJUnit4::class)
class GraphicsWgpuTest {

    @Test
    fun loadsAndStopsWgpuProgram() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val program = GraphicsHost.bundledProgram(context, "libgfx_clear.so")
        val intent = Intent(context, GraphicsActivity::class.java)
            .putExtra(GraphicsActivity.EXTRA_PROGRAM, program)

        ActivityScenario.launch<GraphicsActivity>(intent).use { scenario ->
            runBlocking {
                withTimeout(30_000) {
                    while (!GraphicsHost.started) delay(100)
                }
            }
            assertTrue("wgpu program failed to load", GraphicsHost.started)

            scenario.onActivity { it.finish() }
            runBlocking {
                withTimeout(15_000) {
                    while (!GraphicsHost.stopped) delay(50)
                }
            }
            assertTrue("wgpu program did not stop cleanly", GraphicsHost.stopped)
        }
    }
}
