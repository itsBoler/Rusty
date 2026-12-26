package org.rusty.app

import android.content.Context
import android.graphics.Bitmap
import android.os.PowerManager
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.mcp.McpRuntime
import org.rusty.app.projects.ProjectManager

/**
 * Produces the new editor workspace screenshots from a real emulator render:
 * expanded terminal with a real PTY shell, typing with completions/keyboard, and the
 * explorer drawer with its context menu. Written to filesDir/screenshots and copied by CI.
 */
@RunWith(AndroidJUnit4::class)
class EditorScreenshotTest {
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
        wakeAndUnlock()
        @Suppress("DEPRECATION")
        wakeLock = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "Rusty:EditorScreenshotTest")
            .apply { acquire(15 * 60 * 1000L) }
    }

    @After
    fun tearDown() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        runCatching {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("settings put secure show_ime_with_hard_keyboard 0").close()
        }
        for (name in created.reversed()) {
            manager.list().firstOrNull { it.name == name }?.let { runCatching { manager.delete(it) } }
            (context.applicationContext as RustyApp).domain.terminalSessions.close(name)
            (context.applicationContext as RustyApp).domain.workspace.clear(name)
        }
    }

    private fun wakeAndUnlock() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        runCatching { automation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close() }
        runCatching { automation.executeShellCommand("wm dismiss-keyguard").close() }
        runCatching {
            automation.executeShellCommand("pm grant org.rusty.app android.permission.POST_NOTIFICATIONS").close()
        }
    }

    private fun ensureResumed() {
        wakeAndUnlock()
        if (!composeRule.activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            composeRule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        }
        runCatching { composeRule.waitForIdle() }
    }

    private fun waitFor(message: String, timeout: Long = 20_000, condition: () -> Boolean) {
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

    private fun openOverflowItem(label: String) {
        composeRule.onNodeWithTag("editor_overflow").performClick()
        waitFor("overflow item $label missing") { hasText(label) }
        composeRule.onNodeWithText(label).performClick()
    }

    private fun capture(name: String): File {
        runCatching { composeRule.waitForIdle() }
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            ?: error("screenshot failed: $name")
        val file = File(context.filesDir, "screenshots/$name")
        file.parentFile?.mkdirs()
        file.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
        assertTrue("screenshot was not written: $name", file.length() > 0)
        return file
    }

    @Test
    fun captureTerminalTypingAndExplorer() {
        val name = "editor_shot_${System.currentTimeMillis()}"
        val p = manager.create(name, ProjectManager.Template.TerminalHello)
        created += p.name
        manager.writeFile(
            p,
            "src/main.rs",
            """
            use std::io;

            fn greet(name: &str) -> String {
                format!("Hello, {}!", name)
            }

            fn main() {
                let names = ["Rusty", "Android"];
                for name in names {
                    println!("{}", greet(name));
                }
            }
            """.trimIndent() + "\n",
        )
        manager.writeFile(p, "src/util.rs", "pub fn helper() -> u32 { 42 }\n")
        waitFor("home not composed") { UiProbe.current().screen == "home" }
        waitFor("project not listed") { nodeExists("open_project_$name") }
        composeRule.onNodeWithTag("open_project_$name").performClick()
        waitFor("editor did not open") {
            UiProbe.current().editorProject == name && UiProbe.current().editorContent.contains("fn greet")
        }
        waitFor("editor viewport not composed") { nodeExists("editor_viewport") }
        waitFor("editor field not composed") { nodeExists("editor_field") }

        // 1) Expanded terminal with a real PTY shell command/output.
        openOverflowItem("Open terminal")
        waitFor("terminal panel not shown") { nodeExists("terminal_panel") }
        waitFor("terminal view not attached") { nodeExists("terminal_view") }
        lateinit var session: org.rusty.app.terminal.RustyTerminalSession
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            session = (context.applicationContext as RustyApp).domain.terminalSessions.getOrCreate(p)
        }
        waitFor("shell prompt did not appear", 15_000) {
            session.transcript().contains("$") || session.transcript().contains(name)
        }
        Thread.sleep(250)
        session.write("echo \"Hello, Rusty!\"\n")
        waitFor("PTY output did not appear", 15_000) { session.transcript().split("Hello, Rusty!").size >= 3 }
        Thread.sleep(400)
        capture("editor-terminal.png")

        // 2) Collapsed terminal + keyboard/completions/token accessory rows.
        openOverflowItem("Collapse terminal")
        waitFor("collapsed terminal bar not shown") { nodeExists("terminal_collapsed") }
        runCatching {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("settings put secure show_ime_with_hard_keyboard 1").close()
        }
        composeRule.onNodeWithTag("editor_field").performTouchInput { click(Offset(5f, 65f)) }
        waitFor("editor accessory not shown") { nodeExists("editor_accessory") }
        composeRule.activityRule.scenario.onActivity { activity ->
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            val target = activity.currentFocus ?: activity.window.decorView
            imm.showSoftInput(target, InputMethodManager.SHOW_FORCED)
        }
        composeRule.onNodeWithTag("editor_field").performTextInput("pri")
        waitFor("completion row did not appear") {
            runCatching { composeRule.onNodeWithTag("completion_println").fetchSemanticsNode(); true }.getOrDefault(false) ||
                runCatching { composeRule.onNodeWithTag("completion_println!").fetchSemanticsNode(); true }.getOrDefault(false)
        }
        Thread.sleep(900)
        runCatching { composeRule.waitForIdle() }
        capture("editor-typing.png")

        // 3) Explorer drawer with the long-press context menu.
        composeRule.activityRule.scenario.onActivity { activity ->
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
            activity.currentFocus?.clearFocus()
        }
        Thread.sleep(400)
        composeRule.onNodeWithTag("open_explorer").performClick()
        waitFor("explorer drawer not shown") { nodeExists("explorer_drawer") }
        waitFor("explorer file missing") { nodeExists("explorer_item_src/main.rs") }
        composeRule.onNodeWithTag("explorer_item_src/main.rs").performTouchInput { longClick() }
        waitFor("explorer context menu not shown") { hasText("Rename") && hasText("Duplicate") && hasText("Copy path") }
        Thread.sleep(300)
        runCatching { composeRule.waitForIdle() }
        capture("editor-explorer.png")
    }
}
