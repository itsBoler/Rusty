package org.rusty.app.exec

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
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
        val stdinBytes = ByteArrayOutputStream()
        override val stdout: InputStream = ByteArrayInputStream(out.toByteArray())
        override val stderr: InputStream = ByteArrayInputStream(err.toByteArray())
        override val stdin: OutputStream get() = stdinBytes
        override fun waitFor(): Int = exitCode
        override fun destroy() = Unit
        override fun destroyForcibly() = Unit
        fun inputText(): String = stdinBytes.toString("UTF-8")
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
    fun passesProjectDirToLaunchedProgram() = runTest {
        val fake = FakeProcess("", "", 0)
        var captured: Map<String, String>? = null
        val launcher = object : ProcessLauncher {
            override fun launch(command: List<String>): LaunchedProcess = fake
            override fun launch(command: List<String>, env: Map<String, String>): LaunchedProcess {
                captured = env
                return fake
            }
        }
        val projectDir = File("/tmp/rusty-project-test")
        val controller = ExecutionController(
            runtimeLib = tempLib("runtime"),
            sampleLib = tempLib("sample"),
            launcher = launcher,
            scope = this,
            projectDir = projectDir,
        )
        controller.runSample()
        advanceUntilIdle()
        assertEquals(projectDir.absolutePath, captured?.get("RUSTY_PROJECT_DIR"))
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

    @Test
    fun sendInputWritesFramedLineToStdin() = runTest {
        val fake = FakeProcess("", "", 0)
        val controller = ExecutionController(
            runtimeLib = tempLib("runtime"),
            sampleLib = tempLib("sample"),
            launcher = { fake },
            scope = this,
        )

        controller.runSample()
        controller.sendInput("hello")
        advanceUntilIdle()

        assertEquals("hello\n", fake.inputText())
    }

    @Test
    fun sendInputWithNoProcessIsNoOp() = runTest {
        val controller = ExecutionController(
            runtimeLib = tempLib("runtime"),
            sampleLib = tempLib("sample"),
            launcher = { FakeProcess("", "", 0) },
            scope = this,
        )

        controller.sendInput("ignored")
        advanceUntilIdle()

        assertEquals(ExecutionState.Idle, controller.state.value)
    }
}
