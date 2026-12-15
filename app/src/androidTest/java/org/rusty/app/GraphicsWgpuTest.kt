package org.rusty.app

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Loads and runs a wgpu-linked graphics program (`gfx_clear`) against the device surface.
 * The program writes its wgpu outcome (`code=<0|2> frames=<n>`) to the result file:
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

        val result = GraphicsTestSupport.resultFile("wgpu")
        GraphicsTestSupport.launch(GraphicsTestSupport.program("gfx_clear"), result)

        // gfx_clear stops itself after a few frames, then writes `code=...` (the loop also
        // writes `ok frames=...` first, so wait for the program's own final result).
        val text = GraphicsTestSupport.awaitResult(result, 30_000) { it.startsWith("code=") }
        println("rusty-wgpu result: $text")
        val code = text.removePrefix("code=").substringBefore(' ').toIntOrNull()
        assertTrue("unexpected wgpu outcome: $text", code == 0 || code == 2)
        assertTrue("main process must survive graphics runs", GraphicsTestSupport.mainProcessAlive())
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