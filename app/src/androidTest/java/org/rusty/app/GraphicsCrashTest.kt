package org.rusty.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Graphics crash resilience (item 3.1). User graphics code runs in the `:gfx` process, so
 * a panic, abort, hang or stack overflow can only take down that process. Each test asserts
 * the **main** (editor) process survives and the outcome is classified honestly — never a
 * stale result from a previous program in the reused `:gfx` process.
 */
@RunWith(AndroidJUnit4::class)
class GraphicsCrashTest {

    @Test
    fun panicIsCaughtAndReportsMessageAndLocation() {
        val result = GraphicsTestSupport.resultFile("panic")
        GraphicsTestSupport.launch(GraphicsTestSupport.program("crash_panic"), result)

        val text = GraphicsTestSupport.awaitResult(result) { it.contains("program panicked") }
        assertTrue("missing panic message: $text", text.contains("program panicked: boom"))
        assertTrue("missing panic location: $text", text.contains(" at "))
        assertTrue("main process must survive a graphics panic", GraphicsTestSupport.mainProcessAlive())
    }

    @Test
    fun abortIsReportedAsASignal() {
        val result = GraphicsTestSupport.resultFile("abort")
        GraphicsTestSupport.launch(GraphicsTestSupport.program("crash_abort"), result)

        // SIGABRT on a loaded CI emulator can take longer than the 30 s default.
        val text = GraphicsTestSupport.awaitResult(result, timeoutMs = 60_000) {
            it.contains("program crashed")
        }
        assertTrue("missing signal number: $text", text.contains("signal"))
        assertTrue("main process must survive an abort", GraphicsTestSupport.mainProcessAlive())
    }

    /**
     * A hang must keep waiting (no automatic "stopped by user"); when a Stop is requested,
     * the outcome is "stopped by user" and the stuck process is killed.
     */
    @Test
    fun loopWaitsForStopThenReportsStoppedByUser() {
        val result = GraphicsTestSupport.resultFile("loop-watch")
        // autoStopMs is the test hook that performs the same action as tapping Stop.
        GraphicsTestSupport.launch(GraphicsTestSupport.program("crash_loop"), result, autoStopMs = 6_000)
        GraphicsTestSupport.awaitGfxStarted()

        Thread.sleep(3_000)
        assertTrue("the hung program must still be running before Stop", GraphicsTestSupport.gfxProcessAlive())
        assertTrue(
            "a hang must not be labelled stopped before a Stop request",
            !result.exists() || !result.readText().contains("stopped by user"),
        )

        val text = GraphicsTestSupport.awaitResult(result) { it.contains("stopped by user") }
        assertTrue("Stop did not record an outcome: $text", text.contains("stopped by user"))
        GraphicsTestSupport.awaitGfxGone()
        assertTrue("main process must survive the kill", GraphicsTestSupport.mainProcessAlive())
    }

    /** A program that finishes on its own must not be labelled "stopped by user". */
    @Test
    fun selfFinishingProgramIsNotStoppedByUser() {
        val result = GraphicsTestSupport.resultFile("probe-self")
        GraphicsTestSupport.launch(GraphicsTestSupport.program("gfx_probe"), result)
        val text = GraphicsTestSupport.awaitResult(result) { it.startsWith("ok frames=") }
        assertTrue("unexpected outcome: $text", text.startsWith("ok frames="))
        assertTrue("self-finish must not be a user stop: $text", !text.contains("stopped by user"))
    }

    /**
     * The `:gfx` process is reused; a program that ends without a Stop leaves stale native
     * state. A second program must still start (regression: it was skipped and reported the
     * previous outcome / "program finished").
     */
    @Test
    fun secondProgramStartsAfterAProgramThatEndedWithoutStop() {
        val first = GraphicsTestSupport.resultFile("stale-first")
        GraphicsTestSupport.launch(GraphicsTestSupport.program("crash_panic"), first)
        val firstText = GraphicsTestSupport.awaitResult(first) { it.contains("program panicked") }
        assertTrue("first run did not panic: $firstText", firstText.contains("program panicked"))

        // Same :gfx process: the panic was caught, so started=true/stopped=false unless reset.
        val second = GraphicsTestSupport.resultFile("stale-second")
        GraphicsTestSupport.launch(GraphicsTestSupport.program("gfx_probe"), second)
        val secondText = GraphicsTestSupport.awaitResult(second) { it.startsWith("ok frames=") }
        assertTrue("second program did not start: $secondText", secondText.startsWith("ok frames="))
    }

    /** Infinite recursion must end as a crash (the :gfx process dies), not "program finished". */
    @Test
    fun stackOverflowEndsAsACrash() {
        val result = GraphicsTestSupport.resultFile("stack")
        // Safety net if the recursion were ever optimized into a hang.
        GraphicsTestSupport.launch(GraphicsTestSupport.program("crash_stack"), result, autoStopMs = 6_000)
        GraphicsTestSupport.awaitGfxStarted()

        // The process must die (native stack overflow / abort), or the safety stop kills it.
        GraphicsTestSupport.awaitGfxGone(timeoutMs = 20_000)
        assertTrue("main process must survive a stack overflow", GraphicsTestSupport.mainProcessAlive())

        val text = if (result.isFile) result.readText().trim() else ""
        assertTrue("stack overflow must not be reported as success: $text", !text.contains("ok frames="))
        assertTrue(
            "stack overflow must be reported as a crash, got: $text",
            text.isEmpty() || text.contains("crashed") || text.contains("signal"),
        )
    }
}