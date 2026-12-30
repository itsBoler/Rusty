package org.rusty.app

import android.content.Context
import android.os.PowerManager
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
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
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.rusty.app.mcp.McpRuntime
import org.rusty.app.mcp.McpTools
import org.rusty.app.projects.ProjectManager

/**
 * M2b.1 emulator UI tests driving the real MainActivity/Compose screens for
 * M2-32..M2-37 (reload/on-resume, dirty AI-wins + Restore, Save/Run split,
 * AI-active chip, Home/file dropdown updates, open-file notices).
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class M2bUiTest {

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
        // Keep the emulator screen awake during long reload/run waits; otherwise an
        // Activity pause (screen off) removes the Compose hierarchy from the rule.
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        wakeAndUnlock()
        @Suppress("DEPRECATION")
        wakeLock = context.getSystemService(PowerManager::class.java)
            .newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "Rusty:M2bUiTest",
            )
            .apply { acquire(15 * 60 * 1000L) }
    }

    @After
    fun tearDown() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        for (name in created.reversed()) {
            val p = manager.list().firstOrNull { it.name == name } ?: continue
            runCatching { manager.delete(p) }
        }
    }

    private fun createProject(name: String, main: String): ProjectManager.Project {
        val p = manager.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        manager.writeFile(p, "src/main.rs", main)
        return p
    }

    private fun nodeCount(tag: String): Int =
        runCatching { composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().size }.getOrDefault(0)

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

    /** Recover from an emulator screen/keyguard pause during a long build/run. */
    private fun ensureResumed() {
        wakeAndUnlock()
        if (!composeRule.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        }
        composeRule.waitForIdle()
    }

    private fun openProject(name: String) {
        assertFalse("activity finished before openProject", composeRule.activity.isFinishing)
        ensureResumed()
        assertTrue(
            "activity not RESUMED before openProject: ${composeRule.activity.lifecycle.currentState}",
            composeRule.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
        )
        composeRule.waitUntil(15_000) { nodeCount("open_project_$name") > 0 }
        composeRule.onNodeWithTag("open_project_$name").performClick()
        composeRule.waitUntil(15_000) { nodeCount("editor_field") > 0 }
    }

    private fun editorText(): String {
        val node = runCatching { composeRule.onNodeWithTag("editor_field").fetchSemanticsNode() }
            .getOrNull() ?: return ""
        return runCatching { node.config[SemanticsProperties.EditableText].text }.getOrDefault("")
    }

    private fun waitForEditorText(marker: String, timeout: Long = 10_000) {
        composeRule.waitUntil(timeout) { editorText().contains(marker) }
    }

    private fun waitProbe(message: String, timeout: Long = 15_000, condition: () -> Boolean) {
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

    private fun focusEditorForAccessory() {
        composeRule.onNodeWithTag("editor_field").performClick()
        composeRule.waitUntil(5_000) {
            runCatching { composeRule.onNodeWithTag("editor_accessory").fetchSemanticsNode(); true }
                .getOrDefault(false)
        }
        composeRule.waitForIdle()
    }

    private fun hasText(text: String, substring: Boolean = false): Boolean =
        runCatching {
            composeRule.onAllNodesWithText(text, substring = substring, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }.getOrDefault(false)

    private fun tool(name: String, args: JSONObject) {
        val r = tools.callTool(name, args)
        assertFalse("tool $name failed: ${r.text}", r.isError)
    }

    @Test
    fun editorReloadsOnAiEditAndOnResume() {
        val name = "ui_reload_${System.currentTimeMillis()}"
        createProject(name, "fn main() {\n    println!(\"DISK_VERSION\");\n}\n")
        openProject(name)
        waitForEditorText("DISK_VERSION")

        // M2-32 clean reload while editor is open.
        tool(
            "write_file",
            JSONObject().put("project", name).put("path", "src/main.rs")
                .put("content", "fn main() {\n    println!(\"RELOAD_1\");\n}\n"),
        )
        waitForEditorText("RELOAD_1")
        assertTrue(hasText("reloaded from disk", substring = true))

        // M2-32 on-resume: pause/stop the activity (STARTED), edit disk, resume.
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        composeRule.waitUntil(5_000) { !UiProbe.current().appResumed }
        tool(
            "write_file",
            JSONObject().put("project", name).put("path", "src/main.rs")
                .put("content", "fn main() {\n    println!(\"RELOAD_2\");\n}\n"),
        )
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitUntil(5_000) { UiProbe.current().appResumed }
        waitForEditorText("RELOAD_2")
    }

    @Test
    fun dirtyBufferAiWinsShowsNoticeAndRestoreMyVersion() {
        val name = "ui_restore_${System.currentTimeMillis()}"
        val p = createProject(name, "fn main() {\n    println!(\"SAVED\");\n}\n")
        openProject(name)
        waitForEditorText("SAVED")

        focusEditorForAccessory()
        composeRule.onNodeWithTag("snippet_fn").performClick()
        composeRule.waitUntil(5_000) { editorText() != "fn main() {\n    println!(\"SAVED\");\n}\n" }
        val dirtyText = editorText()
        composeRule.onNodeWithText("● unsaved · Save").assertIsDisplayed()

        tool(
            "write_file",
            JSONObject().put("project", name).put("path", "src/main.rs")
                .put("content", "fn main() {\n    println!(\"AI_DIRTY_VERSION\");\n}\n"),
        )
        waitForEditorText("AI_DIRTY_VERSION")
        composeRule.waitUntil(5_000) {
            hasText("Restore my version") && hasText("unsaved edits discarded", substring = true)
        }
        composeRule.onNodeWithText("Restore my version").assertIsDisplayed()
        assertTrue(UiProbe.current().restoreButtonShown)

        // Switching to another app can destroy/recreate MainActivity while the MCP
        // process stays alive; the in-memory snapshot must survive so Restore still works.
        composeRule.activityRule.scenario.recreate()
        composeRule.waitUntil(15_000) {
            hasText("Restore my version") && UiProbe.current().restoreButtonShown
        }
        composeRule.onNodeWithText("Restore my version").assertIsDisplayed()
        composeRule.onNodeWithText("Restore my version").performClick()
        composeRule.waitUntil(5_000) { editorText() == dirtyText }
        assertEquals(
            "disk must still hold the AI version after Restore my version",
            "fn main() {\n    println!(\"AI_DIRTY_VERSION\");\n}\n",
            File(p.dir, "src/main.rs").readText(),
        )
        composeRule.onNodeWithText("● unsaved · Save").assertIsDisplayed()
    }

    @Test
    fun zRunButtonDisabledUntilBufferSavedThenRuns() {
        val tc = TestToolchain.ensure(context)
        assumeTrue("toolchain not installed and no URL provided", tc != null)

        val name = "ui_run_${System.currentTimeMillis()}"
        val p = createProject(name, "fn main() {\n    println!(\"DISK_RUN_VERSION\");\n}\n")
        openProject(name)
        waitForEditorText("DISK_RUN_VERSION")

        focusEditorForAccessory()
        composeRule.onNodeWithTag("snippet_fn").performClick()
        composeRule.waitUntil(5_000) { UiProbe.current().dirty }
        composeRule.onNodeWithText("● unsaved · Save").assertIsDisplayed()
        val editedText = editorText()
        val originalDisk = File(p.dir, "src/main.rs").readText()

        // Run is disabled while dirty and does not auto-save.
        composeRule.onNodeWithTag("run_button").assertIsNotEnabled()
        assertEquals("Run must not auto-save dirty buffer", originalDisk, File(p.dir, "src/main.rs").readText())

        // Saving enables Run and writes the edited buffer.
        composeRule.onNodeWithTag("save_button").performClick()
        composeRule.waitUntil(5_000) { !UiProbe.current().dirty }
        composeRule.waitUntil(5_000) {
            File(p.dir, "src/main.rs").readText() == editedText
        }
        assertTrue("disk must have changed from the old file", editedText != originalDisk)
        composeRule.onNodeWithTag("run_button").assertIsEnabled()
        composeRule.onNodeWithTag("run_button").performClick()
        waitProbe("Run did not finish", 120_000) {
            val s = UiProbe.current().runStatus
            s.contains("Finished") || s.contains("failed") || s.contains("Error") || s.contains("Exited")
        }
        assertTrue(
            "Run must start the real build/run pipeline, status=${UiProbe.current().runStatus}",
            UiProbe.current().runStatus.contains("Compiling") ||
                UiProbe.current().runStatus.contains("Running") ||
                UiProbe.current().runStatus.contains("Finished") ||
                UiProbe.current().runStatus.contains("Error") ||
                UiProbe.current().runStatus.contains("failed"),
        )
    }

    @Test
    fun saveButtonWritesBufferWithoutStartingRun() {
        val name = "ui_save_${System.currentTimeMillis()}"
        val p = createProject(name, "fn main() {\n    println!(\"SAVE_ONLY\");\n}\n")
        openProject(name)
        waitForEditorText("SAVE_ONLY")
        focusEditorForAccessory()
        composeRule.onNodeWithTag("snippet_fn").performClick()
        composeRule.waitUntil(10_000) { UiProbe.current().dirty }
        val dirtyText = editorText()
        val runStatusBefore = UiProbe.current().runStatus
        composeRule.onNodeWithTag("save_button").performClick()
        composeRule.waitUntil(10_000) { !UiProbe.current().dirty }
        composeRule.waitUntil(10_000) { File(p.dir, "src/main.rs").readText() == dirtyText }
        assertEquals(runStatusBefore, UiProbe.current().runStatus)
    }

    @Test
    fun aiActiveChipIsRenderedAndNonBlocking() {
        val session = "sess-chip-${System.currentTimeMillis()}"
        assertFalse(hasText("● AI active", substring = true))
        McpRuntime.status.sessionOpened(session, "OpenCode", "2.5.1")
        composeRule.waitUntil(5_000) { hasText("● AI active", substring = true) }
        composeRule.onNodeWithText("● AI active", substring = true).assertIsDisplayed()
        assertTrue(UiProbe.current().chipShown)

        McpRuntime.status.callStarted("write_file")
        composeRule.waitUntil(5_000) { hasText("AI active: write_file", substring = true) }
        composeRule.onNodeWithText("AI active: write_file", substring = true).assertIsDisplayed()
        McpRuntime.status.callFinished("write_file")
        McpRuntime.status.sessionClosed(session)
        composeRule.waitUntil(5_000) { !hasText("● AI active", substring = true) }
    }

    @Test
    fun homeListDropdownAndOpenFileNoticesUpdateWithoutTakeover() {
        val name = "ui_files_${System.currentTimeMillis()}"
        createProject(name, "fn main() {}\n")
        openProject(name)
        waitForEditorText("fn main() {}")

        // No takeover: focus the editor; AI create/edit/rename/delete of another file
        // must not open dialogs or steal focus.
        composeRule.onNodeWithTag("editor_field").performClick()
        composeRule.onNodeWithTag("editor_field").assertIsFocused()
        tool(
            "create_file",
            JSONObject().put("project", name).put("path", "src/ai_new.rs")
                .put("content", "fn ai_new() {}\n"),
        )
        tool(
            "write_file",
            JSONObject().put("project", name).put("path", "src/ai_new.rs")
                .put("content", "fn ai_new() { let _ = 1; }\n"),
        )
        waitProbe("editor file list should include src/ai_new.rs") {
            UiProbe.current().editorFiles.contains("src/ai_new.rs")
        }
        composeRule.onNodeWithTag("editor_field").assertIsFocused()
        assertFalse(hasText("New source file"))
        assertFalse(hasText("Rename src/ai_new.rs"))

        // M2-37 Home list updates on AI create/delete.
        val tempName = "ui_home_${System.currentTimeMillis()}"
        composeRule.onNodeWithTag("open_explorer").performClick()
        composeRule.waitUntil(5_000) {
            runCatching { composeRule.onNodeWithTag("explorer_drawer").fetchSemanticsNode(); true }
                .getOrDefault(false)
        }
        composeRule.onNodeWithTag("all_projects_button").performClick()
        composeRule.waitUntil(10_000) { UiProbe.current().screen == "home" }
        tool("create_project", JSONObject().put("name", tempName).put("template", "terminal"))
        created += tempName
        waitProbe("Home should show temp project $tempName") { nodeCount("open_project_$tempName") > 0 }
        composeRule.onNodeWithTag("open_project_$tempName").assertIsDisplayed()
        tool("delete_project", JSONObject().put("name", tempName))
        created.remove(tempName)
        waitProbe("Home should remove temp project $tempName") { nodeCount("open_project_$tempName") == 0 }
        openProject(name)
        waitForEditorText("fn main() {}")

        // M2-37 dropdown create + open-file rename notice.
        composeRule.onNodeWithTag("file_dropdown").performClick()
        waitProbe("file dropdown should list src/ai_new.rs") { nodeCount("file_item_src/ai_new.rs") > 0 }
        composeRule.onNodeWithTag("file_item_src/ai_new.rs").performClick()
        waitProbe("selecting src/ai_new.rs should open it") { UiProbe.current().editorFile == "src/ai_new.rs" }

        tool(
            "rename_file",
            JSONObject().put("project", name).put("from", "src/ai_new.rs").put("to", "src/ai_renamed.rs"),
        )
        waitProbe("open-file rename notice + list update") {
            UiProbe.current().fileMissing &&
                UiProbe.current().notice.contains("file removed from disk") &&
                UiProbe.current().editorFiles.contains("src/ai_renamed.rs") &&
                !UiProbe.current().editorFiles.contains("src/ai_new.rs")
        }
        composeRule.onNodeWithText("file removed from disk", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("save_button").assertIsNotEnabled()
        assertTrue(nodeCount("editor_field") > 0)

        composeRule.onNodeWithTag("file_dropdown").performClick()
        waitProbe("file dropdown should list src/ai_renamed.rs") { nodeCount("file_item_src/ai_renamed.rs") > 0 }
        composeRule.onNodeWithTag("file_item_src/ai_renamed.rs").performClick()
        waitProbe("selecting src/ai_renamed.rs should load it") {
            UiProbe.current().editorFile == "src/ai_renamed.rs" && !UiProbe.current().fileMissing
        }
        composeRule.onNodeWithTag("save_button").assertIsEnabled()

        // M2-37 open-file delete notice + list update, editor stays open.
        tool(
            "delete_file",
            JSONObject().put("project", name).put("path", "src/ai_renamed.rs"),
        )
        waitProbe("open-file delete notice + list update") {
            UiProbe.current().fileMissing &&
                UiProbe.current().notice.contains("file removed from disk") &&
                !UiProbe.current().editorFiles.contains("src/ai_renamed.rs")
        }
        composeRule.onNodeWithText("file removed from disk", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("save_button").assertIsNotEnabled()
        assertTrue(nodeCount("editor_field") > 0)
    }
    @Test
    fun settingsHardeningControlsExist() {
        composeRule.onNodeWithText("Settings").performClick()
        composeRule.waitUntil(5_000) { UiProbe.current().screen == "settings" }
        assertTrue(composeRule.onAllNodesWithText("Apply port").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("Copy setup command").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("Rotate token").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithText("MCP port (1024–65535)").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun statusScreenShowsSummaryAtTopAndNewestFirst() {
        composeRule.onNodeWithText("Settings").performClick()
        composeRule.waitUntil(5_000) { UiProbe.current().screen == "settings" }
        composeRule.onNodeWithText("MCP status / report").performClick()
        composeRule.waitUntil(5_000) { UiProbe.current().screen == "mcp" }
        composeRule.onNodeWithText("summary:", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("newest first", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

}
