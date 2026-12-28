package org.rusty.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorTerminalMirrorTest {

    @Test
    fun standardMirrorUsesLibAndAppendsBuiltStatusTranscript() {
        var lastStatus = ""
        var lastOutputLen = 0

        val start = EditorTerminalMirror.step(
            projectName = "standard_winit_test",
            triple = "aarch64-linux-android",
            libOnly = true,
            status = "Compiling",
            output = "",
            lastStatus = lastStatus,
            lastOutputLen = lastOutputLen,
            runObserved = true,
        )
        assertTrue(start.append.contains("cargo build --lib --target aarch64-linux-android"))
        lastStatus = start.lastStatus
        lastOutputLen = start.lastOutputLen

        val cargoOutput = "   Compiling winit v0.30.13\n    Finished `dev` profile"
        val built = EditorTerminalMirror.step(
            projectName = "standard_winit_test",
            triple = "aarch64-linux-android",
            libOnly = true,
            status = "Built libapp.so (compile 1234ms)",
            output = cargoOutput,
            lastStatus = lastStatus,
            lastOutputLen = lastOutputLen,
            runObserved = true,
        )
        assertEquals(
            cargoOutput +
                "\r\n[Built libapp.so (compile 1234ms)]\r\n" +
                "\u001b[32mstandard_winit_test $\u001b[0m ",
            built.append,
        )
        assertEquals("Built libapp.so (compile 1234ms)", built.lastStatus)
        assertEquals(cargoOutput.length, built.lastOutputLen)

        // A repeated snapshot with the same status/output must not duplicate anything.
        val again = EditorTerminalMirror.step(
            projectName = "standard_winit_test",
            triple = "aarch64-linux-android",
            libOnly = true,
            status = "Built libapp.so (compile 1234ms)",
            output = cargoOutput,
            lastStatus = built.lastStatus,
            lastOutputLen = built.lastOutputLen,
            runObserved = true,
        )
        assertEquals("", again.append)
    }

    @Test
    fun nonStandardMirrorOmitsLib() {
        val start = EditorTerminalMirror.step(
            projectName = "app",
            triple = "aarch64-linux-android",
            libOnly = false,
            status = "Compiling",
            output = "",
            lastStatus = "",
            lastOutputLen = 0,
            runObserved = true,
        )
        assertTrue(start.append.contains("cargo build --target aarch64-linux-android"))
        assertFalse(start.append.contains("--lib"))
    }

    @Test
    fun finalStatusRecognitionIncludesBuilt() {
        assertTrue(EditorTerminalMirror.isFinalStatus("Built libapp.so (compile 1234ms)"))
        assertTrue(EditorTerminalMirror.isFinalStatus("Finished (compile 10ms, run 20ms)"))
        assertTrue(EditorTerminalMirror.isFinalStatus("program crashed (SIGABRT) (compile 1ms, run 2ms)"))
        assertFalse(EditorTerminalMirror.isFinalStatus("Compiling"))
        assertFalse(EditorTerminalMirror.isFinalStatus("Running"))
    }
}
