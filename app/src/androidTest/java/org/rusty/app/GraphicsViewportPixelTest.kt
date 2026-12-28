package org.rusty.app

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.InputDevice
import java.util.concurrent.CopyOnWriteArrayList
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.graphics.GraphicsHost
import org.rusty.app.graphics.GraphicsSessionClient
import org.rusty.app.mcp.McpRuntime
import org.rusty.app.projects.ProjectManager

/**
 * On-screen pixel and lifecycle checks for the visible graphics viewport.
 *
 * Captures the real composited display (uiAutomation.takeScreenshot) and requires the
 * orange triangle of the bundled gfx_triangle program to be visible inside the viewport.
 * A black viewport with a "Running" badge fails this test.
 */
@RunWith(AndroidJUnit4::class)
class GraphicsViewportPixelTest {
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
            .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "Rusty:GraphicsPixel")
            .apply { acquire(10 * 60 * 1000L) }
    }

    @After
    fun tearDown() {
        (context.applicationContext as RustyApp).domain.uiRunner?.testBundledProgram = null
        runCatching { composeRule.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED } }
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        for (name in created.reversed()) {
            manager.list().firstOrNull { it.name == name }?.let { runCatching { manager.delete(it) } }
            (context.applicationContext as RustyApp).domain.workspace.clear(name)
        }
    }

    private fun wakeAndUnlock() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        runCatching { automation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close() }
        runCatching { automation.executeShellCommand("wm dismiss-keyguard").close() }
        // Suppress Android's one-time "Viewing full screen" immersive confirmation,
        // which otherwise dims the app and overlays the screenshot after rotation.
        runCatching { automation.executeShellCommand("settings put secure immersive_mode_confirmations confirmed").close() }
        runCatching { automation.executeShellCommand("settings put global hide_error_dialogs 1").close() }
        runCatching {
            automation.executeShellCommand("pm grant org.rusty.app android.permission.POST_NOTIFICATIONS").close()
        }
    }

    private fun ensureResumed() {
        wakeAndUnlock()
        if (!composeRule.activity.hasWindowFocus()) {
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
            // the activity looks resumed. Only send Back when another window owns focus.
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

    private fun waitFor(message: String, timeout: Long = 20_000, condition: () -> Boolean) {
        ensureResumed()
        val end = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < end) {
            runCatching { composeRule.mainClock.advanceTimeByFrame() }
            runCatching { composeRule.waitForIdle() }
            if (condition()) return
            Thread.sleep(50)
        }
        val extra = buildString {
            append(" menu=").append(nodeExists("graphics_menu"))
            listOf("graphics_window_minimize", "graphics_window_maximize", "graphics_window_close", "graphics_window_header", "graphics_viewport")
                .forEach { tag ->
                    if (nodeExists(tag)) append(" ").append(tag).append("=").append(nodeBounds(tag))
                }
        }
        runCatching {
            InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { bmp ->
                val dir = File(context.filesDir, "screenshots").apply { mkdirs() }
                File(dir, "graphics-pixel-failure.png").outputStream().use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            }
        }
        throw AssertionError("$message; probe=${UiProbe.snapshotJson()}$extra")
    }

    private fun nodeExists(tag: String): Boolean =
        runCatching { composeRule.onNodeWithTag(tag).fetchSemanticsNode(); true }.getOrDefault(false)

    private fun nodeBounds(tag: String): Rect {
        val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
        val content = composeRule.activity.window.decorView.findViewById<ViewGroup>(android.R.id.content)
        val loc = IntArray(2)
        content.getLocationOnScreen(loc)
        val b = node.boundsInRoot
        return Rect(
            (b.left + loc[0]).toInt(),
            (b.top + loc[1]).toInt(),
            (b.right + loc[0]).toInt(),
            (b.bottom + loc[1]).toInt(),
        )
    }

    private fun isOrange(c: Int): Boolean {
        val r = Color.red(c)
        val g = Color.green(c)
        val b = Color.blue(c)
        return r >= 150 && g in 70..210 && b <= 130 && r - b >= 50
    }

    private fun countOrange(bmp: Bitmap, rect: Rect): Int {
        var n = 0
        for (y in rect.top.coerceAtLeast(0) until rect.bottom.coerceAtMost(bmp.height) step 2) {
            for (x in rect.left.coerceAtLeast(0) until rect.right.coerceAtMost(bmp.width) step 2) {
                if (isOrange(bmp.getPixel(x, y))) n++
            }
        }
        return n
    }

    private fun findTextureView(v: View): TextureView? {
        if (v is TextureView) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) findTextureView(v.getChildAt(i))?.let { return it }
        }
        return null
    }

    /** Captures the composited Activity window (on-screen app pixels, unaffected by unrelated system dialogs). */
    private fun captureWindow(): Bitmap? {
        val activity = composeRule.activity
        val decor = activity.window.decorView
        if (decor.width <= 0 || decor.height <= 0) return null
        val bmp = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        var ok = false
        runCatching {
            PixelCopy.request(activity.window, bmp, { res ->
                ok = res == PixelCopy.SUCCESS
                latch.countDown()
            }, Handler(Looper.getMainLooper()))
        }.onFailure { latch.countDown() }
        latch.await(5, TimeUnit.SECONDS)
        return if (ok) bmp else null
    }

    private fun textureRectInWindow(): Rect? {
        val tv = findTextureView(composeRule.activity.window.decorView) ?: return null
        if (!tv.isAvailable || tv.width <= 0 || tv.height <= 0) return null
        val loc = IntArray(2)
        tv.getLocationInWindow(loc)
        return Rect(loc[0], loc[1], loc[0] + tv.width, loc[1] + tv.height)
    }

    private fun awaitViewportPixels(message: String, timeoutMs: Long = 15_000): Int {
        ensureResumed()
        val end = System.currentTimeMillis() + timeoutMs
        var last = ""
        var lastShot: Bitmap? = null
        while (System.currentTimeMillis() < end) {
            runCatching { composeRule.waitForIdle() }
            if (nodeExists("graphics_viewport")) {
                val bounds = nodeBounds("graphics_viewport")
                val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                if (shot != null && bounds.width() > 0 && bounds.height() > 0) {
                    lastShot = shot
                    val orange = countOrange(shot, bounds)
                    val winShot = captureWindow()
                    val tvRect = textureRectInWindow()
                    val windowOrange = if (winShot != null && tvRect != null && tvRect.width() > 0) {
                        countOrange(winShot, tvRect)
                    } else {
                        -1
                    }
                    if (orange > 30 || windowOrange > 30) return maxOf(orange, windowOrange)
                    val tv = findTextureView(composeRule.activity.window.decorView)
                    val tvInfo = tv?.let {
                        val bmp = runCatching { it.bitmap }.getOrNull()
                        val tvOrange = bmp?.let { b -> countOrange(b, Rect(0, 0, b.width, b.height)) }
                        "texture=${it.width}x${it.height} available=${it.isAvailable} shown=${it.isShown} " +
                            "alpha=${it.alpha} bitmapOrange=$tvOrange raw=${it.surfaceTexture}"
                    } ?: "no TextureView"
                    val fullOrange = countOrange(shot, Rect(0, 0, shot.width, shot.height))
                    var nonBlack = 0
                    for (sy in 0 until shot.height step 20) {
                        for (sx in 0 until shot.width step 20) {
                            if (Color.red(shot.getPixel(sx, sy)) + Color.green(shot.getPixel(sx, sy)) +
                                Color.blue(shot.getPixel(sx, sy)) > 24
                            ) nonBlack++
                        }
                    }
                    val pm = context.getSystemService(PowerManager::class.java)
                    val km = context.getSystemService(android.app.KeyguardManager::class.java)
                    last = "orange=$orange windowOrange=$windowOrange tvRect=$tvRect full=${shot.width}x${shot.height} fullOrange=$fullOrange " +
                        "nonBlackSamples=$nonBlack interactive=${pm?.isInteractive} keyguard=${km?.isKeyguardLocked} " +
                        "bounds=$bounds $tvInfo phase=${UiProbe.current().graphicsPhase} " +
                        "mode=${UiProbe.current().graphicsMode} waiting=${UiProbe.current().graphicsWaiting} " +
                        "starts=${UiProbe.current().graphicsStarts}"
                }
            }
            Thread.sleep(250)
        }
        runCatching {
            lastShot?.let { bmp ->
                val dir = File(context.filesDir, "screenshots").apply { mkdirs() }
                File(dir, "graphics-pixel-failure.png").outputStream().use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            }
        }
        throw AssertionError("$message (on-screen viewport blank): $last")
    }

    private fun openGraphicsProjectAndRun(): String {
        val name = "gfx_pixel_${System.currentTimeMillis()}"
        val dummySdk = File(context.filesDir, "test-sdk").apply { mkdirs() }
        val p = manager.create(name, ProjectManager.Template.GraphicsTriangle, dummySdk)
        created += p.name
        val program = File(context.applicationInfo.nativeLibraryDir, "libgfx_triangle.so")
        assertTrue("bundled graphics program missing: $program", program.isFile)
        val runner = (context.applicationContext as RustyApp).domain.uiRunner
            ?: error("ui runner missing")
        runner.testBundledProgram = program

        waitFor("home not composed") { UiProbe.current().screen == "home" }
        waitFor("project not listed") { nodeExists("open_project_$name") }
        composeRule.onNodeWithTag("open_project_$name").performClick()
        waitFor("editor did not open") { UiProbe.current().editorProject == name }
        waitFor("run button missing") { nodeExists("run_button") }
        composeRule.onNodeWithTag("run_button").performClick()
        waitFor("graphics phase did not reach running", 20_000) { UiProbe.current().graphicsPhase == "running" }
        waitFor("first frame stats did not arrive", 15_000) {
            UiProbe.current().graphicsPhase == "running" && !UiProbe.current().graphicsWaiting
        }
        return name
    }

    @Test
    fun onScreenViewportShowsPixelsAndSurvivesWindowAndModeChanges() {
        openGraphicsProjectAndRun()
        val orange0 = awaitViewportPixels("floating viewport not visible")
        assertTrue("expected substantial triangle pixels, got $orange0", orange0 > 30)
        val starts0 = UiProbe.current().graphicsStarts
        assertEquals(1, starts0)
        assertTrue("editor must remain composed around floating window", nodeExists("editor_field"))

        // Drag the floating window.
        val before = nodeBounds("graphics_viewport")
        composeRule.onNodeWithTag("graphics_window_drag").performTouchInput {
            swipe(start = center, end = center + Offset(-140f, 90f), durationMillis = 400)
        }
        waitFor("floating window did not move") { nodeBounds("graphics_viewport") != before }
        awaitViewportPixels("floating window blank after drag")
        assertEquals("dragging must not restart the program", starts0, UiProbe.current().graphicsStarts)

        // Resize from bottom-right corner.
        val beforeResize = nodeBounds("graphics_viewport")
        composeRule.onNodeWithTag("graphics_resize_bottom_right").performTouchInput {
            swipe(start = center, end = center + Offset(100f, 80f), durationMillis = 400)
        }
        waitFor("floating window did not resize") {
            val b = nodeBounds("graphics_viewport")
            b.width() > beforeResize.width() || b.height() > beforeResize.height()
        }
        awaitViewportPixels("floating window blank after resize")
        assertEquals("resizing must not restart the program", starts0, UiProbe.current().graphicsStarts)

        // Switch to fullscreen via the three-dot menu.
        composeRule.onNodeWithTag("graphics_controls_button").performClick()
        waitFor("menu did not open") { nodeExists("graphics_mode_toggle") }
        composeRule.onNodeWithTag("graphics_mode_toggle").performClick()
        waitFor("fullscreen mode not selected") { UiProbe.current().graphicsMode == "fullscreen" }
        awaitViewportPixels("fullscreen viewport blank")
        assertEquals("switching mode must not restart the program", starts0, UiProbe.current().graphicsStarts)

        // Rotate while running in fullscreen.
        composeRule.activityRule.scenario.onActivity {
            it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            val b = nodeBounds("graphics_viewport")
            if (b.width() > b.height()) break
            Thread.sleep(150)
        }
        awaitViewportPixels("fullscreen viewport blank after rotation")
        assertEquals("rotation must not restart the program", starts0, UiProbe.current().graphicsStarts)
        composeRule.activityRule.scenario.onActivity {
            it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        val portraitDeadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < portraitDeadline) {
            val b = nodeBounds("graphics_viewport")
            if (b.height() > b.width()) break
            Thread.sleep(150)
        }
        Thread.sleep(800)
        awaitViewportPixels("viewport blank after rotating back")
        assertEquals("rotating back must not restart the program", starts0, UiProbe.current().graphicsStarts)

        // Back to floating mode via menu.
        composeRule.onNodeWithTag("graphics_controls_button").performClick()
        waitFor("menu did not open in fullscreen") { nodeExists("graphics_mode_toggle") }
        composeRule.onNodeWithTag("graphics_mode_toggle").performClick()
        waitFor("floating mode not restored") { UiProbe.current().graphicsMode == "floating" }
        waitFor("graphics menu did not close") { !nodeExists("graphics_menu") }
        awaitViewportPixels("viewport blank after returning to floating mode")
        assertEquals("returning to floating must not restart", starts0, UiProbe.current().graphicsStarts)

        // Minimize then restore.
        composeRule.onNodeWithTag("graphics_window_minimize").performClick()
        waitFor("window did not minimize") { UiProbe.current().graphicsMinimized }
        composeRule.onNodeWithTag("graphics_window_minimize").performClick()
        waitFor("window did not restore from minimize") { !UiProbe.current().graphicsMinimized }
        awaitViewportPixels("viewport blank after minimize/restore")
        assertEquals("minimize/restore must not restart", starts0, UiProbe.current().graphicsStarts)

        // Maximize then restore.
        composeRule.onNodeWithTag("graphics_window_maximize").performClick()
        waitFor("window did not maximize") { UiProbe.current().graphicsMaximized }
        awaitViewportPixels("viewport blank after maximize")
        composeRule.onNodeWithTag("graphics_window_maximize").performClick()
        waitFor("window did not restore from maximize") { !UiProbe.current().graphicsMaximized }
        awaitViewportPixels("viewport blank after restore maximize")
        assertEquals("maximize/restore must not restart", starts0, UiProbe.current().graphicsStarts)

        // Close removes viewport without killing the editor.
        composeRule.onNodeWithTag("graphics_window_close").performClick()
        waitFor("viewport did not close") { !UiProbe.current().graphicsVisible }
        assertTrue("editor must survive close", nodeExists("editor_field"))
    }

    private data class ObservedTouch(val kind: Int, val pointerId: Int, val x: Float, val y: Float)

    private fun sendTwoFingerTouch(bounds: Rect) {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        val x0 = bounds.left + bounds.width() * 0.35f
        val y0 = bounds.top + bounds.height() * 0.5f
        val x1 = bounds.left + bounds.width() * 0.65f
        val y1 = bounds.top + bounds.height() * 0.5f
        fun event(action: Int, points: List<Pair<Int, Pair<Float, Float>>>, downTime: Long): MotionEvent {
            val props = Array(points.size) { i ->
                MotionEvent.PointerProperties().apply {
                    id = points[i].first
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }
            val coords = Array(points.size) { i ->
                MotionEvent.PointerCoords().apply {
                    x = points[i].second.first
                    y = points[i].second.second
                    pressure = 1f
                    size = 1f
                }
            }
            return MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), action, points.size, props, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
        }
        val downTime = SystemClock.uptimeMillis()
        fun send(e: MotionEvent) {
            assertTrue("touch injection failed", ui.injectInputEvent(e, true))
            e.recycle()
            Thread.sleep(80)
        }
        send(event(MotionEvent.ACTION_DOWN, listOf(0 to (x0 to y0)), downTime))
        send(
            event(
                MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                listOf(0 to (x0 to y0), 1 to (x1 to y1)),
                downTime,
            ),
        )
        send(
            event(
                MotionEvent.ACTION_MOVE,
                listOf(0 to (x0 + 20f to y0 + 10f), 1 to (x1 - 20f to y1 + 10f)),
                downTime,
            ),
        )
        send(
            event(
                MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                listOf(0 to (x0 + 20f to y0 + 10f), 1 to (x1 - 20f to y1 + 10f)),
                downTime,
            ),
        )
        send(event(MotionEvent.ACTION_UP, listOf(0 to (x0 + 20f to y0 + 10f)), downTime))
    }

    @Test
    fun floatingViewportForwardsTwoFingerTouch() {
        openGraphicsProjectAndRun()
        val bounds = nodeBounds("graphics_viewport")
        val events = CopyOnWriteArrayList<ObservedTouch>()
        GraphicsSessionClient.testTouchObserver = { kind, id, x, y ->
            events += ObservedTouch(kind, id, x, y)
        }
        try {
            // Raw touch injection is dropped if the emulator has not focused the activity
            // window yet (observed after long suites); retry once after waking/refocusing.
            for (attempt in 0..1) {
                sendTwoFingerTouch(bounds)
                val deadline = System.currentTimeMillis() + 4_000
                while (System.currentTimeMillis() < deadline) {
                    val downs = events.filter { it.kind == GraphicsHost.EVENT_TOUCH_DOWN }
                    if (downs.map { it.pointerId }.distinct().size >= 2 &&
                        events.any { it.kind == GraphicsHost.EVENT_TOUCH_MOVE }
                    ) {
                        break
                    }
                    Thread.sleep(50)
                }
                if (events.any { it.kind == GraphicsHost.EVENT_TOUCH_DOWN }) break
                if (attempt == 0) {
                    events.clear()
                    ensureResumed()
                    Thread.sleep(500)
                }
            }
            val downs = events.filter { it.kind == GraphicsHost.EVENT_TOUCH_DOWN }
            val pointerIds = downs.map { it.pointerId }.distinct()
            assertTrue("two-finger DOWN must forward two distinct pointers: $events", pointerIds.size >= 2)
            assertTrue(
                "two-finger MOVE must forward both pointers: $events",
                events.filter { it.kind == GraphicsHost.EVENT_TOUCH_MOVE }.map { it.pointerId }.distinct().size >= 2,
            )
            assertTrue(
                "two-finger UP must forward both pointers: $events",
                events.filter { it.kind == GraphicsHost.EVENT_TOUCH_UP }.map { it.pointerId }.distinct().size >= 2,
            )
            assertTrue(
                "touch coordinates must be in surface pixels: $events",
                events.all { it.x >= 0f && it.y >= 0f && it.x <= bounds.width() + 1f && it.y <= bounds.height() + 1f },
            )
        } finally {
            GraphicsSessionClient.testTouchObserver = null
        }
    }

    @Test
    fun leavingRunningProjectResetsRunButtonForNextProject() {
        val nameA = openGraphicsProjectAndRun()
        val nameB = "gfx_switch_${System.currentTimeMillis()}"
        val projectB = manager.create(nameB, ProjectManager.Template.TerminalHello)
        created += projectB.name

        composeRule.onNodeWithTag("open_explorer").performClick()
        waitFor("explorer drawer not shown") { nodeExists("explorer_drawer") }
        composeRule.onNodeWithTag("all_projects_button").performClick()
        waitFor("did not return home") { UiProbe.current().screen == "home" }
        val runner = (context.applicationContext as RustyApp).domain.uiRunner
            ?: error("ui runner missing")
        waitFor("runner state did not clear after leaving $nameA") { runner.status.value == "Idle" }
        assertTrue("busy must be released after leaving $nameA", !(context.applicationContext as RustyApp).domain.busy.isBusy(nameA))

        waitFor("second project not listed") { nodeExists("open_project_$nameB") }
        composeRule.onNodeWithTag("open_project_$nameB").performClick()
        waitFor("second editor did not open") { UiProbe.current().editorProject == nameB }
        waitFor("run button missing in second project") { nodeExists("run_button") }
        composeRule.onNodeWithTag("run_button").assertContentDescriptionEquals("Run")
        assertEquals("Idle", runner.status.value)
    }

    @Test
    fun backgroundAndReturnRestoresVisiblePixels() {
        openGraphicsProjectAndRun()
        awaitViewportPixels("floating viewport not visible before background")
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        Thread.sleep(500)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ensureResumed()
        awaitViewportPixels("viewport blank after returning to Rusty", 20_000)
        composeRule.onNodeWithTag("graphics_window_close").performClick()
        waitFor("viewport did not close after background test") { !UiProbe.current().graphicsVisible }
    }
}
