package org.rusty.app

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.projects.ProjectManager

/** M3a emulator UI tests: headless build/run, UI conflict takeover notice, diagnostics screen. */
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
        for (name in created.reversed()) {
            domain.projects.list().firstOrNull { it.name == name }?.let { runCatching { domain.projects.delete(it) } }
        }
    }

    private fun nodeCount(tag: String): Int =
        runCatching { composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().size }.getOrDefault(0)

    private fun hasText(text: String, substring: Boolean = false): Boolean =
        runCatching {
            composeRule.onAllNodesWithText(text, substring = substring, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }.getOrDefault(false)

    private fun dismissAnrIfPresent() {
        runCatching {
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            val pfd = automation.executeShellCommand(
                "dumpsys window windows | grep -iE 'Application Not Responding|isn.t responding'",
            )
            val text = ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }
            if (text.contains("Not Responding", ignoreCase = true) ||
                text.contains("isn't responding", ignoreCase = true)
            ) {
                // Emulator Pixel Launcher ANR dialog: tap Wait (1080x2340 emulator).
                automation.executeShellCommand("input tap 300 1365").close()
                Thread.sleep(300)
            }
        }
    }

    private fun wakeAndUnlock() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        dismissAnrIfPresent()
        runCatching { automation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close() }
        runCatching { automation.executeShellCommand("wm dismiss-keyguard").close() }
    }

    private fun waitResumed(timeoutMs: Long = 15_000) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (composeRule.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                composeRule.waitForIdle()
                return
            }
            wakeAndUnlock()
            Thread.sleep(100)
        }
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
        val p = domain.projects.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        domain.projects.writeFile(p, "src/main.rs", "fn main() {\n    println!(\"UI_HEADLESS_OK\");\n}\n")
        waitResumed()
        composeRule.waitUntil(15_000) { hasText("Rusty") }
        val before = UiProbe.current()
        assertEquals("home", before.screen)
        val b = domain.mcpJobs.startBuild(name)
        assertEquals("succeeded", waitTerminal(b.getString("jobId")).getString("status"))
        val r = domain.mcpJobs.startRun(name)
        assertEquals("succeeded", waitTerminal(r.getString("jobId")).getString("status"))
        composeRule.waitForIdle()
        val after = UiProbe.current()
        assertEquals("home", after.screen)
        assertEquals(before.editorProject, after.editorProject)
        assertEquals(before.editorFile, after.editorFile)
        assertEquals(null, after.aiNotice)
    }

    @Test
    fun aiJobTakesOverUserRunWithNonBlockingNotice() {
        assumeTrue("toolchain unavailable", TestToolchain.ensure(context) != null)
        val name = "m3a_ui_c_${System.currentTimeMillis()}"
        val p = domain.projects.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        domain.projects.writeFile(p, "src/main.rs", "fn main() {\n    loop {}\n}\n")
        waitResumed()
        composeRule.waitUntil(15_000) { nodeCount("open_project_$name") > 0 }
        composeRule.onNodeWithTag("open_project_$name").performClick()
        composeRule.waitUntil(15_000) { nodeCount("run_button") > 0 }
        composeRule.onNodeWithTag("run_button").performClick()
        val deadline = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < deadline && domain.busy.kindOf(name) != "terminal") {
            Thread.sleep(100)
        }
        assertEquals("terminal", domain.busy.kindOf(name))
        val b = domain.mcpJobs.startBuild(name)
        assertEquals("succeeded", waitTerminal(b.getString("jobId")).getString("status"))
        composeRule.waitUntil(15_000) {
            val n = UiProbe.current().aiNotice
            n != null && n.contains("AI stopped your")
        }
        assertTrue(hasText("AI:", substring = true))
        composeRule.onNodeWithText("AI:", substring = true).assertIsDisplayed()
        assertFalse(domain.busy.isBusy(name))
        domain.clearAiNotice()
        assertTrue(domain.projects.list().firstOrNull { it.name == name } != null)
    }
}
