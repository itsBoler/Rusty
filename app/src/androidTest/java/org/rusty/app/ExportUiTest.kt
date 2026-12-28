package org.rusty.app

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.export.ExportMeta
import org.rusty.app.export.StandaloneTerminalScreen
import org.rusty.app.ui.RustyTheme

@RunWith(AndroidJUnit4::class)
class ExportUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun exportGraphicsModeHasNoControlViewsAndBackCloses() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val result = GraphicsTestSupport.resultFile("export_mode_ui")
        GraphicsTestSupport.launch(GraphicsTestSupport.program("gfx_triangle"), result, exportMode = true)
        GraphicsTestSupport.awaitGfxStarted()
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        val deadline = System.currentTimeMillis() + 15_000
        var classes: List<String> = emptyList()
        var texts: List<String> = emptyList()
        while (System.currentTimeMillis() < deadline) {
            val root = runCatching { ui.rootInActiveWindow }.getOrNull()
            if (root != null && root.packageName == context.packageName) {
                val nodes = ArrayList<AccessibilityNodeInfo>()
                collectNodes(root, nodes)
                classes = nodes.mapNotNull { it.className?.toString() }
                texts = nodes.mapNotNull { it.text?.toString() }
                if (classes.any { it.endsWith("SurfaceView") }) break
            }
            Thread.sleep(200)
        }
        assertTrue("expected SurfaceView in export window, classes=$classes", classes.any { it.endsWith("SurfaceView") })
        assertFalse(
            "export window must not contain buttons or status text views: $classes",
            classes.any { it == "android.widget.Button" || it == "android.widget.TextView" },
        )
        assertTrue(
            "export window must not show status/controls: $texts",
            texts.none { it.contains("Stop") || it.contains("Restart") || it == "Running" || it == "Idle" },
        )
        ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        GraphicsTestSupport.awaitGfxGone(15_000)
    }

    @Test
    fun exportTerminalShowsOnlyOutputAndInput() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val exited = AtomicBoolean(false)
        val meta = ExportMeta("terminal", "Demo Project", "libhello.so")
        composeRule.setContent {
            RustyTheme {
                StandaloneTerminalScreen(context, meta) { exited.set(true) }
            }
        }
        composeRule.waitUntil(timeoutMillis = 15_000) { exited.get() }
        composeRule.onNodeWithTag("export_output").assertExists()
        composeRule.onNodeWithTag("export_input").assertExists()
        composeRule.onAllNodesWithText("Stop").assertCountEquals(0)
        composeRule.onAllNodesWithText("Restart").assertCountEquals(0)
        composeRule.onAllNodesWithText("Demo Project").assertCountEquals(0)
    }

    private fun collectNodes(node: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>) {
        out.add(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectNodes(child, out)
        }
    }
}
