package org.rusty.app

import android.content.Context
import android.os.PowerManager
import android.view.WindowManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.compilation.Diagnostic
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

    private fun editorSelectionStart(): Int? {
        val node = runCatching { composeRule.onNodeWithTag("editor_field").fetchSemanticsNode() }.getOrNull() ?: return null
        return runCatching { node.config[SemanticsProperties.TextSelectionRange].start }.getOrNull()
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
    fun unsavedBufferSurvivesTabSwitchLeaveAndBackground() {
        val name = "editor_unsaved_${System.currentTimeMillis()}"
        val p = manager.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        manager.writeFile(p, "src/main.rs", "fn main() {\n    println!(\"ORIGINAL_MAIN\");\n}\n")
        manager.writeFile(p, "src/extra.rs", "fn extra() {\n    println!(\"EXTRA\");\n}\n")
        openProject(name)
        val originalMain = File(p.dir, "src/main.rs").readText()

        composeRule.onNodeWithTag("editor_field").performClick()
        waitFor("accessory not shown") { nodeExists("editor_accessory") }
        composeRule.onNodeWithTag("snippet_fn").performClick()
        waitFor("main edit not dirty") { UiProbe.current().dirty }
        val dirtyMain = editorText()
        assertTrue(hasText("● unsaved · Save"))

        // Switching files keeps the draft in memory; disk stays untouched.
        composeRule.onNodeWithTag("file_dropdown").performClick()
        waitFor("extra.rs not listed") { nodeExists("file_item_src/extra.rs") }
        composeRule.onNodeWithTag("file_item_src/extra.rs").performClick()
        waitFor("extra.rs not opened") { UiProbe.current().editorFile == "src/extra.rs" }
        assertEquals("switching tabs must not auto-save", originalMain, File(p.dir, "src/main.rs").readText())
        assertFalse(UiProbe.current().dirty)

        // Switching back restores the unsaved text and the unsaved marker.
        composeRule.onNodeWithTag("file_dropdown").performClick()
        waitFor("main.rs not listed again") { nodeExists("file_item_src/main.rs") }
        composeRule.onNodeWithTag("file_item_src/main.rs").performClick()
        waitFor("main.rs unsaved draft lost") {
            UiProbe.current().editorFile == "src/main.rs" &&
                UiProbe.current().dirty &&
                editorText() == dirtyMain
        }
        assertTrue(hasText("● unsaved · Save"))

        // Backgrounding (ON_STOP) must not auto-save either.
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        Thread.sleep(300)
        assertEquals("ON_STOP must not auto-save", originalMain, File(p.dir, "src/main.rs").readText())
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor("editor did not resume") { UiProbe.current().editorProject == name }
        waitFor("unsaved state lost after background") { UiProbe.current().dirty && editorText() == dirtyMain }

        // Leaving and reopening keeps the unsaved buffer + unsaved tag; disk is unchanged.
        leaveProject()
        openProject(name)
        waitFor("unsaved buffer lost after reopening project") {
            UiProbe.current().editorProject == name &&
                UiProbe.current().dirty &&
                editorText() == dirtyMain
        }
        assertTrue(hasText("● unsaved · Save"))
        assertEquals("leaving must not auto-save", originalMain, File(p.dir, "src/main.rs").readText())
    }

    @Test
    fun runIsDisabledWhileBufferIsUnsaved() {
        val name = "editor_run_gate_${System.currentTimeMillis()}"
        val p = manager.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        manager.writeFile(p, "src/main.rs", "fn main() {\n    println!(\"RUN_GATE\");\n}\n")
        openProject(name)
        val originalDisk = File(p.dir, "src/main.rs").readText()

        composeRule.onNodeWithTag("editor_field").performClick()
        waitFor("accessory not shown") { nodeExists("editor_accessory") }
        composeRule.onNodeWithTag("snippet_fn").performClick()
        waitFor("edit not dirty") { UiProbe.current().dirty }
        composeRule.onNodeWithTag("run_button").assertIsNotEnabled()
        assertEquals("Run must not auto-save", originalDisk, File(p.dir, "src/main.rs").readText())
        assertTrue(UiProbe.current().runStatus == "Idle")

        composeRule.onNodeWithTag("save_button").performClick()
        waitFor("save did not clear dirty") { !UiProbe.current().dirty }
        composeRule.onNodeWithTag("run_button").assertIsEnabled()
    }

    @Test
    fun explorerRenameMoveAndDeleteMainFileWork() {
        val name = "editor_explorer_main_${System.currentTimeMillis()}"
        val p = manager.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        manager.writeFile(p, "src/main.rs", "fn main() {\n    println!(\"EXPLORER_MAIN\");\n}\n")
        openProject(name)

        composeRule.onNodeWithTag("open_explorer").performClick()
        waitFor("explorer not shown") { nodeExists("explorer_drawer") }
        waitFor("main.rs not listed") { nodeExists("explorer_item_src/main.rs") }
        composeRule.onNodeWithTag("explorer_item_src/main.rs").performTouchInput { longClick() }
        waitFor("context menu not shown") { hasText("Rename") && hasText("Move to…") && hasText("Delete") }
        composeRule.onNodeWithText("Rename").performClick()
        waitFor("rename dialog not shown") { nodeExists("explorer_dialog_input") }
        composeRule.onNodeWithTag("explorer_dialog_input").performTextClearance()
        composeRule.onNodeWithTag("explorer_dialog_input").performTextInput("src/entry.rs")
        composeRule.onNodeWithTag("explorer_dialog_confirm").performClick()
        waitFor("main.rs was not renamed") {
            File(p.dir, "src/entry.rs").isFile && !File(p.dir, "src/main.rs").exists()
        }
        assertTrue(
            "generated wrapper must follow renamed entry",
            File(p.dir, "src/lib.rs").readText().contains("include!(\"entry.rs\")"),
        )
        waitFor("editor path not updated after rename") {
            UiProbe.current().editorFile == "src/entry.rs"
        }

        waitFor("renamed file not listed") { nodeExists("explorer_item_src/entry.rs") }
        composeRule.onNodeWithTag("explorer_item_src/entry.rs").performTouchInput { longClick() }
        waitFor("context menu not shown for entry.rs") { hasText("Move to…") }
        composeRule.onNodeWithText("Move to…").performClick()
        waitFor("move dialog not shown") { nodeExists("explorer_dialog_input") }
        composeRule.onNodeWithTag("explorer_dialog_input").performTextClearance()
        composeRule.onNodeWithTag("explorer_dialog_input").performTextInput("src/app/main.rs")
        composeRule.onNodeWithTag("explorer_dialog_confirm").performClick()
        waitFor("entry.rs was not moved") {
            File(p.dir, "src/app/main.rs").isFile && !File(p.dir, "src/entry.rs").exists()
        }
        assertTrue(
            "generated wrapper must follow moved entry",
            File(p.dir, "src/lib.rs").readText().contains("include!(\"app/main.rs\")"),
        )
        waitFor("editor path not updated after move") {
            UiProbe.current().editorFile == "src/app/main.rs"
        }
        waitFor("moved file not listed") { nodeExists("explorer_item_src/app/main.rs") }
        composeRule.onNodeWithTag("explorer_item_src/app/main.rs").performTouchInput { longClick() }
        waitFor("context menu not shown for moved entry") { hasText("Delete") }
        composeRule.onNodeWithText("Delete").performClick()
        waitFor("delete confirm not shown") { nodeExists("explorer_delete_confirm") }
        composeRule.onNodeWithTag("explorer_delete_confirm").performClick()
        waitFor("moved entry was not deleted") { !File(p.dir, "src/app/main.rs").exists() }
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

    @Test
    fun goToLineMovesCursorToRequestedLineAndColumn() {
        val name = "editor_goto_${System.currentTimeMillis()}"
        val p = manager.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        manager.writeFile(p, "src/main.rs", "fn main() {\n    let score = 0;\n}\n")
        openProject(name)
        openOverflowItem("Go to line")
        waitFor("go to line dialog not shown") { nodeExists("go_to_line_input") }
        composeRule.onNodeWithTag("go_to_line_input").performTextClearance()
        composeRule.onNodeWithTag("go_to_line_input").performTextInput("2:5")
        composeRule.onNodeWithTag("go_to_line_confirm").performClick()
        waitFor("go to line did not move cursor") { editorSelectionStart() == 16 }
    }

    @Test
    fun findReplaceAndProjectSearchWork() {
        val name = "editor_find_${System.currentTimeMillis()}"
        val p = manager.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        manager.writeFile(p, "src/main.rs", "let score = 0;\nlet score2 = score;\n")
        manager.writeFile(p, "src/extra.rs", "pub score: u32,\n")
        val originalDisk = File(p.dir, "src/main.rs").readText()
        openProject(name)
        openOverflowItem("Find")
        waitFor("find panel not shown") { nodeExists("find_panel") }
        composeRule.onNodeWithTag("find_query").performClick()
        composeRule.onNodeWithTag("find_query").performTextInput("score")
        waitFor("find results not shown") { hasText("3 results", substring = true) }
        composeRule.onNodeWithTag("find_replace_query").performClick()
        composeRule.onNodeWithTag("find_replace_query").performTextInput("points")
        composeRule.onNodeWithTag("find_replace_all").performClick()
        waitFor("replace all did not update editor") {
            UiProbe.current().editorContent == "let points = 0;\nlet points2 = points;\n"
        }
        assertTrue(UiProbe.current().dirty)
        assertEquals("replace all must not auto-save", originalDisk, File(p.dir, "src/main.rs").readText())
        composeRule.onNodeWithTag("find_scope_project").performClick()
        waitFor("project search count missing") { hasText("1 result in 1 file", substring = true) }
        composeRule.onNodeWithTag("find_result_0").performClick()
        waitFor("project result did not open extra.rs") { UiProbe.current().editorFile == "src/extra.rs" }
    }

    @Test
    fun tappingBuildDiagnosticOpensFileAtLineAndColumn() {
        val name = "editor_diag_${System.currentTimeMillis()}"
        val p = manager.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        manager.writeFile(p, "src/main.rs", "fn main() {}\n")
        manager.writeFile(p, "src/extra.rs", "hello\nworld\n")
        openProject(name)
        openOverflowItem("Open terminal")
        waitFor("terminal panel not shown") { nodeExists("terminal_panel") }
        val domain = (context.applicationContext as RustyApp).domain
        val runner = domain.uiRunner ?: error("ui runner missing")
        val field = runner.javaClass.getDeclaredField("_diagnostics").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(runner) as MutableStateFlow<List<Diagnostic>>).value = listOf(
            Diagnostic(level = "error", message = "mismatched types", file = "src/extra.rs", line = 2, column = 3),
        )
        waitFor("diagnostic chip not shown") { nodeExists("terminal_diagnostic_0") }
        composeRule.onNodeWithTag("terminal_diagnostic_0").performClick()
        waitFor("diagnostic did not open extra.rs") { UiProbe.current().editorFile == "src/extra.rs" }
        waitFor("diagnostic did not move cursor to line and column") { editorSelectionStart() == 8 }
    }
}
