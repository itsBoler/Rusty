package org.rusty.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.PowerManager
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.mcp.McpRuntime
import org.rusty.app.projects.ProjectManager

/**
 * On-screen pixel check for the visible graphics viewport: opens the real editor UI,
 * runs the bundled triangle through the :gfx service, and samples the actual composited
 * display. Fails if the viewport area is blank even when the status says Running.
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

    private fun isOrange(c: Int): Boolean {
        val r = Color.red(c)
        val g = Color.green(c)
        val b = Color.blue(c)
        return r >= 150 && g in 70..210 && b <= 130 && r - b >= 50
    }

    private fun countOrange(bmp: Bitmap, rect: Rect): Int {
        var n = 0
        var distinct = HashSet<Int>()
        for (y in rect.top.coerceAtLeast(0) until rect.bottom.coerceAtMost(bmp.height) step 2) {
            for (x in rect.left.coerceAtLeast(0) until rect.right.coerceAtMost(bmp.width) step 2) {
                val c = bmp.getPixel(x, y)
                distinct.add(c)
                if (isOrange(c)) n++
            }
        }
        return n
    }

    private fun findSurfaceView(v: View): SurfaceView? {
        if (v is SurfaceView) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) findSurfaceView(v.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun captureSurface(view: SurfaceView): Bitmap? {
        if (view.width <= 0 || view.height <= 0) return null
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        var ok = false
        runCatching {
            PixelCopy.request(view, bmp, { res ->
                ok = res == PixelCopy.SUCCESS
                latch.countDown()
            }, android.os.Handler(android.os.Looper.getMainLooper()))
        }.onFailure { latch.countDown() }
        latch.await(5, TimeUnit.SECONDS)
        return if (ok) bmp else null
    }

    @Test
    fun onScreenViewportShowsRenderedPixels() {
        val name = "gfx_pixel_${System.currentTimeMillis()}"
        val dummySdk = File(context.filesDir, "test-sdk").apply { mkdirs() }
        val p = manager.create(name, ProjectManager.Template.GraphicsTriangle, dummySdk)
        created += p.name
        val program = File(context.applicationInfo.nativeLibraryDir, "libgfx_triangle.so")
        assert(program.isFile) { "bundled graphics program missing: $program" }
        val runner = (context.applicationContext as RustyApp).domain.uiRunner
            ?: error("ui runner missing")
        runner.testBundledProgram = program

        waitFor("home not composed") { UiProbe.current().screen == "home" }
        waitFor("project not listed") { nodeExists("open_project_$name") }
        composeRule.onNodeWithTag("open_project_$name").performClick()
        waitFor("editor did not open") { UiProbe.current().editorProject == name }
        waitFor("viewport tag missing") { nodeExists("graphics_viewport") || nodeExists("run_button") }
        composeRule.onNodeWithTag("run_button").performClick()
        waitFor("viewport not composed") { nodeExists("graphics_viewport") }
        waitFor("status did not reach Running", 15_000) {
            runCatching {
                composeRule.onNodeWithTag("graphics_status")
                    .fetchSemanticsNode()
                true
            }.getOrDefault(false) || UiProbe.current().runStatus.startsWith("Running")
        }
        // Let wgpu publish frames, then sample the real display over several frames.
        var full: Bitmap? = null
        var surfaceBmp: Bitmap? = null
        var rect = Rect()
        var orange = 0
        var surfaceOrange = -1
        var diag = ""
        val end = System.currentTimeMillis() + 12_000
        while (System.currentTimeMillis() < end) {
            ensureResumed()
            val node = composeRule.onNodeWithTag("graphics_viewport").fetchSemanticsNode()
            val root = node.root ?: error("no semantics root")
            val content = composeRule.activity.window.decorView.findViewById<ViewGroup>(android.R.id.content)
            val loc = IntArray(2)
            content.getLocationOnScreen(loc)
            val b = node.boundsInRoot
            rect = Rect(
                (b.left + loc[0]).toInt(),
                (b.top + loc[1]).toInt(),
                (b.right + loc[0]).toInt(),
                (b.bottom + loc[1]).toInt(),
            )
            full = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            if (full != null && rect.width() > 0) {
                orange = countOrange(full, rect)
                if (orange > 100) break
            }
            val sv = findSurfaceView(composeRule.activity.window.decorView)
            if (sv != null && surfaceOrange < 0) {
                surfaceBmp = captureSurface(sv)
                if (surfaceBmp != null) surfaceOrange = countOrange(surfaceBmp, Rect(0, 0, surfaceBmp.width, surfaceBmp.height))
                diag = "surface size=${sv.width}x${sv.height} frame=${sv.holder.surfaceFrame} shown=${sv.isShown} alpha=${sv.alpha} format=${sv.holder.surface.let { runCatching { it.toString() }.getOrNull() }} pixelCopyOrange=$surfaceOrange"
            }
            Thread.sleep(300)
        }
        if (orange <= 100) {
            val sv = findSurfaceView(composeRule.activity.window.decorView)
            val surfaceInfo = sv?.let {
                "surface size=${it.width}x${it.height} frame=${it.holder.surfaceFrame} shown=${it.isShown} alpha=${it.alpha} z=${it.z} elevation=${it.elevation} pixelCopyOrange=$surfaceOrange"
            } ?: "no SurfaceView found"
            throw AssertionError(
                "on-screen viewport blank: orangePixels=$orange rect=$rect full=${full?.width}x${full?.height} $surfaceInfo $diag",
            )
        }
        assert(orange > 100)
    }
}
