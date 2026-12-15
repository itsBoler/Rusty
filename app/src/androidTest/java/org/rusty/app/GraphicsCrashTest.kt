package org.rusty.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Graphics crash resilience (item 3.1). User graphics code runs in the `:gfx` process, so
 * a panic, abort, hang or stack overflow can only take down that process. Each test asserts
 * the **main** (editor) process survives, an outcome is recorded (never silent), and — for
 * the hang case — that the stuck process is killed and the app can run again.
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

        val text = GraphicsTestSupport.awaitResult(result) { it.contains("program crashed") }
        assertTrue("missing signal number: $text", text.contains("signal"))
        assertTrue("main process must survive an abort", GraphicsTestSupport.mainProcessAlive())
    }

    @Test
    fun infiniteLoopIsKilledAndTheAppRunsAgain() {
        val result = GraphicsTestSupport.resultFile("loop")
        // Auto-stop exercises the same Stop path the button uses: signal, then kill if the
        // user loop never observes the stop flag.
        GraphicsTestSupport.launch(GraphicsTestSupport.program("crash_loop"), result, autoStopMs = 2_000)

        val text = GraphicsTestSupport.awaitResult(result) { it.contains("stopped by user") }
        assertTrue("Stop did not record an outcome: $text", text.contains("stopped by user"))
        // The hung program must actually be gone (killed), not just asked to stop.
        GraphicsTestSupport.awaitGfxGone()
        assertTrue("main process must survive the kill", GraphicsTestSupport.mainProcessAlive())

        // Running again works without restarting the app.
        val again = GraphicsTestSupport.resultFile("loop-again")
        GraphicsTestSupport.launch(GraphicsTestSupport.program("crash_panic"), again)
        val second = GraphicsTestSupport.awaitResult(again) { it.contains("program panicked") }
        assertTrue("second run failed: $second", second.contains("program panicked"))
    }

    @Test
    fun stackOverflowDoesNotKillTheApp() {
        val result = GraphicsTestSupport.resultFile("stack")
        // Auto-stop is a safety net in case the recursion is optimized into a hang.
        GraphicsTestSupport.launch(GraphicsTestSupport.program("crash_stack"), result, autoStopMs = 6_000)
        GraphicsTestSupport.awaitGfxStarted()

        // Give the overflow time to unwind (Rust prints, then aborts) or the safety stop time.
        Thread.sleep(9_000)
        assertTrue("main process must survive a stack overflow", GraphicsTestSupport.mainProcessAlive())

        val text = if (result.isFile) result.readText().trim() else ""
        assertTrue(
            "stack overflow must not be reported as success: $text",
            !text.contains("ok frames="),
        )
    }
}