package org.rusty.app

import android.content.Context
import android.os.PowerManager
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.rusty.app.projects.ProjectManager

/** M3a emulator UI tests: headless build/run and UI conflict takeover notice. */
@RunWith(AndroidJUnit4::class)
class M3aHeadlessUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var context: Context
    private lateinit var domain: RustyDomain
    private val created = mutableListOf<String>()
    private var wakeLock: PowerManager.WakeLock? = null

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        domain = (context.applicationContext as RustyApp).domain
        domain.clearAiNotice()
        UiProbe.setBanner("")
        composeRule.activityRule.scenario.onActivity {
            it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        wakeAndUnlock()
        @Suppress("DEPRECATION")
        wakeLock = context.getSystemService(PowerManager::class.java)
            .newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "Rusty:M3aUiTest",
            )
            .apply { acquire(15 * 60 * 1000L) }
    }

    @After
    fun tearDown() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        domain.mcpJobs.cancelAll()
        domain.clearAiNotice()
        for (name in created.reversed()) {
            domain.projects.list().firstOrNull { it.name == name }?.let { runCatching { domain.projects.delete(it) } }
        }
    }

    private fun createProject(name: String, main: String): ProjectManager.Project {
        val p = domain.projects.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        domain.projects.writeFile(p, "src/main.rs", main)
        return p
    }

    private fun wakeAndUnlock() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        runCatching { automation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close() }
        runCatching { automation.executeShellCommand("wm dismiss-keyguard").close() }
        runCatching {
            automation.executeShellCommand(
                "pm grant org.rusty.app android.permission.POST_NOTIFICATIONS",
            ).close()
        }
    }

    private fun waitFor(message: String, timeoutMs: Long = 30_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            runCatching { composeRule.mainClock.advanceTimeByFrame() }
            runCatching { composeRule.waitForIdle() }
            if (condition()) return
            Thread.sleep(100)
        }
        throw AssertionError(
            "$message; probe=${UiProbe.snapshotJson()} " +
                "state=${composeRule.activity.lifecycle.currentState} " +
                "focus=${composeRule.activity.hasWindowFocus()}",
        )
    }

    private fun waitTerminal(jobId: String, timeoutMs: Long = 240_000): JSONObject {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val j = domain.mcpJobs.getLogs(jobId, 0, 1000, "all")
            if (j.getString("status") in setOf("succeeded", "failed", "cancelled", "stopped")) return j
            Thread.sleep(100)
        }
        error("job timed out: $jobId")
    }

    @Test
    fun headlessBuildRunLeavesUiUnchanged() {
        assumeTrue("toolchain unavailable", TestToolchain.ensure(context) != null)
        val name = "m3a_ui_h_${System.currentTimeMillis()}"
        createProject(name, "fn main() {\n    println!(\"UI_HEADLESS_OK\");\n}\n")
        // ProjectsScreen's SideEffect publishes screen="home" once Compose has composed.
        waitFor("home screen did not compose") { UiProbe.current().screen == "home" }
        val before = UiProbe.current()
        val b = domain.mcpJobs.startBuild(name)
        assertEquals("succeeded", waitTerminal(b.getString("jobId")).getString("status"))
        val r = domain.mcpJobs.startRun(name)
        assertEquals("succeeded", waitTerminal(r.getString("jobId")).getString("status"))
        val after = UiProbe.current()
        assertEquals("home", after.screen)
        assertEquals(before.editorProject, after.editorProject)
        assertEquals(before.editorFile, after.editorFile)
        assertEquals(null, after.aiNotice)
        assertEquals(null, domain.aiNotice.value)
        assertTrue(
            "headless run must never render IME",
            after.editorProject == null,
        )
    }

    @Test
    fun aiJobTakesOverUserRunWithNonBlockingNotice() {
        assumeTrue("toolchain unavailable", TestToolchain.ensure(context) != null)
        val name = "m3a_ui_c_${System.currentTimeMillis()}"
        val p = createProject(name, "fn main() {\n    loop {}\n}\n")
        // MainActivity registers the shared UI runner during onCreate.
        waitFor("uiRunner was not registered by MainActivity") { domain.uiRunner != null }
        val uiRunner = domain.uiRunner!!
        uiRunner.run(p)
        waitFor("user-started Run did not reach terminal") { domain.busy.kindOf(name) == "terminal" }
        val b = domain.mcpJobs.startBuild(name)
        assertEquals("succeeded", waitTerminal(b.getString("jobId")).getString("status"))
        val notice = domain.aiNotice.value
        assertNotNull("AI takeover must post a non-blocking notice", notice)
        assertTrue("unexpected notice: $notice", notice!!.contains("AI stopped your"))
        assertTrue("notice must name the stopped project", notice.contains(name))
        assertFalse("busy must be released after takeover", domain.busy.isBusy(name))
        // If the activity is still composed/resumed, the same notice is mirrored to the probe
        // used by the state-driven manual test; clear it cleanly afterwards.
        if (UiProbe.current().appResumed) {
            waitFor("probe did not receive AI notice") { UiProbe.current().aiNotice == notice }
        }
        domain.clearAiNotice()
        assertTrue(domain.projects.list().firstOrNull { it.name == name } != null)
    }
}
