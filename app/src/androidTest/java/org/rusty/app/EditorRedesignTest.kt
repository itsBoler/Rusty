package org.rusty.app

import android.content.Context
import android.os.PowerManager
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.mcp.McpRuntime
import org.rusty.app.projects.ProjectManager

/** Editor chrome behavior: tabs, keyboard accessory row, undo/redo, word wrap and output sheet. */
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
            automation.executeShellCommand(
                "pm grant org.rusty.app android.permission.POST_NOTIFICATIONS",
            ).close()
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
        }
    }

    private fun ensureResumed() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        runCatching { automation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close() }
        runCatching { automation.executeShellCommand("wm dismiss-keyguard").close() }
        if (!composeRule.activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            composeRule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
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
            composeRule.onNodeWithText(text, substring = substring, useUnmergedTree = true)
                .fetchSemanticsNode()
            true
        }.getOrDefault(false)

    private fun editorText(): String {
        val node = runCatching { composeRule.onNodeWithTag("editor_field").fetchSemanticsNode() }.getOrNull() ?: return ""
        return runCatching { node.config[SemanticsProperties.EditableText].text }.getOrDefault("")
    }

    @Test
    fun chromeTabsAccessoryUndoRedoWordWrapAndSheet() {
        val name = "editor_redesign_${System.currentTimeMillis()}"
        val p = manager.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        val original = "fn main() {\n    println!(\"EDITOR_CHROME\");\n}\n"
        manager.writeFile(p, "src/main.rs", original)
        waitFor("home not composed") { UiProbe.current().screen == "home" }
        waitFor("project not listed") { nodeExists("open_project_$name") }
        composeRule.onNodeWithTag("open_project_$name").performClick()
        waitFor("editor did not open") { UiProbe.current().editorProject == name }
        waitFor("editor viewport not composed") { nodeExists("editor_viewport") }

        assertTrue(nodeExists("back_button"))
        assertTrue(nodeExists("save_button"))
        assertTrue(nodeExists("run_button"))
        assertTrue(nodeExists("editor_overflow"))
        assertTrue(nodeExists("output_sheet_toggle"))
        assertTrue(nodeExists("file_tab_src/main.rs"))
        assertTrue(nodeExists("file_tab_Cargo.toml"))
        assertFalse("accessory row hidden while keyboard is closed", nodeExists("editor_accessory"))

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
        val afterSnippet = editorText()
        composeRule.onNodeWithTag("accessory_undo").performClick()
        waitFor("undo did not restore text") { editorText() == original }
        composeRule.onNodeWithTag("accessory_redo").performClick()
        waitFor("redo did not reapply edit") { editorText() == afterSnippet }

        composeRule.onNodeWithTag("editor_overflow").performClick()
        waitFor("overflow menu not shown") { hasText("Word wrap: Off") }
        composeRule.onNodeWithText("Word wrap: Off").performClick()
        composeRule.onNodeWithTag("editor_overflow").performClick()
        waitFor("word wrap toggle did not update") { hasText("Word wrap: On") }
        composeRule.onNodeWithText("Word wrap: On").performClick()

        composeRule.onNodeWithTag("output_sheet_toggle").performClick()
        waitFor("expanded output menu not shown") { nodeExists("output_menu") }
        assertTrue(nodeExists("output_sheet_toggle"))
        composeRule.onNodeWithTag("output_sheet_toggle").performClick()
        waitFor("output sheet did not collapse") { !nodeExists("output_menu") }
    }
}
