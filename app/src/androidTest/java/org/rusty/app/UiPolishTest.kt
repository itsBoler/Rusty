package org.rusty.app

import android.content.Context
import android.os.PowerManager
import android.view.WindowManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.mcp.McpRuntime
import org.rusty.app.mcp.McpTools
import org.rusty.app.projects.ProjectManager

/**
 * Visual stability regression guard: AI activity must not shift navigation or resize the
 * editor viewport, and file edits must not steal focus/open dialogs.
 */
@RunWith(AndroidJUnit4::class)
class UiPolishTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var context: Context
    private lateinit var manager: ProjectManager
    private lateinit var tools: McpTools
    private val created = mutableListOf<String>()
    private var wakeLock: PowerManager.WakeLock? = null

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        val domain = (context.applicationContext as RustyApp).domain
        manager = domain.projects
        tools = McpTools(manager, domain.busy)
        McpRuntime.status.serverStopped()
        UiProbe.clearBanner()
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        wakeAndUnlock()
        @Suppress("DEPRECATION")
        wakeLock = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "Rusty:UiPolishTest")
            .apply { acquire(10 * 60 * 1000L) }
    }

    @After
    fun tearDown() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        for (name in created.reversed()) {
            manager.list().firstOrNull { it.name == name }?.let { runCatching { manager.delete(it) } }
        }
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

    private fun ensureResumed() {
        wakeAndUnlock()
        if (!composeRule.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        }
        composeRule.waitForIdle()
    }

    private fun createProject(name: String, main: String): ProjectManager.Project {
        val p = manager.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        manager.writeFile(p, "src/main.rs", main)
        return p
    }

    private fun tool(name: String, args: JSONObject) {
        val r = tools.callTool(name, args)
        assertTrue("tool $name failed: ${r.text}", !r.isError)
    }

    private fun hasText(text: String, substring: Boolean = false): Boolean =
        runCatching {
            composeRule.onNodeWithText(text, substring = substring, useUnmergedTree = true)
                .fetchSemanticsNode()
            true
        }.getOrDefault(false)

    private fun waitFor(message: String, timeout: Long = 15_000, condition: () -> Boolean) {
        ensureResumed()
        val end = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < end) {
            runCatching { composeRule.mainClock.advanceTimeByFrame() }
            runCatching { composeRule.waitForIdle() }
            if (condition()) return
            Thread.sleep(50)
        }
        throw AssertionError(
            "$message; probe=${UiProbe.snapshotJson()} state=${composeRule.activity.lifecycle.currentState}",
        )
    }

    private fun assertSameBounds(message: String, before: Rect, after: Rect) {
        assertEquals("$message left", before.left, after.left, 0.5f)
        assertEquals("$message top", before.top, after.top, 0.5f)
        assertEquals("$message width", before.width, after.width, 0.5f)
        assertEquals("$message height", before.height, after.height, 0.5f)
    }

    @Test
    fun aiChipDoesNotShiftHomeActions() {
        waitFor("home not composed") {
            UiProbe.current().screen == "home" && UiProbe.current().appResumed
        }
        waitFor("home Settings not composed") { hasText("Settings") }
        val before = composeRule.onNodeWithText("Settings").fetchSemanticsNode().boundsInRoot
        val session = "sess-polish-${System.currentTimeMillis()}"
        McpRuntime.status.sessionOpened(session, "OpenCode", "2.5.1")
        try {
            McpRuntime.status.callStarted("write_file")
            waitFor("AI chip not visible") { hasText("AI active: write_file", substring = true) }
            val after = composeRule.onNodeWithText("Settings").fetchSemanticsNode().boundsInRoot
            assertSameBounds("AI chip must not shift Settings button", before, after)
        } finally {
            McpRuntime.status.callFinished("write_file")
            McpRuntime.status.sessionClosed(session)
        }
    }

    @Test
    fun aiEditsDoNotResizeEditor() {
        val name = "ui_polish_${System.currentTimeMillis()}"
        createProject(name, "fn main() {\n    println!(\"V1\");\n}\n")
        waitFor("home not composed") {
            UiProbe.current().screen == "home" && UiProbe.current().appResumed
        }
        waitFor("project not listed") {
            runCatching { composeRule.onNodeWithTag("open_project_$name").fetchSemanticsNode(); true }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("open_project_$name").performClick()
        waitFor("editor did not open") { UiProbe.current().editorProject == name && UiProbe.current().editorContent.contains("V1") }
        waitFor("editor viewport not composed") {
            runCatching { composeRule.onNodeWithTag("editor_viewport").fetchSemanticsNode(); true }.getOrDefault(false)
        }
        waitFor("editor field not composed") {
            runCatching { composeRule.onNodeWithTag("editor_field").fetchSemanticsNode(); true }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("editor_field").performClick()
        waitFor("editor accessory not composed") {
            runCatching { composeRule.onNodeWithTag("editor_accessory").fetchSemanticsNode(); true }.getOrDefault(false)
        }
        composeRule.waitForIdle()
        // Let the asynchronous IME/insets settle before taking the baseline bounds.
        Thread.sleep(1_500)
        composeRule.waitForIdle()
        val editorBefore = composeRule.onNodeWithTag("editor_viewport").fetchSemanticsNode().boundsInRoot

        // AI clean edit: reload notice appears as an overlay, not a layout row; bounds stay.
        tool(
            "write_file",
            JSONObject().put("project", name).put("path", "src/main.rs")
                .put("content", "fn main() {\n    println!(\"V2\");\n}\n"),
        )
        waitFor("editor did not reload V2") { UiProbe.current().editorContent.contains("V2") }
        assertTrue(hasText("reloaded from disk", substring = true))
        val editorAfter = composeRule.onNodeWithTag("editor_viewport").fetchSemanticsNode().boundsInRoot
        assertSameBounds("AI reload must not resize editor", editorBefore, editorAfter)

        // Dirty marker + snippet strip/completions are fixed-height rows; bounds stay.
        composeRule.onNodeWithTag("snippet_fn").performClick()
        waitFor("dirty marker missing") { hasText("● unsaved · Save") }
        composeRule.waitForIdle()
        val editorDirty = composeRule.onNodeWithTag("editor_viewport").fetchSemanticsNode().boundsInRoot
        assertSameBounds("dirty state must not resize editor", editorBefore, editorDirty)

        // AI edit to another file: no dialog, bounds stay.
        tool(
            "create_file",
            JSONObject().put("project", name).put("path", "src/other.rs").put("content", "fn other() {}\n"),
        )
        waitFor("file list did not update") { UiProbe.current().editorFiles.contains("src/other.rs") }
        val editorOther = composeRule.onNodeWithTag("editor_viewport").fetchSemanticsNode().boundsInRoot
        assertSameBounds("AI other-file edit must not resize editor", editorBefore, editorOther)
        assertTrue(File(manager.projectsDir, "$name/src/other.rs").isFile)
    }
}
