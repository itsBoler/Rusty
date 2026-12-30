package org.rusty.app

import android.content.Context
import android.os.PowerManager
import android.view.WindowManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.mcp.McpRuntime
import org.rusty.app.projects.ProjectManager

/** Editor workspace comfort: chrome, tabs, accessory row, terminal panel, drawer and persistence. */
@RunWith(AndroidJUnit4::class)
class EditorRedesignTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var context: Context
    private lateinit var manager: ProjectManager
    private val created = mutableListOf<String>()
    private var wakeLock: PowerManager.WakeLock? = null

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        manager = (context.applicationContext as RustyApp).domain.projects
        McpRuntime.status.serverStopped()
        UiProbe.clearBanner()
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        runCatching { automation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close() }
        runCatching { automation.executeShellCommand("wm dismiss-keyguard").close() }
        runCatching {
            automation.executeShellCommand("pm grant org.rusty.app android.permission.POST_NOTIFICATIONS").close()
        }
        @Suppress("DEPRECATION")
        wakeLock = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "Rusty:EditorRedesignTest")
            .apply { acquire(10 * 60 * 1000L) }
    }

    @After
    fun tearDown() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        for (name in created.reversed()) {
            manager.list().firstOrNull { it.name == name }?.let { runCatching { manager.delete(it) } }
            (context.applicationContext as RustyApp).domain.terminalSessions.close(name)
            (context.applicationContext as RustyApp).domain.workspace.clear(name)
        }
    }

    private fun ensureResumed() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        runCatching { automation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close() }
        runCatching { automation.executeShellCommand("wm dismiss-keyguard").close() }
        if (!composeRule.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        }
        runCatching { composeRule.waitForIdle() }
    }

    private fun waitFor(message: String, timeout: Long = 15_000, condition: () -> Boolean) {
        ensureResumed()
        val end = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < end) {
            runCatching { composeRule.mainClock.advanceTimeByFrame() }
            runCatching { composeRule.waitForIdle() }
            if (condition()) return
            Thread.sleep(50)
        }
        throw AssertionError("$message; probe=${UiProbe.snapshotJson()}")
    }

    private fun nodeExists(tag: String): Boolean =
        runCatching { composeRule.onNodeWithTag(tag).fetchSemanticsNode(); true }.getOrDefault(false)

    private fun hasText(text: String, substring: Boolean = false): Boolean =
        runCatching {
            composeRule.onNodeWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNode()
            true
        }.getOrDefault(false)

    private fun editorText(): String {
        val node = runCatching { composeRule.onNodeWithTag("editor_field").fetchSemanticsNode() }.getOrNull() ?: return ""
        return runCatching { node.config[SemanticsProperties.EditableText].text }.getOrDefault("")
    }

    private fun openProject(name: String) {
        waitFor("home not composed") { UiProbe.current().screen == "home" }
        waitFor("project not listed") { nodeExists("open_project_$name") }
        composeRule.onNodeWithTag("open_project_$name").performClick()
        waitFor("editor did not open") { UiProbe.current().editorProject == name }
        waitFor("editor viewport not composed") { nodeExists("editor_viewport") }
    }

    private fun leaveProject() {
        composeRule.onNodeWithTag("open_explorer").performClick()
        waitFor("explorer drawer not shown") { nodeExists("explorer_drawer") }
        composeRule.onNodeWithTag("all_projects_button").performClick()
        waitFor("did not return home") { UiProbe.current().screen == "home" }
    }

    private fun openOverflowItem(label: String) {
        composeRule.onNodeWithTag("editor_overflow").performClick()
        waitFor("overflow item $label missing") { hasText(label) }
        composeRule.onNodeWithText(label).performClick()
    }


    @Test
    fun autosavesOnTabSwitchLeaveAndOnStop() {
        val name = "editor_autosave_${System.currentTimeMillis()}"
        val p = manager.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        manager.writeFile(p, "src/main.rs", "fn main() {\n    println!(\"AUTOSAVE_MAIN\");\n}\n")
        manager.writeFile(p, "src/extra.rs", "fn extra() {\n    println!(\"AUTOSAVE_EXTRA\");\n}\n")
        openProject(name)

        composeRule.onNodeWithTag("editor_field").performClick()
        waitFor("accessory not shown") { nodeExists("editor_accessory") }
        composeRule.onNodeWithTag("snippet_fn").performClick()
        waitFor("main edit not dirty") { UiProbe.current().dirty }
        val editedMain = editorText()
        assertFalse(editedMain == "fn main() {\n    println!(\"AUTOSAVE_MAIN\");\n}\n")

        // Switching files must save the dirty buffer first.
        composeRule.onNodeWithTag("file_dropdown").performClick()
        waitFor("extra.rs not listed") { nodeExists("file_item_src/extra.rs") }
        composeRule.onNodeWithTag("file_item_src/extra.rs").performClick()
        waitFor("extra.rs not opened") { UiProbe.current().editorFile == "src/extra.rs" }
        waitFor("main.rs was not auto-saved on tab switch") {
            File(p.dir, "src/main.rs").readText() == editedMain
        }

        // ON_STOP must auto-save too.
        composeRule.onNodeWithTag("editor_field").performClick()
        waitFor("accessory not shown on extra") { nodeExists("editor_accessory") }
        composeRule.onNodeWithTag("snippet_fn").performClick()
        waitFor("extra edit not dirty") { UiProbe.current().dirty }
        val editedExtra = editorText()
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        waitFor("extra.rs was not auto-saved on ON_STOP") {
            File(p.dir, "src/extra.rs").readText() == editedExtra
        }
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor("editor did not resume") { UiProbe.current().editorProject == name }

        // Leaving the editor must auto-save the final edit.
        composeRule.onNodeWithTag("editor_field").performClick()
        waitFor("accessory not shown after resume") { nodeExists("editor_accessory") }
        composeRule.onNodeWithTag("snippet_fn").performClick()
        waitFor("extra edit 2 not dirty") { UiProbe.current().dirty }
        val finalExtra = editorText()
        leaveProject()
        waitFor("extra.rs was not auto-saved on leave") {
            File(p.dir, "src/extra.rs").readText() == finalExtra
        }
    }

    @Test
    fun failedAutosaveKeepsEditorOpenAndShowsError() {
        val name = "editor_save_fail_${System.currentTimeMillis()}"
        val p = manager.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        manager.writeFile(p, "src/main.rs", "fn main() {\n    println!(\"BEFORE_DELETE\");\n}\n")
        openProject(name)

        composeRule.onNodeWithTag("editor_field").performClick()
        waitFor("accessory not shown") { nodeExists("editor_accessory") }
        composeRule.onNodeWithTag("snippet_fn").performClick()
        waitFor("edit not dirty") { UiProbe.current().dirty }
        val dirtyText = editorText()

        // Remove the file on disk: auto-save must not overwrite it and leaving must stay.
        val domain = (context.applicationContext as RustyApp).domain
        val tools = org.rusty.app.mcp.McpTools(manager, domain.busy)
        val result = tools.callTool(
            "delete_file",
            org.json.JSONObject().put("project", name).put("path", "src/main.rs"),
        )
        assertFalse(result.isError)
        waitFor("deleted file not noticed") { UiProbe.current().fileMissing }

        // Run must abort when the pre-run save fails.
        composeRule.onNodeWithTag("run_button").performClick()
        waitFor("Run did not report save failure") {
            UiProbe.current().notice.contains("save failed")
        }
        assertTrue("Run must not start when saving fails", UiProbe.current().runStatus == "Idle")
        assertFalse("deleted file must not be recreated by Run", File(p.dir, "src/main.rs").exists())

        composeRule.onNodeWithTag("open_explorer").performClick()
        waitFor("explorer not shown") { nodeExists("explorer_drawer") }
        composeRule.onNodeWithTag("all_projects_button").performClick()
        waitFor("save failure not shown") {
            UiProbe.current().editorProject == name &&
                UiProbe.current().notice.contains("save failed")
        }
        assertTrue(hasText("save failed", substring = true))
        assertFalse("deleted file must not be recreated", File(p.dir, "src/main.rs").exists())
        assertEquals("buffer must be kept after failed save", dirtyText, editorText())

        // Back also stays on the save error.
        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        runCatching { composeRule.waitForIdle() }
        waitFor("back should stay on save failure") {
            UiProbe.current().editorProject == name && UiProbe.current().notice.contains("save failed")
        }
    }

    @Test
    fun chromeTabsAccessoryUndoRedoWordWrapAndTerminal() {
        val name = "editor_redesign_${System.currentTimeMillis()}"
        val p = manager.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        val original = "fn main() {\n    println!(\"EDITOR_CHROME\");\n}\n"
        manager.writeFile(p, "src/main.rs", original)
        openProject(name)

        assertTrue(nodeExists("open_explorer"))
        assertTrue(nodeExists("save_button"))
        assertTrue(nodeExists("run_button"))
        assertTrue(nodeExists("editor_overflow"))
        assertTrue(nodeExists("file_tab_src/main.rs"))
        assertTrue(nodeExists("file_tab_Cargo.toml"))
        assertFalse("accessory row hidden while keyboard is closed", nodeExists("editor_accessory"))
        assertFalse("terminal starts closed on a fresh project", nodeExists("terminal_panel"))
        assertFalse(nodeExists("terminal_collapsed"))

        composeRule.onNodeWithTag("editor_field").performClick()
        waitFor("accessory row not shown when editing") { nodeExists("editor_accessory") }
        assertTrue(nodeExists("accessory_tab"))
        assertTrue(nodeExists("accessory_undo"))
        assertTrue(nodeExists("accessory_redo"))
        assertFalse("placeholder completion text must be gone", hasText("Completions appear as you type", substring = true))

        composeRule.onNodeWithTag("snippet_fn").performClick()
        waitFor("snippet did not make buffer dirty") {
            UiProbe.current().dirty && editorText().length == original.length + 3
        }
        assertTrue(hasText("● unsaved · Save"))
        val afterSnippet = editorText()
        composeRule.onNodeWithTag("accessory_undo").performClick()
        waitFor("undo did not restore text") { editorText() == original }
        composeRule.onNodeWithTag("accessory_redo").performClick()
        waitFor("redo did not reapply edit") { editorText() == afterSnippet }

        openOverflowItem("Word wrap: Off")
        composeRule.onNodeWithTag("editor_overflow").performClick()
        waitFor("word wrap toggle did not update") { hasText("Word wrap: On") }
        composeRule.onNodeWithText("Word wrap: On").performClick()

        openOverflowItem("Open terminal")
        waitFor("terminal panel not shown") { nodeExists("terminal_panel") }
        assertTrue(nodeExists("terminal_tab_terminal"))
        assertTrue(nodeExists("terminal_tab_ai_log"))
        assertTrue(nodeExists("terminal_copy"))
        assertTrue(nodeExists("terminal_clear"))
        assertTrue(nodeExists("terminal_maximize"))
        waitFor("terminal view not attached") { nodeExists("terminal_view") }

        // AI log tab is read-only and selecting it does not close the terminal.
        composeRule.onNodeWithTag("terminal_tab_ai_log").performClick()
        waitFor("AI log tab not shown") { nodeExists("ai_log_view") }
        composeRule.onNodeWithTag("terminal_tab_terminal").performClick()
        waitFor("terminal tab not restored") { nodeExists("terminal_view") }

        // Maximize hides the editor; system Back restores it instead of leaving the project.
        composeRule.onNodeWithTag("terminal_maximize").performClick()
        waitFor("editor should be hidden while terminal is maximized") { !nodeExists("editor_field") }
        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("back should restore editor from maximized terminal") { nodeExists("editor_field") }
        assertTrue("still inside project after unmaximize", UiProbe.current().editorProject == name)
    }

    @Test
    fun collapsedTerminalCompletionsAndWorkspacePersistence() {
        val name = "editor_persist_${System.currentTimeMillis()}"
        val p = manager.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        manager.writeFile(p, "src/main.rs", "fn main() {\n    println!(\"PERSIST\");\n}\n")
        manager.writeFile(p, "src/extra.rs", "fn extra() {\n    println!(\"x\");\n}\n")
        openProject(name)

        openOverflowItem("Open terminal")
        waitFor("terminal panel not shown") { nodeExists("terminal_panel") }
        waitFor("terminal view not attached") { nodeExists("terminal_view") }

        // Collapse the terminal: status line remains, editor stays visible.
        openOverflowItem("Collapse terminal")
        waitFor("collapsed terminal bar not shown") { nodeExists("terminal_collapsed") }
        assertTrue(nodeExists("editor_field"))
        assertTrue(hasText("Terminal ·", substring = true))

        // Open a second file via the file dropdown; it becomes an open tab.
        composeRule.onNodeWithTag("file_dropdown").performClick()
        waitFor("file menu missing extra.rs") { nodeExists("file_item_src/extra.rs") }
        composeRule.onNodeWithTag("file_item_src/extra.rs").performClick()
        waitFor("extra.rs did not open") { UiProbe.current().editorFile == "src/extra.rs" }
        assertTrue(nodeExists("file_tab_src/extra.rs"))

        // Typing a partial identifier shows the completions row above the token row.
        composeRule.onNodeWithTag("editor_field").performTouchInput { click(Offset(5f, 12f)) }
        waitFor("editor accessory not shown") { nodeExists("editor_accessory") }
        composeRule.onNodeWithTag("editor_field").performTextInput("pri")
        waitFor("completion row did not appear") { nodeExists("completion_println") }

        // Leave and reopen: open tabs, active tab and collapsed terminal state persist.
        leaveProject()
        openProject(name)
        waitFor("active tab not restored") { UiProbe.current().editorFile == "src/extra.rs" }
        assertTrue(nodeExists("file_tab_src/extra.rs"))
        assertTrue(nodeExists("terminal_collapsed"))

        // Drawer closes on Back, not leaving the project.
        composeRule.onNodeWithTag("open_explorer").performClick()
        waitFor("explorer drawer not shown") { nodeExists("explorer_drawer") }
        composeRule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("back should close drawer") { !nodeExists("explorer_drawer") }
        assertTrue(UiProbe.current().editorProject == name)
    }
}
