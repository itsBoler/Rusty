package org.rusty.app

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.projects.ProjectManager
import org.rusty.app.projects.StandardRunSession

/**
 * Verifies the standard `winit` viewport chrome: the `:gfxna` window is a floating
 * rectangle over the editor (not a bare fullscreen window), provides the header, resize
 * handles and three-dot menu, switches between floating and fullscreen without starting
 * a new process, and routes Stop through the active session.
 */
@RunWith(AndroidJUnit4::class)
class WinitStandardViewportTest {
    private lateinit var context: Context
    private var projectDir: File? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        StandardProcess.killAndAwaitGone(context, 5_000)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        runCatching { automation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close() }
        runCatching { automation.executeShellCommand("wm dismiss-keyguard").close() }
        runCatching { automation.executeShellCommand("settings put global hide_error_dialogs 1").close() }
        val windows = runCatching {
            val pfd = automation.executeShellCommand("dumpsys window windows")
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }
        }.getOrDefault("")
        if (windows.contains("Application Not Responding")) {
            runCatching { automation.executeShellCommand("am force-stop com.google.android.apps.nexuslauncher").close() }
            runCatching { automation.executeShellCommand("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS").close() }
            SystemClock.sleep(300)
        }
        @Suppress("DEPRECATION")
        wakeLock = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "Rusty:StdViewport")
            .apply { acquire(10 * 60 * 1000L) }
    }

    @After
    fun tearDown() {
        StandardProcess.killAndAwaitGone(context, 5_000)
        projectDir?.deleteRecursively()
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun fixture(name: String): File {
        val file = File(context.applicationInfo.nativeLibraryDir, "lib$name.so")
        assertTrue("bundled fixture missing: $file", file.isFile)
        return file
    }

    private fun project(name: String): ProjectManager.Project {
        val dir = File(context.filesDir, "validation/standard-viewport/$name").apply {
            deleteRecursively()
            mkdirs()
        }
        File(dir, "src").mkdirs()
        File(dir, "Cargo.toml").writeText("[package]\nname = \"$name\"\n")
        projectDir = dir
        return ProjectManager.Project(name, dir)
    }

    private fun readProbe(file: File): JSONObject? {
        if (!file.isFile) return null
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        if (text.isBlank()) return null
        return runCatching { JSONObject(text) }.getOrNull()
    }

    private suspend fun waitProbe(
        file: File,
        timeoutMs: Long = 15_000,
        condition: (JSONObject) -> Boolean,
    ): JSONObject {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last: JSONObject? = null
        while (System.currentTimeMillis() < deadline) {
            val probe = readProbe(file)
            if (probe != null) {
                last = probe
                if (condition(probe)) return probe
            }
            delay(100)
        }
        throw AssertionError("viewport probe condition not met; last=$last")
    }

    private fun tap(x: Int, y: Int) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat(), 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        val up = MotionEvent.obtain(downTime, downTime + 80, MotionEvent.ACTION_UP, x.toFloat(), y.toFloat(), 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        assertTrue("touch down injection failed at $x,$y", automation.injectInputEvent(down, true))
        SystemClock.sleep(80)
        assertTrue("touch up injection failed at $x,$y", automation.injectInputEvent(up, true))
        down.recycle()
        up.recycle()
        SystemClock.sleep(250)
    }

    private fun drag(fromX: Int, fromY: Int, toX: Int, toY: Int, steps: Int = 8) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, fromX.toFloat(), fromY.toFloat(), 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        assertTrue("drag down injection failed", automation.injectInputEvent(down, true))
        down.recycle()
        for (i in 1..steps) {
            val t = i.toFloat() / steps
            val x = fromX + (toX - fromX) * t
            val y = fromY + (toY - fromY) * t
            val move = MotionEvent.obtain(
                downTime,
                SystemClock.uptimeMillis(),
                MotionEvent.ACTION_MOVE,
                x,
                y,
                0,
            ).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            assertTrue("drag move injection failed", automation.injectInputEvent(move, true))
            move.recycle()
            SystemClock.sleep(25)
        }
        val up = MotionEvent.obtain(
            downTime,
            SystemClock.uptimeMillis(),
            MotionEvent.ACTION_UP,
            toX.toFloat(),
            toY.toFloat(),
            0,
        ).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        assertTrue("drag up injection failed", automation.injectInputEvent(up, true))
        up.recycle()
        SystemClock.sleep(350)
    }

    private fun rowCenter(probe: JSONObject, label: String): Pair<Int, Int> {
        val rows = probe.getJSONArray("menuRows")
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            if (row.getString("label").startsWith(label)) {
                return row.getInt("x") to row.getInt("y")
            }
        }
        throw AssertionError("menu row '$label' missing in $probe")
    }

    private fun openMenuAndTap(probeFile: File, label: String): JSONObject {
        val p = runBlocking {
            waitProbe(probeFile) {
                !it.optBoolean("menuOpen") && it.optJSONObject("button") != null && it.optBoolean("overlaysReady")
            }
        }
        val button = p.getJSONObject("button")
        tap(button.getInt("left") + button.getInt("width") / 2, button.getInt("top") + button.getInt("height") / 2)
        val menuProbe = runBlocking {
            waitProbe(probeFile, 5_000) { p ->
                p.optBoolean("menuOpen") &&
                    p.optJSONObject("menu")?.optBoolean("laidOut") == true
            }
        }
        val (x, y) = rowCenter(menuProbe, label)
        tap(x, y)
        return menuProbe
    }

    @Test
    fun standardRunHasFloatingFullscreenAndThreeDotMenuChrome() = runBlocking {
        val dm = context.resources.displayMetrics
        val geometry = StandardEditorGeometry(
            width = dm.widthPixels,
            height = dm.heightPixels,
            originX = 0,
            originY = 160,
            density = dm.density,
        )
        val project = project("std_viewport_chrome")
        val session = StandardRunSession(
            context,
            project,
            fixture("std_loop"),
            "",
            StandardViewportState(),
            geometry,
        )
        val probeFile = session.viewportProbeFile
        val callback = object : StandardRunRegistry.Callback {
            override fun stop() = session.stop()
            override fun restart() = session.restart()
        }
        StandardRunRegistry.register(callback)
        val job = async(Dispatchers.IO) { session.run() }
        try {
            val probe = waitProbe(probeFile, 20_000) { probe ->
                probe.optBoolean("attached") &&
                    probe.optBoolean("windowFocused") &&
                    probe.optBoolean("overlaysReady") &&
                    probe.optJSONObject("actualWindow")?.optInt("width", 0)!! > 0
            }
            delay(400)
            assertTrue("standard viewport header missing", probe.getBoolean("headerShown"))
            assertTrue("standard viewport controls button missing", probe.getBoolean("buttonShown"))
            assertEquals("standard viewport resize handles missing", 8, probe.getInt("handleCount"))
            assertTrue("standard viewport border missing", probe.getInt("borderCount") > 0)
            assertEquals("running", probe.getString("phase"))

            val initial = waitProbe(probeFile, 5_000) { p ->
                val actual = p.getJSONObject("actualWindow")
                val intended = p.getJSONObject("intendedWindow")
                val header = p.optJSONObject("header")
                p.optBoolean("overlaysReady") &&
                    kotlin.math.abs(actual.getInt("left") - intended.getInt("left")) <= 3 &&
                    kotlin.math.abs(actual.getInt("top") - intended.getInt("top")) <= 3 &&
                    kotlin.math.abs(actual.getInt("width") - intended.getInt("width")) <= 4 &&
                    kotlin.math.abs(actual.getInt("height") - intended.getInt("height")) <= 4 &&
                    header != null &&
                    kotlin.math.abs(header.getInt("left") - actual.getInt("left")) <= 2 &&
                    kotlin.math.abs(header.getInt("top") - actual.getInt("top")) <= 2
            }
            val actual0 = initial.getJSONObject("actualWindow")
            val intended0 = initial.getJSONObject("intendedWindow")
            assertTrue(
                "floating window must not be fullscreen: actual=$actual0 intended=$intended0",
                actual0.getInt("width") < dm.widthPixels || actual0.getInt("height") < dm.heightPixels,
            )

            // Drag the floating window by its header and resize from the bottom-right corner.
            val header = initial.getJSONObject("header")
            val headerY = header.getInt("top") + header.getInt("height") / 2
            val headerX = header.getInt("left") + (header.getInt("width") * 0.35f).roundToInt()
            drag(headerX, headerY, headerX - 90, headerY + 80)
            val moved = waitProbe(probeFile, 5_000) { p ->
                val intended = p.getJSONObject("intendedWindow")
                val actual = p.getJSONObject("actualWindow")
                (intended.getInt("left") != intended0.getInt("left") ||
                    intended.getInt("top") != intended0.getInt("top")) &&
                    kotlin.math.abs(actual.getInt("left") - intended.getInt("left")) <= 3 &&
                    kotlin.math.abs(actual.getInt("top") - intended.getInt("top")) <= 3
            }
            val movedRect = moved.getJSONObject("actualWindow")
            val cornerX = movedRect.getInt("left") + movedRect.getInt("width") - 8
            val cornerY = movedRect.getInt("top") + movedRect.getInt("height") - 8
            val beforeResize = moved.getJSONObject("viewportLocal")
            drag(cornerX, cornerY, cornerX - 70, cornerY - 60)
            val resized = waitProbe(probeFile, 5_000) { p ->
                val v = p.getJSONObject("viewportLocal")
                val actual = p.getJSONObject("actualWindow")
                val intended = p.getJSONObject("intendedWindow")
                (v.getInt("width") < beforeResize.getInt("width") ||
                    v.getInt("height") < beforeResize.getInt("height")) &&
                    kotlin.math.abs(actual.getInt("left") - intended.getInt("left")) <= 3 &&
                    kotlin.math.abs(actual.getInt("top") - intended.getInt("top")) <= 3 &&
                    kotlin.math.abs(actual.getInt("width") - intended.getInt("width")) <= 4 &&
                    kotlin.math.abs(actual.getInt("height") - intended.getInt("height")) <= 4
            }
            val resizedActual = resized.getJSONObject("actualWindow")
            val resizedIntended = resized.getJSONObject("intendedWindow")
            assertEquals(
                "resized frame drifted from the viewport",
                resizedIntended.getInt("width"),
                resizedActual.getInt("width"),
            )

            // Spot-check the three-dot menu exists and switches to fullscreen while alive.
            openMenuAndTap(probeFile, "Fullscreen")
            val fullscreen = waitProbe(probeFile, 8_000) { p ->
                p.getJSONObject("state").getString("mode") == "fullscreen" &&
                    !p.getBoolean("headerShown") &&
                    p.getInt("handleCount") == 0 &&
                    p.getInt("borderCount") == 0 &&
                    p.optBoolean("overlaysReady") &&
                    p.getJSONObject("actualWindow").getInt("width") >= dm.widthPixels - 4
            }
            delay(400)
            assertTrue("fullscreen still needs the three-dot button", fullscreen.getBoolean("buttonShown"))
            assertTrue(
                "fullscreen window should cover the display: ${fullscreen.getJSONObject("actualWindow")}",
                fullscreen.getJSONObject("actualWindow").getInt("width") >= dm.widthPixels - 4,
            )
            assertTrue("standard run should stay in the same process", StandardProcess.isAlive(context))

            openMenuAndTap(probeFile, "Floating window")
            waitProbe(probeFile, 8_000) { p ->
                val actual = p.getJSONObject("actualWindow")
                val intended = p.getJSONObject("intendedWindow")
                val header = p.optJSONObject("header")
                p.getJSONObject("state").getString("mode") == "floating" &&
                    p.getBoolean("headerShown") &&
                    p.getInt("handleCount") == 8 &&
                    p.optBoolean("overlaysReady") &&
                    header != null &&
                    kotlin.math.abs(actual.getInt("left") - intended.getInt("left")) <= 3 &&
                    kotlin.math.abs(actual.getInt("top") - intended.getInt("top")) <= 3 &&
                    kotlin.math.abs(header.getInt("left") - actual.getInt("left")) <= 2 &&
                    kotlin.math.abs(header.getInt("top") - actual.getInt("top")) <= 2 &&
                    kotlin.math.abs(actual.getInt("width") - intended.getInt("width")) <= 4 &&
                    kotlin.math.abs(actual.getInt("height") - intended.getInt("height")) <= 4
            }
            delay(400)
            assertTrue("returning to floating should not kill :gfxna", StandardProcess.isAlive(context))

            // FPS overlay toggles through the same menu.
            openMenuAndTap(probeFile, "FPS / frame time")
            waitProbe(probeFile, 5_000) { p ->
                p.getJSONObject("state").getBoolean("fpsOverlay") && p.getBoolean("fpsShown")
            }

            // Stop from the three-dot menu ends the session and kills the dedicated process.
            openMenuAndTap(probeFile, "Stop")
            val outcome = withTimeout(15_000) { job.await() }
            assertEquals("stopped by user", outcome)
            assertFalse("Stop from viewport menu must kill :gfxna", StandardProcess.isAlive(context))
        } finally {
            if (job.isActive) {
                session.stop()
                runCatching { withTimeout(5_000) { job.await() } }
            }
            StandardRunRegistry.clear(callback)
        }
    }

    @Test
    fun standardViewportHeaderMinimizeMaximizeAndCloseWork() = runBlocking {
        val dm = context.resources.displayMetrics
        val geometry = StandardEditorGeometry(
            width = dm.widthPixels,
            height = dm.heightPixels,
            originX = 0,
            originY = 160,
            density = dm.density,
        )
        val project = project("std_viewport_header")
        val session = StandardRunSession(
            context,
            project,
            fixture("std_loop"),
            "",
            StandardViewportState(),
            geometry,
        )
        val probeFile = session.viewportProbeFile
        val callback = object : StandardRunRegistry.Callback {
            override fun stop() = session.stop()
            override fun restart() = session.restart()
        }
        StandardRunRegistry.register(callback)
        val job = async(Dispatchers.IO) { session.run() }
        try {
            val probe = waitProbe(probeFile, 20_000) { p ->
                p.optBoolean("attached") &&
                    p.optBoolean("windowFocused") &&
                    p.optBoolean("overlaysReady") &&
                    p.optJSONObject("actualWindow")?.optInt("width", 0)!! > 0 &&
                    p.optJSONObject("header") != null
            }
            delay(400)
            fun headerButtons(p: JSONObject, indexFromRight: Int): Pair<Int, Int> {
                val header = p.getJSONObject("header")
                val density = p.getInt("headerHeight") / 46f
                val centerY = header.getInt("top") + header.getInt("height") / 2
                val closeRight = header.getInt("left") + header.getInt("width") - (14f * density).roundToInt()
                val centerX = closeRight - (34f * density * (indexFromRight - 1)).roundToInt() -
                    (17f * density).roundToInt() -
                    ((indexFromRight - 1) * 2f * density).roundToInt()
                return centerX to centerY
            }

            // Maximize via the second header button, then restore.
            val (maxX, maxY) = headerButtons(probe, 2)
            tap(maxX, maxY)
            val maximized = waitProbe(probeFile, 5_000) { p ->
                val header = p.optJSONObject("header")
                val v = p.getJSONObject("viewportLocal")
                p.getJSONObject("state").getBoolean("maximized") &&
                    p.getInt("handleCount") == 0 &&
                    p.optBoolean("overlaysReady") &&
                    header != null &&
                    header.getInt("width") == v.getInt("width") &&
                    header.getInt("height") == v.getInt("height").coerceAtMost(p.getInt("headerHeight"))
            }
            val vMax = maximized.getJSONObject("viewportLocal")
            assertEquals("maximized width", dm.widthPixels, vMax.getInt("width"))
            assertEquals("maximized height", dm.heightPixels, vMax.getInt("height"))
            val (max2X, max2Y) = headerButtons(maximized, 2)
            tap(max2X, max2Y)
            val restored = waitProbe(probeFile, 5_000) { p ->
                val header = p.optJSONObject("header")
                val v = p.getJSONObject("viewportLocal")
                !p.getJSONObject("state").getBoolean("maximized") &&
                    p.getInt("handleCount") == 8 &&
                    p.optBoolean("overlaysReady") &&
                    header != null &&
                    header.getInt("width") == v.getInt("width")
            }

            // Minimize via the first header button, then tap the header to restore.
            delay(300)
            val (minX, minY) = headerButtons(restored, 3)
            tap(minX, minY)
            val minimized = waitProbe(probeFile, 5_000) { p ->
                val v = p.getJSONObject("viewportLocal")
                p.getJSONObject("state").getBoolean("minimized") &&
                    p.getInt("handleCount") == 0 &&
                    p.optBoolean("overlaysReady") &&
                    v.getInt("height") == p.getInt("headerHeight")
            }
            val header = minimized.getJSONObject("header")
            tap(header.getInt("left") + header.getInt("width") / 2, header.getInt("top") + header.getInt("height") / 2)
            val restored2 = waitProbe(probeFile, 5_000) { p ->
                !p.getJSONObject("state").getBoolean("minimized") &&
                    p.getInt("handleCount") == 8 &&
                    p.optBoolean("overlaysReady")
            }

            // Close (third header button) stops the run just like the menu's Stop.
            delay(300)
            val (closeX, closeY) = headerButtons(restored2, 1)
            tap(closeX, closeY)
            val outcome = withTimeout(15_000) { job.await() }
            assertEquals("stopped by user", outcome)
            assertFalse("Close header button must kill :gfxna", StandardProcess.isAlive(context))
        } finally {
            if (job.isActive) {
                session.stop()
                runCatching { withTimeout(5_000) { job.await() } }
            }
            StandardRunRegistry.clear(callback)
        }
    }
}
