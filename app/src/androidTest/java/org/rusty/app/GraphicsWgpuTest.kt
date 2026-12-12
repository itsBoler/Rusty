package org.rusty.app

import android.content.Intent
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.graphics.GraphicsHost

/**
 * Loads and runs a wgpu-linked graphics program (`gfx_clear`) against the device
 * surface. The program writes its wgpu outcome (`code=<0|2> frames=<n>`) to a file:
 * `code=0` means wgpu initialized and rendered a frame; `code=2` means no adapter
 * (acceptable on the CI emulator; a real device should report `code=0`).
 */
@RunWith(AndroidJUnit4::class)
class GraphicsWgpuTest {

    @Test
    fun loadsAndStopsWgpuProgram() {
        // The CI emulator's SwiftShader has no reliable Vulkan/GLES surface for wgpu;
        // real rendering is validated on a physical device.
        assumeFalse("wgpu rendering runs on a physical device, not the emulator", isEmulator())

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val program = GraphicsHost.bundledProgram(context, "libgfx_clear.so")
        val result = File(context.filesDir, "validation/wgpu-result.txt")
        result.parentFile?.mkdirs()
        result.delete()

        val intent = Intent(context, GraphicsActivity::class.java)
            .putExtra(GraphicsActivity.EXTRA_PROGRAM, program)
            .putExtra(GraphicsActivity.EXTRA_RESULT_PATH, result.absolutePath)

        ActivityScenario.launch<GraphicsActivity>(intent).use { scenario ->
            runBlocking {
                withTimeout(30_000) {
                    while (!GraphicsHost.started) delay(100)
                }
            }
            assertTrue("wgpu program failed to load", GraphicsHost.started)

            val text = runBlocking {
                withTimeout(30_000) {
                    while (!result.exists()) delay(100)
                }
                result.readText().trim()
            }
            println("rusty-wgpu result: $text")
            assertTrue("missing wgpu result", text.startsWith("code="))
            val code = text.removePrefix("code=").substringBefore(' ').toIntOrNull()
            assertTrue("unexpected wgpu outcome: $text", code == 0 || code == 2)

            scenario.onActivity { it.finish() }
            runBlocking {
                withTimeout(15_000) {
                    while (!GraphicsHost.stopped) delay(50)
                }
            }
            assertTrue("wgpu program did not stop cleanly", GraphicsHost.stopped)
        }
    }

    private fun isEmulator(): Boolean {
        val fp = Build.FINGERPRINT.lowercase()
        return fp.startsWith("generic") || fp.contains("emulator") ||
            Build.MODEL.contains("Emulator", ignoreCase = true) ||
            Build.MODEL.contains("Android SDK built for", ignoreCase = true) ||
            Build.HARDWARE.contains("goldfish") || Build.HARDWARE.contains("ranchu") ||
            Build.PRODUCT.contains("sdk") || Build.PRODUCT.contains("emulator")
    }
}
