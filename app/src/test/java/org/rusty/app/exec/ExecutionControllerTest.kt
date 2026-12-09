package org.rusty.app.exec

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ExecutionControllerTest {

    private class FakeProcess(
        out: String,
        err: String,
        private val exitCode: Int,
    ) : LaunchedProcess {
        override val stdout: InputStream = ByteArrayInputStream(out.toByteArray())
        override val stderr: InputStream = ByteArrayInputStream(err.toByteArray())
        override fun waitFor(): Int = exitCode
        override fun destroy() = Unit
        override fun destroyForcibly() = Unit
    }

    private fun tempLib(name: String): File =
        File.createTempFile(name, ".so").apply { deleteOnExit() }

    @Test
    fun streamsBothStreamsAndReportsExitCode() = runTest {
        val fake = FakeProcess("Hello from Rusty!\nResult: 30\n", "warning\n", 0)
        val controller = ExecutionController(
            runtimeLib = tempLib("runtime"),
            sampleLib = tempLib("sample"),
            launcher = { fake },
            scope = this,
        )

        controller.runSample()
        advanceUntilIdle()

        val text = controller.output.value
        assertTrue(text.contains("Hello from Rusty!"))
        assertTrue(text.contains("Result: 30"))
        assertTrue(text.contains("warning"))
        assertEquals(ExecutionState.Finished(0), controller.state.value)
        assertTrue(controller.state.value.isSuccess)
    }

    @Test
    fun reportsNonZeroExitAsFailure() = runTest {
        val fake = FakeProcess("", "boom\n", 7)
        val controller = ExecutionController(
            runtimeLib = tempLib("runtime"),
            sampleLib = tempLib("sample"),
            launcher = { fake },
            scope = this,
        )

        controller.runSample()
        advanceUntilIdle()

        assertEquals(ExecutionState.Finished(7), controller.state.value)
        assertFalse(controller.state.value.isSuccess)
    }

    @Test
    fun missingLibraryFailsWithoutLaunching() = runTest {
        var launched = false
        val controller = ExecutionController(
            runtimeLib = File("/definitely/not/here/librusty_runtime.so"),
            sampleLib = tempLib("sample"),
            launcher = {
                launched = true
                FakeProcess("", "", 0)
            },
            scope = this,
        )

        controller.runSample()
        advanceUntilIdle()

        assertTrue(controller.state.value is ExecutionState.Failed)
        assertFalse(launched)
    }
}
