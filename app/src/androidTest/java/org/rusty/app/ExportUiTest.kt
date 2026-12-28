package org.rusty.app

import android.view.ContextThemeWrapper
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
    fun exportGraphicsModeHasOnlySurfaceWhileEditorKeepsControls() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val themed = ContextThemeWrapper(context, android.R.style.Theme_Material)

        val exportSurface = SurfaceView(themed)
        val exported = GraphicsViewportViews.build(
            context = themed,
            surfaceView = exportSurface,
            exportMode = true,
            onStop = {},
            onRestart = {},
        )
        assertSame("export mode must show only the surface", exportSurface, exported.root)
        assertNull("export mode must not create a status view", exported.status)
        val exportViews = collectViews(exported.root)
        assertTrue(
            "export mode must not create buttons or status text views",
            exportViews.none { it is Button || it is TextView },
        )

        val normal = GraphicsViewportViews.build(
            context = themed,
            surfaceView = SurfaceView(themed),
            exportMode = false,
            onStop = {},
            onRestart = {},
        )
        val normalViews = collectViews(normal.root)
        val labels = normalViews.filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("editor viewport keeps status text: $labels", normal.status != null && "Idle" in labels)
        assertTrue("editor viewport keeps Stop: $labels", "Stop" in labels)
        assertTrue("editor viewport keeps Restart: $labels", "Restart" in labels)
        assertTrue("editor viewport keeps buttons", normalViews.any { it is Button })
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
        composeRule.onNodeWithTag("export_output").fetchSemanticsNode()
        composeRule.onNodeWithTag("export_input").fetchSemanticsNode()
        assertTrue(composeRule.onAllNodesWithText("Stop").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Restart").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("Demo Project").fetchSemanticsNodes().isEmpty())
    }

    private fun collectViews(view: View): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            out.add(v)
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(view)
        return out
    }
}
