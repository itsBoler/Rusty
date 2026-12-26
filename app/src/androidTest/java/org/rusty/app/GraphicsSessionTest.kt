package org.rusty.app

import android.content.Context
import android.graphics.PixelFormat
import android.media.ImageReader
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.graphics.GraphicsSessionClient

/**
 * Exercises the visible embedded viewport's :gfx service/client path: Surface handoff,
 * stdout capture for the terminal, crash isolation and Stop on a hung loop.
 */
@RunWith(AndroidJUnit4::class)
class GraphicsSessionTest {
    private lateinit var context: Context
    private val readers = mutableListOf<ImageReader>()
    private val clients = mutableListOf<GraphicsSessionClient>()

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.filesDir, "validation/gfx").mkdirs()
    }

    @After
    fun tearDown() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            clients.forEach { runCatching { it.release() } }
        }
        clients.clear()
        readers.forEach { runCatching { it.close() } }
        readers.clear()
        // The :gfx service is killed on unbind; let it disappear before the next test
        // binds a fresh process so process-alive assertions cannot observe the old one.
        runCatching { GraphicsTestSupport.awaitGfxGone(10_000) }
    }

    private fun program(name: String): File =
        File(context.applicationInfo.nativeLibraryDir, "lib$name.so")

    private fun newReader(): ImageReader =
        ImageReader.newInstance(320, 240, PixelFormat.RGBA_8888, 2).also { readers += it }

    private fun start(
        tag: String,
        programName: String,
        onOutput: ((String) -> Unit)? = null,
        onStarted: (() -> Unit)? = null,
        onOutcome: (String) -> Unit,
    ): GraphicsSessionClient {
        val program = program(programName)
        assumeTrue("bundled graphics program missing: $program", program.isFile)
        val dir = File(context.filesDir, "validation/gfx/$tag").apply {
            deleteRecursively()
            mkdirs()
        }
        val config = GraphicsSessionClient.Config(
            programPath = program.absolutePath,
            resultPath = File(dir, "result.txt").absolutePath,
            statsPath = File(dir, "stats.json").absolutePath,
            outputPath = File(dir, "output.log").absolutePath,
            windowMs = 1000,
        )
        val client = GraphicsSessionClient(context, tag)
        clients += client
        client.onOutcome = onOutcome
        client.onStarted = onStarted
        if (onOutput != null) client.onOutput = onOutput
        val reader = newReader()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            client.start(config, reader.surface, 320, 240)
        }
        return client
    }

    @Test
    fun probeRunsCapturesOutputAndReportsOutcome() {
        val latch = CountDownLatch(1)
        var outcome = ""
        val output = StringBuilder()
        start(
            tag = "session_probe",
            programName = "gfx_probe",
            onOutput = { chunk -> synchronized(output) { output.append(chunk) } },
            onOutcome = {
                outcome = it
                latch.countDown()
            },
        )
        assertTrue("probe did not finish (outcome='$outcome')", latch.await(20, TimeUnit.SECONDS))
        assertTrue("unexpected outcome: $outcome", outcome.startsWith("ok frames="))
        val out = synchronized(output) { output.toString() }
        assertTrue("program println did not reach terminal/output: '$out'", out.contains("gfx_probe: start"))
        assertTrue("program end println missing: '$out'", out.contains("gfx_probe: end"))
        assertTrue("main process must survive graphics run", GraphicsTestSupport.mainProcessAlive())
    }

    @Test
    fun panicIsReportedAsCrashWithoutKillingEditor() {
        val latch = CountDownLatch(1)
        var outcome = ""
        start(
            tag = "session_panic",
            programName = "crash_panic",
            onOutcome = {
                outcome = it
                latch.countDown()
            },
        )
        assertTrue("panic outcome missing", latch.await(20, TimeUnit.SECONDS))
        assertTrue("expected panic outcome, got '$outcome'", outcome.contains("program panicked"))
        assertTrue("main process must survive graphics panic", GraphicsTestSupport.mainProcessAlive())
    }

    @Test
    fun stopEndsHungLoopAndReleasesGfxProcess() {
        val latch = CountDownLatch(1)
        val started = CountDownLatch(1)
        var outcome = ""
        val client = start(
            tag = "session_loop",
            programName = "crash_loop",
            onStarted = { started.countDown() },
            onOutcome = {
                outcome = it
                latch.countDown()
            },
        )
        assertTrue("hung loop session did not start", started.await(15, TimeUnit.SECONDS))
        assertTrue("hung loop should still be running before stop", GraphicsTestSupport.gfxProcessAlive())
        InstrumentationRegistry.getInstrumentation().runOnMainSync { client.stop() }
        assertTrue("stop did not report an outcome", latch.await(15, TimeUnit.SECONDS))
        assertTrue("expected stopped outcome, got '$outcome'", outcome.contains("stopped"))
        assertFalse("hung loop must not keep running after stop", client.isActive())
        GraphicsTestSupport.awaitGfxGone(15_000)
        assertTrue("main process must survive stop", GraphicsTestSupport.mainProcessAlive())
    }
}
