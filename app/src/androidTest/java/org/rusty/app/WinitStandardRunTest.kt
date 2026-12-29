package org.rusty.app

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.projects.ProjectManager
import org.rusty.app.projects.StandardRunSession

/**
 * Phase 2 standard NativeActivity lifecycle tests: normal run/output/cwd, panic location,
 * native crash, Stop on a stuck loop, Restart and 20 consecutive fresh-process reruns.
 */
@RunWith(AndroidJUnit4::class)
class WinitStandardRunTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        StandardProcess.killAndAwaitGone(context, 5_000)
    }

    @After
    fun tearDown() {
        StandardProcess.killAndAwaitGone(context, 5_000)
    }

    private fun fixture(name: String): File {
        val file = File(context.applicationInfo.nativeLibraryDir, "lib$name.so")
        assertTrue("bundled fixture missing: $file", file.isFile)
        return file
    }

    private fun project(name: String, marker: String? = null): ProjectManager.Project {
        val dir = File(context.filesDir, "validation/standard/$name").apply {
            deleteRecursively()
            mkdirs()
        }
        File(dir, "src").mkdirs()
        File(dir, "Cargo.toml").writeText("[package]\nname = \"$name\"\n")
        if (marker != null) File(dir, "marker.txt").writeText("$marker\n")
        return ProjectManager.Project(name, dir)
    }

    @Test
    fun runCapturesOutputAndSetsWorkingDirectory() = runBlocking {
        val project = project("std_probe", marker = "cwd-ok")
        val session = StandardRunSession(context, project, fixture("std_probe"), "build log")
        val outcome = withTimeout(20_000) { session.run() }
        assertEquals("Finished", outcome)
        val text = session.output.value
        assertTrue("build output missing: $text", text.contains("build log"))
        assertTrue("stdout missing: $text", text.contains("std_probe: stdout"))
        assertTrue("stderr missing: $text", text.contains("std_probe: stderr"))
        assertTrue("working dir not project dir: $text", text.contains(project.dir.absolutePath))
        assertTrue("marker not read from project cwd: $text", text.contains("marker=cwd-ok"))
        assertTrue(
            "terminal must show the exact .so dlopen path: $text",
            text.contains("[rusty]") && text.contains(fixture("std_probe").absolutePath),
        )
        assertFalse(":gfxna should exit after normal finish", StandardProcess.isAlive(context))
    }

    @Test
    fun panicReportsLocationAndKeepsMainProcessAlive() = runBlocking {
        val project = project("std_panic")
        val session = StandardRunSession(context, project, fixture("std_panic"), "")
        val outcome = withTimeout(20_000) { session.run() }
        assertTrue("expected panic outcome, got: $outcome", outcome.startsWith("program panicked at "))
        assertTrue("panic location missing: $outcome", outcome.contains("src/lib.rs"))
        assertTrue("panic message missing: ${session.output.value}", session.output.value.contains("std_panic boom"))
        assertFalse(":gfxna should be gone after panic", StandardProcess.isAlive(context))
    }

    @Test
    fun nativeCrashIsReportedAsCrash() = runBlocking {
        val project = project("std_crash")
        val session = StandardRunSession(context, project, fixture("std_crash"), "")
        val outcome = withTimeout(20_000) { session.run() }
        assertTrue("expected crash outcome, got: $outcome", outcome.contains("program crashed"))
        assertFalse(":gfxna should be gone after crash", StandardProcess.isAlive(context))
    }

    @Test
    fun stopKillsStuckLoopProcess() = runBlocking {
        val project = project("std_loop_stop")
        val session = StandardRunSession(context, project, fixture("std_loop"), "")
        val job = async(Dispatchers.IO) { session.run() }
        withTimeout(15_000) {
            while (!session.output.value.contains("std_loop: running")) delay(50)
        }
        assertTrue("stuck loop should be alive before Stop", StandardProcess.isAlive(context))
        session.stop()
        val outcome = withTimeout(15_000) { job.await() }
        assertEquals("stopped by user", outcome)
        assertFalse("Stop must kill :gfxna", StandardProcess.isAlive(context))
    }

    @Test
    fun restartRelaunchesFreshProcessAndCanBeStopped() = runBlocking {
        val project = project("std_loop_restart")
        val session = StandardRunSession(context, project, fixture("std_loop"), "")
        val job = async(Dispatchers.IO) { session.run() }
        withTimeout(15_000) {
            while (!session.output.value.contains("std_loop: running")) delay(50)
        }
        session.restart()
        withTimeout(15_000) {
            while (session.output.value.split("std_loop: running").size < 3) delay(50)
        }
        assertTrue("restart marker missing", session.output.value.contains("--- restart ---"))
        withTimeout(5_000) {
            while (!StandardProcess.isAlive(context)) delay(50)
        }
        assertTrue("restarted loop should be alive", StandardProcess.isAlive(context))
        session.stop()
        val outcome = withTimeout(15_000) { job.await() }
        assertEquals("stopped by user", outcome)
        assertFalse(StandardProcess.isAlive(context))
    }

    @Test
    fun runningProjectBWhileAIsOpenLoadsBLibraryInFreshProcess() = runBlocking {
        val projectA = project("std_loop_open_a")
        val sessionA = StandardRunSession(context, projectA, fixture("std_loop"), "")
        val jobA = async(Dispatchers.IO) { sessionA.run() }
        withTimeout(15_000) {
            while (!sessionA.output.value.contains("std_loop: running")) delay(50)
        }
        assertTrue("project A should be alive before B starts", StandardProcess.isAlive(context))

        val projectB = project("std_probe_open_b", marker = "project-b")
        val sessionB = StandardRunSession(context, projectB, fixture("std_probe"), "")
        val outcomeB = withTimeout(20_000) { sessionB.run() }
        assertEquals("project B should finish normally: $outcomeB", "Finished", outcomeB)
        val outputB = sessionB.output.value
        assertTrue("B output missing its own stdout: $outputB", outputB.contains("std_probe: stdout"))
        assertTrue("B did not read its own marker: $outputB", outputB.contains("marker=project-b"))
        assertTrue(
            "B terminal must show B's .so path: $outputB",
            outputB.contains(fixture("std_probe").absolutePath),
        )
        assertFalse("B must not show project A output", outputB.contains("std_loop: running"))
        val outcomeA = withTimeout(10_000) { jobA.await() }
        assertEquals("stopped by user", outcomeA)
        assertFalse(":gfxna should be gone after B finishes", StandardProcess.isAlive(context))
    }

    @Test
    fun rerunTwentyTimesUsesFreshProcessEachTime() = runBlocking {
        val project = project("std_rerun")
        repeat(20) { i ->
            File(project.dir, "marker.txt").writeText("run-$i\n")
            val session = StandardRunSession(context, project, fixture("std_probe"), "")
            val outcome = withTimeout(20_000) { session.run() }
            assertEquals("rerun $i failed: $outcome\n${session.output.value}", "Finished", outcome)
            assertTrue(
                "rerun $i did not see fresh marker: ${session.output.value}",
                session.output.value.contains("marker=run-$i"),
            )
            assertFalse("rerun $i left :gfxna alive", StandardProcess.isAlive(context))
        }
    }
}
