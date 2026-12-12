package org.rusty.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.exec.ExecutionController
import org.rusty.app.exec.ExecutionState

/**
 * End-to-end checks that the app can run a compiled Rust program on the device.
 * Requires the native libraries (`librusty_runtime.so`, `libhello.so`, `libspin.so`)
 * to have been built and packaged into `jniLibs` for the emulator ABI.
 */
@RunWith(AndroidJUnit4::class)
class TerminalRunTest {

    private fun nativeDir(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return File(context.applicationInfo.nativeLibraryDir)
    }

    @Test
    fun runsBundledSampleAndShowsOutput() = runBlocking {
        val controller = ExecutionController.forContext(
            InstrumentationRegistry.getInstrumentation().targetContext,
        )

        controller.runSample()
        withTimeout(20_000) {
            controller.state.first {
                it is ExecutionState.Finished || it is ExecutionState.Failed
            }
        }

        val text = controller.output.value
        assertTrue("output was: $text", text.contains("Hello from Rusty!"))
        assertTrue("output was: $text", text.contains("Result: 30"))
        assertTrue(controller.state.value.isSuccess)
    }

    @Test
    fun stopTerminatesRunningProgram() = runBlocking {
        val dir = nativeDir()
        val controller = ExecutionController(
            runtimeLib = File(dir, "librusty_runtime.so"),
            sampleLib = File(dir, "libspin.so"),
        )

        controller.runSample()
        withTimeout(10_000) {
            controller.state.first { it == ExecutionState.Running }
        }

        controller.stop()
        val finalState = withTimeout(10_000) {
            controller.state.first { it is ExecutionState.Finished }
        }

        assertTrue(finalState is ExecutionState.Finished)
    }
}
