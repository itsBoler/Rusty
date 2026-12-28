package org.rusty.app

import android.content.ClipboardManager
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.view.WindowManager
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.termux.view.TerminalView
import androidx.compose.ui.text.TextRange
import com.termux.view.textselection.TextSelectionHandleView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.projects.ProjectManager
import org.rusty.app.terminal.RustyTerminalSession

/** Long-press selection, handle drag, streaming stability and copy in every log panel. */
@RunWith(AndroidJUnit4::class)
class TerminalSelectionTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var context: Context
    private lateinit var domain: RustyDomain
    private lateinit var manager: ProjectManager
    private val created = mutableListOf<String>()
    private var wakeLock: PowerManager.WakeLock? = null
    private val clipboardEvents = AtomicReference<String?>(null)
    private var clipboardListener: ClipboardManager.OnPrimaryClipChangedListener? = null

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        domain = (context.applicationContext as RustyApp).domain
        manager = domain.projects
        domain.aiLog.clearAll()
        clipboardEvents.set(null)
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val listener = ClipboardManager.OnPrimaryClipChangedListener {
                clipboardEvents.set(runCatching {
                    cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                }.getOrNull())
            }
            clipboardListener = listener
            cm?.addPrimaryClipChangedListener(listener)
        }
        UiProbe.clearBanner()
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        wakeAndUnlock()
        @Suppress("DEPRECATION")
        wakeLock = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "Rusty:SelectionTest")
            .apply { acquire(10 * 60 * 1000L) }
    }

    @After
    fun tearDown() {
        clipboardListener?.let { listener ->
            runCatching {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                    ?.removePrimaryClipChangedListener(listener)
            }
        }
        clipboardListener = null
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        domain.aiLog.clearAll()
        for (name in created.reversed()) {
            domain.terminalSessions.close(name)
            manager.list().firstOrNull { it.name == name }?.let { runCatching { manager.delete(it) } }
            domain.workspace.clear(name)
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
        if (!composeRule.activity.hasWindowFocus()) {
            // Give the activity window a moment to receive focus after launch/resume.
            val deadline = System.currentTimeMillis() + 3_000
            while (!composeRule.activity.hasWindowFocus() && System.currentTimeMillis() < deadline) {
                runCatching { composeRule.waitForIdle() }
                Thread.sleep(50)
            }
        }
        if (!composeRule.activity.hasWindowFocus() &&
            !composeRule.activity.isFinishing && !composeRule.activity.isDestroyed
        ) {
            // A hidden/foreign system dialog from early boot can retain input focus while
            // the activity looks resumed. Only send Back when another window owns focus,
            // so Back can never close our own activity.
            val focus = focusedWindowLine()
            if (focus.isNotEmpty() && !focus.contains("org.rusty.app/")) {
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                runCatching { automation.executeShellCommand("input keyevent KEYCODE_BACK").close() }
                Thread.sleep(150)
                wakeAndUnlock()
            }
        }
        if (!composeRule.activity.isDestroyed &&
            !composeRule.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        ) {
            composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        }
        runCatching { composeRule.waitForIdle() }
    }

    private fun focusedWindowLine(): String {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        return runCatching {
            val pfd = automation.executeShellCommand("dumpsys window windows")
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { reader ->
                reader.readLines().firstOrNull { it.contains("mCurrentFocus") }.orEmpty()
            }
        }.getOrDefault("")
    }

    private fun waitFor(message: String, timeoutMs: Long = 20_000, condition: () -> Boolean) {
        ensureResumed()
        val end = System.currentTimeMillis() + timeoutMs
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

    private fun openProjectWithTerminal(): Pair<String, RustyTerminalSession> {
        val name = "selection_${System.currentTimeMillis()}"
        val project = manager.create(name, ProjectManager.Template.TerminalHello)
        created += project.name
        waitFor("home not composed") { UiProbe.current().screen == "home" }
        waitFor("project not listed") { nodeExists("open_project_$name") }
        composeRule.onNodeWithTag("open_project_$name").performClick()
        waitFor("editor did not open") { UiProbe.current().editorProject == name }
        composeRule.onNodeWithTag("editor_overflow").performClick()
        waitFor("overflow menu missing Open terminal") {
            runCatching { composeRule.onNodeWithText("Open terminal").fetchSemanticsNode(); true }.getOrDefault(false)
        }
        composeRule.onNodeWithText("Open terminal").performClick()
        waitFor("terminal panel not shown") { nodeExists("terminal_panel") }
        waitFor("terminal view not attached") { nodeExists("terminal_view") }
        val session = domain.terminalSessions.getOrCreate(project)
        waitFor("terminal session not ready") { session.transcript().isNotEmpty() }
        return name to session
    }

    private fun findTerminalView(v: View): TerminalView? {
        if (v is TerminalView) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) findTerminalView(v.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun injectLongPress(x: Float, y: Float, holdMs: Long = 800) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        assertTrue("could not inject long-press down", automation.injectInputEvent(down, true))
        down.recycle()
        Thread.sleep(holdMs)
        val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        assertTrue("could not inject long-press up", automation.injectInputEvent(up, true))
        up.recycle()
        Thread.sleep(200)
    }

    private fun clipboardText(): String? {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        return cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
    }

    private fun findAiLogText(v: View): TextView? {
        if (v.tag == "ai_log_text" && v is TextView) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) findAiLogText(v.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun aiSelectionRange(): TextRange? {
        val tv = findAiLogText(composeRule.activity.window.decorView) ?: return null
        return TextRange(tv.selectionStart, tv.selectionEnd)
    }

    private fun selectionText(full: String, range: TextRange?): String {
        if (range == null || range.collapsed) return ""
        val start = minOf(range.start, range.end).coerceIn(0, full.length)
        val end = maxOf(range.start, range.end).coerceIn(0, full.length)
        return full.substring(start, end)
    }

    private fun field(obj: Any, name: String): Any? {
        val f = obj.javaClass.getDeclaredField(name)
        f.isAccessible = true
        return f.get(obj)
    }

    private fun handle(view: TerminalView, name: String): TextSelectionHandleView {
        val controller = field(view, "mTextSelectionCursorController")
        assertNotNull("selection controller missing", controller)
        return field(controller!!, name) as TextSelectionHandleView
    }

    private fun injectDrag(fromX: Float, fromY: Float, toX: Float, toY: Float) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, fromX, fromY, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        assertTrue(automation.injectInputEvent(down, true))
        down.recycle()
        val steps = 8
        for (i in 1..steps) {
            Thread.sleep(40)
            val t = i.toFloat() / steps
            val move = MotionEvent.obtain(
                downTime,
                SystemClock.uptimeMillis(),
                MotionEvent.ACTION_MOVE,
                fromX + (toX - fromX) * t,
                fromY + (toY - fromY) * t,
                0,
            ).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            assertTrue(automation.injectInputEvent(move, true))
            move.recycle()
        }
        val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, toX, toY, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        assertTrue(automation.injectInputEvent(up, true))
        up.recycle()
        Thread.sleep(200)
    }

    @Test
    fun terminalLongPressSelectsDragsCopiesAndSurvivesStreaming() {
        val (_, session) = openProjectWithTerminal()
        // Fill the terminal so the long-press point definitely lands on text.
        session.write("i=1; while [ \$i -le 40 ]; do echo \"SELECT_LINE_\$i\"; i=\$((i+1)); done\n")
        waitFor("terminal lines did not arrive") { session.transcript().contains("SELECT_LINE_40") }
        Thread.sleep(400)

        val tv = findTerminalView(composeRule.activity.window.decorView)
        assertNotNull("TerminalView not found", tv)
        val loc = IntArray(2)
        tv!!.getLocationOnScreen(loc)
        val x = loc[0] + 90f
        val y = loc[1] + tv.height * 0.5f
        injectLongPress(x, y)

        val selDeadline = System.currentTimeMillis() + 4_000
        while (System.currentTimeMillis() < selDeadline && !tv.isSelectingText()) {
            runCatching { composeRule.waitForIdle() }
            Thread.sleep(50)
        }
        if (!tv.isSelectingText()) {
            val directFocus = AtomicBoolean(false)
            InstrumentationRegistry.getInstrumentation().runOnMainSync { directFocus.set(tv.requestFocus()) }
            throw AssertionError(
                "long press did not start terminal selection " +
                    "(w=${tv.width} h=${tv.height} loc=${loc.toList()} focused=${tv.hasFocus()} " +
                    "directFocus=${directFocus.get()} focusable=${tv.isFocusable} " +
                    "focusableTouch=${tv.isFocusableInTouchMode} attached=${tv.isAttachedToWindow} " +
                    "shown=${tv.isShown} windowFocus=${composeRule.activity.hasWindowFocus()} x=$x y=$y)",
            )
        }
        val initial = tv.selectedText
        assertFalse("long press selected no terminal text", initial.isNullOrBlank())
        assertTrue("start handle not visible", handle(tv, "mStartHandle").isShowing())
        assertTrue("end handle not visible", handle(tv, "mEndHandle").isShowing())

        // Drag the end handle down a couple of rows: selected text must change and stay active.
        val endHandle = handle(tv, "mEndHandle")
        val hLoc = IntArray(2)
        endHandle.getLocationOnScreen(hLoc)
        injectDrag(
            hLoc[0] + endHandle.width * 0.5f,
            hLoc[1] + endHandle.height * 0.5f,
            hLoc[0] + endHandle.width * 0.5f,
            hLoc[1] + endHandle.height * 0.5f + tv.height * 0.25f,
        )
        waitFor("dragging selection handle did not change selection") {
            tv.isSelectingText() && tv.selectedText != initial
        }
        val dragged = tv.selectedText
        assertFalse("dragged selection is empty", dragged.isNullOrBlank())

        // Streaming output must not cancel the selection or hide the handles.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            session.appendOutput("\r\nSTREAMING_LOG_LINE\r\n")
        }
        waitFor("streamed output missing") { session.transcript().contains("STREAMING_LOG_LINE") }
        Thread.sleep(250)
        assertTrue("streaming cancelled terminal selection", tv.isSelectingText())
        assertTrue("end handle hidden after streaming", handle(tv, "mEndHandle").isShowing())
        val afterStream = tv.selectedText
        assertFalse("selection empty after streaming", afterStream.isNullOrBlank())

        composeRule.onNodeWithTag("terminal_copy").performClick()
        waitFor("clipboard did not receive terminal selection") { !clipboardText().isNullOrEmpty() }
        assertEquals("terminal copy must match selection", afterStream, clipboardText())
        InstrumentationRegistry.getInstrumentation().runOnMainSync { tv.stopTextSelectionMode() }
    }

    @Test
    fun aiLogLongPressSelectsDragsCopiesAndSurvivesStreaming() {
        val (name, _) = openProjectWithTerminal()
        runCatching {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.clearPrimaryClip()
        }
        val lines = (1..40).joinToString("\n") { "AI_LINE_$it" }
        domain.aiLog.append(name, "stdout", lines)
        composeRule.onNodeWithTag("terminal_tab_ai_log").performClick()
        waitFor("AI log not shown") { nodeExists("ai_log_view") }
        Thread.sleep(300)

        fun longPressAiText() {
            val node = composeRule.onNodeWithTag("ai_log_view").fetchSemanticsNode()
            val content = composeRule.activity.window.decorView.findViewById<ViewGroup>(android.R.id.content)
            val cLoc = IntArray(2)
            content.getLocationOnScreen(cLoc)
            val b = node.boundsInRoot
            val x = cLoc[0] + b.left + b.width * 0.15f
            val y = cLoc[1] + b.top + b.height * 0.5f
            injectLongPress(x, y)
            Thread.sleep(400)
        }

        longPressAiText()
        val full = domain.aiLog.textFor(name)
        waitFor("AI log long press did not select text") {
            val range = aiSelectionRange()
            range != null && !range.collapsed
        }
        val selected = selectionText(full, aiSelectionRange())
        assertTrue("AI log long press selected no text", selected.isNotBlank())
        assertTrue("AI log selection must be a word, not the whole log", selected.trim() != full.trim())

        // Copy while selection is active, then close selection by switching tabs so the
        // test can read the clipboard (Android denies clipboard reads to unfocused apps).
        composeRule.onNodeWithTag("terminal_copy").performClick()
        composeRule.onNodeWithTag("terminal_tab_terminal").performClick()
        waitFor("AI log copy did not write clipboard") { !clipboardText().isNullOrEmpty() }
        assertEquals("AI log copy must match selection", selected, clipboardText())

        // Re-enter AI log, select again, stream output, and confirm selection survives.
        composeRule.onNodeWithTag("terminal_tab_ai_log").performClick()
        waitFor("AI log not shown again") { nodeExists("ai_log_view") }
        Thread.sleep(250)
        longPressAiText()
        waitFor("AI log long press did not select text second time") {
            val range = aiSelectionRange()
            range != null && !range.collapsed
        }
        val beforeStream = selectionText(domain.aiLog.textFor(name), aiSelectionRange())
        domain.aiLog.append(name, "stdout", "AI_STREAM_LINE")
        Thread.sleep(400)
        val afterRange = aiSelectionRange()
        assertTrue("AI selection cleared by streaming", afterRange != null && !afterRange.collapsed)
        val afterStreamSelected = selectionText(domain.aiLog.textFor(name), afterRange)
        assertEquals("AI selection changed while streaming", beforeStream, afterStreamSelected)
        composeRule.onNodeWithTag("terminal_copy").performClick()
        composeRule.onNodeWithTag("terminal_tab_terminal").performClick()
        waitFor("AI log selection lost after streaming") {
            !clipboardText().isNullOrEmpty()
        }
        val afterStream = clipboardText().orEmpty()
        assertTrue("AI selection after streaming must remain a partial selection", afterStream.trim() != domain.aiLog.textFor(name).trim())
        assertEquals("AI streamed copy must match selection", afterStreamSelected, afterStream)
    }
}
