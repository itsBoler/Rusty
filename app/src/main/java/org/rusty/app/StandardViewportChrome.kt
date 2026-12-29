package org.rusty.app

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import org.rusty.app.graphics.GfxDownloads
import org.rusty.app.ui.GraphicsViewportGeometry
import org.rusty.app.ui.ResizeEdge
import org.rusty.app.ui.ViewportOrientation
import org.rusty.app.ui.WindowRect

/**
 * Viewport chrome for a standard `winit` app running in the dedicated `:gfxna` process.
 *
 * `NativeActivity` owns the real window surface (and therefore real winit input). This
 * controller resizes that Activity window to the viewport's floating/fullscreen rectangle
 * and layers small `TYPE_APPLICATION_PANEL` windows above it for the header, resize
 * handles, three-dot button, menu, FPS overlay, notice and borders. The editor window
 * stays visible behind the floating rectangle, matching the SDK graphics viewport.
 */
internal class StandardViewportChrome(
    private val activity: Activity,
    initialState: StandardViewportState,
    initialGeometry: StandardEditorGeometry,
    private val stateFilePath: String,
    private val probeFilePath: String,
    private val projectName: String,
    private val onStop: () -> Unit,
    private val onRestart: () -> Unit,
) {
    private data class Panel(
        val view: View,
        val params: WindowManager.LayoutParams,
        val dialog: Dialog? = null,
    )

    private var state: StandardViewportState = initialState.normalized()
    private var geometry: StandardEditorGeometry = initialGeometry
    private var windowManager: WindowManager? = null
    private var attached = false
    private var destroyed = false
    private var windowFocused = false

    private var containerW = 1f
    private var containerH = 1f
    private var currentRect = WindowRect(0f, 0f, 1f, 1f)
    private var lastButtonContainerX = 0f
    private var lastButtonContainerY = 0f
    private var lastFitKey: String? = null
    private var lastFullscreenBars: Boolean? = null
    private var lastRequestedOrientation: Int? = null

    private var systemOffsetX = 0
    private var systemOffsetY = 0
    private var calibrationAttempts = 0

    private val handler = Handler(Looper.getMainLooper())
    private val panels = mutableListOf<Panel>()
    private val handles = LinkedHashMap<ResizeEdge, Panel>()
    private var borderPanels = listOf<Panel>()

    private var headerPanel: Panel? = null
    private var headerDragView: View? = null
    private var headerMinButton: TextView? = null
    private var headerMaxButton: TextView? = null
    private var headerTitle: TextView? = null

    private var buttonPanel: Panel? = null
    private var buttonView: TextView? = null
    private var buttonDragging = false

    private var fpsPanel: Panel? = null
    private var fpsView: TextView? = null
    private var fpsRunning = false
    private var fpsFrames = 0
    private var fpsWindowStart = 0L
    private var fpsLastVsync = 0L
    private val fpsIntervals = ArrayList<Float>()

    private var noticePanel: Panel? = null
    private var noticeView: TextView? = null
    private var noticeText: String? = null

    private var menuOpen = false
    private var scrimPanel: Panel? = null
    private var menuView: LinearLayout? = null
    private var menuRowRects = listOf<Pair<String, IntArray>>()

    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "rusty-standard-shot")
    }

    private val probeRefreshRunnable = object : Runnable {
        override fun run() {
            if (destroyed || !BuildConfig.DEBUG || probeFilePath.isEmpty()) return
            writeProbe()
            if (attached && !(overlaysLaidOut() && panelsSettled())) {
                handler.postDelayed(this, 150)
            }
        }
    }

    private val calibrateRunnable = object : Runnable {
        override fun run() {
            if (destroyed || state.mode == "fullscreen" || !attached) return
            val decor = activity.window.decorView
            if (!decor.isAttachedToWindow || decor.width <= 0 || decor.height <= 0) {
                if (calibrationAttempts < MAX_CALIBRATION_ATTEMPTS) {
                    handler.postDelayed(this, CALIBRATION_RETRY_MS)
                }
                return
            }
            if (calibrationAttempts >= MAX_CALIBRATION_ATTEMPTS) return
            val loc = IntArray(2)
            decor.getLocationOnScreen(loc)
            // The Activity window and the chrome panels both use the same screen-space
            // target. Only compensate for a stable WindowManager translation (never fold
            // the viewport's own left/top or the editor origin into an accumulated offset).
            val desiredX = geometry.originX + currentRect.left.roundToInt()
            val desiredY = geometry.originY + currentRect.top.roundToInt()
            val dx = desiredX - loc[0]
            val dy = desiredY - loc[1]
            if (abs(dx) <= 1 && abs(dy) <= 1) return
            calibrationAttempts++
            systemOffsetX += dx
            systemOffsetY += dy
            applyWindowAttributes()
            writeProbe()
            // Wait for WindowManager to settle the new frame, then verify instead of
            // trusting an immediate (possibly stale) getLocationOnScreen read.
            if (calibrationAttempts < MAX_CALIBRATION_ATTEMPTS) {
                handler.removeCallbacks(this)
                handler.postDelayed(this, CALIBRATION_RETRY_MS)
            }
        }
    }

    private val clearNoticeRunnable = Runnable {
        noticeText = null
        syncNoticePanel()
        updateOverlays()
        writeProbe()
    }

    private val menuTimeoutRunnable = Runnable { closeMenu() }

    private val buttonFadeRunnable = Runnable {
        if (!menuOpen && !buttonDragging) {
            buttonView?.animate()?.alpha(0.38f)?.setDuration(400)?.start()
        }
    }

    private val fpsFrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!fpsRunning || destroyed) return
            fpsFrames++
            if (fpsLastVsync != 0L) {
                val ms = (frameTimeNanos - fpsLastVsync) / 1_000_000f
                if (ms in 1f..250f) {
                    fpsIntervals.add(ms)
                    if (fpsIntervals.size > 60) fpsIntervals.removeAt(0)
                }
            }
            fpsLastVsync = frameTimeNanos
            val now = SystemClock.elapsedRealtime()
            if (fpsWindowStart == 0L) fpsWindowStart = now
            val elapsed = now - fpsWindowStart
            if (elapsed >= 500L) {
                val fps = fpsFrames * 1000f / elapsed.coerceAtLeast(1L)
                val avg = if (fpsIntervals.isEmpty()) 0f else fpsIntervals.average().toFloat()
                val sorted = fpsIntervals.sorted()
                val p90 = if (sorted.isEmpty()) 0f else sorted[(0.9f * (sorted.size - 1)).roundToInt()]
                fpsView?.text = String.format(
                    Locale.US,
                    "%.1f FPS · frame %.2f ms · p90 %.2f ms",
                    fps,
                    avg,
                    p90,
                )
                fpsFrames = 0
                fpsWindowStart = now
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun density(): Float = activity.resources.displayMetrics.density.coerceAtLeast(1f)
    private fun dp(value: Float): Float = value * density()
    private fun dpI(value: Float): Int = dp(value).roundToInt().coerceAtLeast(1)
    private fun headerPx(): Float = dp(46f)
    private fun minW(): Float = dp(190f)
    private fun minH(): Float = dp(140f)

    fun applyInitialLayout() {
        if (destroyed) return
        windowManager = activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        layout(fit = true, persist = false, orientationPolicy = true, forceBars = true)
        writeState()
    }

    fun attachIfReady() {
        if (destroyed || attached) return
        val decor = activity.window.decorView
        val token = decor.windowToken ?: return
        if (token.toString().isEmpty()) return
        windowManager = (activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
        attached = true
        layout(fit = false, persist = false, orientationPolicy = false, forceBars = true)
        writeProbe()
    }

    fun updateGeometry(newGeometry: StandardEditorGeometry) {
        if (destroyed) return
        val changed = newGeometry != geometry
        if (!changed) return
        val sizeChanged = newGeometry.width != geometry.width || newGeometry.height != geometry.height
        geometry = newGeometry
        if (state.mode != "fullscreen") {
            layout(fit = sizeChanged, persist = false, orientationPolicy = false, forceBars = false)
        } else {
            writeProbe()
        }
    }

    fun onWindowFocusChanged(hasFocus: Boolean) {
        if (destroyed) return
        windowFocused = hasFocus
        attachIfReady()
        if (state.mode == "fullscreen") {
            applySystemBars(force = true)
        }
        writeProbe()
    }

    fun onConfigurationChanged() {
        if (destroyed) return
        layout(fit = true, persist = true, orientationPolicy = false, forceBars = true)
    }

    fun dispose() {
        if (destroyed) return
        destroyed = true
        handler.removeCallbacks(probeRefreshRunnable)
        handler.removeCallbacksAndMessages(null)
        stopFpsCallbacks()
        attached = false
        panels.toList().forEach { panel ->
            runCatching { windowManager?.removeViewImmediate(panel.view) }
        }
        panels.clear()
        handles.clear()
        borderPanels = emptyList()
        headerPanel = null
        headerDragView = null
        headerMinButton = null
        headerMaxButton = null
        headerTitle = null
        buttonPanel = null
        buttonView = null
        fpsPanel = null
        fpsView = null
        noticePanel = null
        noticeView = null
        scrimPanel = null
        menuView = null
        ioExecutor.shutdownNow()
    }

    private fun displaySize(): Pair<Int, Int> {
        val wm = activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
    }

    private fun updateMetrics() {
        val (displayW, displayH) = displaySize()
        if (state.mode == "fullscreen") {
            containerW = displayW.toFloat().coerceAtLeast(1f)
            containerH = displayH.toFloat().coerceAtLeast(1f)
        } else {
            val w = if (geometry.width > 0) geometry.width else displayW
            val h = if (geometry.height > 0) geometry.height else displayH
            containerW = w.toFloat().coerceAtLeast(1f)
            containerH = h.toFloat().coerceAtLeast(1f)
        }
    }

    private fun fitNormIfNeeded(force: Boolean) {
        val key = "${state.orientation.storageValue}:${containerW.roundToInt()}x${containerH.roundToInt()}"
        if (!force && key == lastFitKey) return
        lastFitKey = key
        val fitted = GraphicsViewportGeometry.fitWindowNorm(
            state.norm,
            state.orientation,
            containerW,
            containerH,
            minW(),
            minH(),
        )
        state = state.copy(norm = fitted)
    }

    private fun computeRect(): WindowRect {
        return when {
            state.mode == "fullscreen" || state.maximized ->
                WindowRect(0f, 0f, containerW, containerH)
            state.minimized -> {
                val base = GraphicsViewportGeometry.toPixels(
                    state.norm, containerW, containerH, minW(), minH(),
                )
                val h = headerPx().coerceAtMost(containerH)
                val w = base.width.coerceIn(minW().coerceAtMost(containerW), containerW)
                val left = base.left.coerceIn(0f, (containerW - w).coerceAtLeast(0f))
                val top = base.top.coerceIn(0f, (containerH - h).coerceAtLeast(0f))
                WindowRect(left, top, w, h)
            }
            else -> GraphicsViewportGeometry.toPixels(
                state.norm, containerW, containerH, minW(), minH(),
            )
        }
    }

    private fun layout(
        fit: Boolean,
        persist: Boolean,
        orientationPolicy: Boolean,
        forceBars: Boolean = false,
    ) {
        if (destroyed) return
        updateMetrics()
        if (fit) fitNormIfNeeded(force = true)
        if (orientationPolicy) applyOrientationPolicy()
        applySystemBars(forceBars)
        currentRect = computeRect()
        applyWindowAttributes()
        updateOverlays()
        scheduleCalibrate()
        if (persist) writeState()
        writeProbe()
    }

    private fun layoutLiveRect(rect: WindowRect) {
        if (destroyed) return
        currentRect = rect
        applyWindowAttributes()
        updateOverlays()
        writeProbe()
    }

    private fun applyOrientationPolicy() {
        val desired = if (state.mode == "fullscreen") {
            when (state.orientation) {
                ViewportOrientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                ViewportOrientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        if (desired != lastRequestedOrientation) {
            lastRequestedOrientation = desired
            runCatching { activity.requestedOrientation = desired }
        }
    }

    private fun applySystemBars(force: Boolean) {
        val fullscreen = state.mode == "fullscreen"
        if (!force && lastFullscreenBars == fullscreen) return
        lastFullscreenBars = fullscreen
        val window = activity.window
        if (fullscreen) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            WindowCompat.setDecorFitsSystemWindows(window, true)
            runCatching {
                WindowInsetsControllerCompat(window, window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    private fun applyWindowAttributes() {
        val window = activity.window
        val lp = window.attributes
        if (state.mode == "fullscreen") {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT
            lp.gravity = Gravity.TOP or Gravity.START
            lp.x = 0
            lp.y = 0
            lp.alpha = 1f
            lp.flags = (lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) and
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        } else {
            val w = currentRect.width.roundToInt().coerceAtLeast(1)
            val h = currentRect.height.roundToInt().coerceAtLeast(1)
            lp.width = w
            lp.height = h
            lp.gravity = Gravity.TOP or Gravity.START
            lp.x = geometry.originX + currentRect.left.roundToInt() + systemOffsetX
            lp.y = geometry.originY + currentRect.top.roundToInt() + systemOffsetY
            lp.alpha = 1f
            lp.flags = (lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) and
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            }
        }
        window.setAttributes(lp)
        if (state.mode == "fullscreen") {
            calibrationAttempts = 0
            handler.removeCallbacks(calibrateRunnable)
        }
    }

    private fun scheduleCalibrate() {
        if (!attached || state.mode == "fullscreen" || destroyed) return
        calibrationAttempts = 0
        handler.removeCallbacks(calibrateRunnable)
        // Give WindowManager a frame to apply the new attributes before measuring.
        handler.postDelayed(calibrateRunnable, CALIBRATION_RETRY_MS)
    }

    private fun overlaysLaidOut(): Boolean {
        val chromeHidden = menuOpen
        val headerOk = state.mode == "fullscreen" || chromeHidden ||
            (headerPanel?.view?.isLaidOut == true && (headerPanel?.view?.width ?: 0) > 0)
        val handlesOk = state.mode == "fullscreen" || state.maximized || state.minimized || chromeHidden ||
            (handles.size == 8 && handles.values.all { it.view.isLaidOut && it.view.width > 0 })
        val buttonOk = buttonPanel?.view?.isLaidOut == true && (buttonPanel?.view?.width ?: 0) > 0
        return headerOk && handlesOk && buttonOk
    }

    private fun panelsSettled(): Boolean {
        val keyPanels = listOfNotNull(
            headerPanel, buttonPanel, fpsPanel, noticePanel, scrimPanel,
        )
        for (panel in keyPanels) {
            if (!panel.view.isLaidOut || panel.view.width <= 0 || panel.view.height <= 0) return false
            val loc = IntArray(2)
            panel.view.getLocationOnScreen(loc)
            if (abs(loc[0] - panel.params.x) > 2 || abs(loc[1] - panel.params.y) > 2) return false
        }
        val menu = menuView
        if (menuOpen && menu != null) {
            if (!menu.isLaidOut || menu.width <= 0 || menu.height <= 0) return false
            val panelLoc = IntArray(2)
            scrimPanel?.view?.getLocationOnScreen(panelLoc)
            val menuLoc = IntArray(2)
            menu.getLocationOnScreen(menuLoc)
            val lp = menu.layoutParams as? FrameLayout.LayoutParams ?: return false
            if (abs(menuLoc[0] - (panelLoc[0] + lp.leftMargin)) > 2) return false
            if (abs(menuLoc[1] - (panelLoc[1] + lp.topMargin)) > 2) return false
        }
        return true
    }

    private fun scheduleProbeRefresh() {
        if (!BuildConfig.DEBUG || probeFilePath.isEmpty() || destroyed) return
        handler.removeCallbacks(probeRefreshRunnable)
        handler.postDelayed(probeRefreshRunnable, 150)
    }

    private fun updateOverlays() {
        if (!attached || destroyed) return
        val fullscreen = state.mode == "fullscreen"
        val chrome = !menuOpen
        ensureBorders(!fullscreen && chrome)
        ensureHeader(!fullscreen && chrome)
        ensureHandles(!fullscreen && !state.maximized && !state.minimized && chrome)
        ensureButton()
        positionBorders()
        positionHeader()
        positionHandles()
        positionButton()
        syncFpsPanel()
        syncNoticePanel()
        syncMenuPanel()
        scheduleProbeRefresh()
    }

    private fun panelParams(
        width: Int,
        height: Int,
        x: Int,
        y: Int,
        touchable: Boolean,
    ): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            token = activity.window.decorView.windowToken
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
    }

    private fun addPanel(view: View, params: WindowManager.LayoutParams): Panel {
        val wm = windowManager ?: (activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
        wm.addView(view, params)
        view.post { writeProbe() }
        return Panel(view, params).also { panels.add(it) }
    }

    private fun dialogParams(
        width: Int,
        height: Int,
        x: Int,
        y: Int,
        touchable: Boolean,
    ): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
    }

    private fun addDialogPanel(content: View, params: WindowManager.LayoutParams): Panel {
        val dialog = Dialog(activity, R.style.Theme_Rusty_OverlayDialog)
        val win = dialog.window
            ?: return addPanel(content, panelParams(params.width, params.height, params.x, params.y, true))
        win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        win.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        )
        runCatching { WindowCompat.setDecorFitsSystemWindows(win, false) }
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setContentView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        runCatching { win.setAttributes(params) }
        dialog.show()
        runCatching { win.setAttributes(params) }
        runCatching { win.windowManager.updateViewLayout(win.decorView, params) }
        content.post { writeProbe() }
        return Panel(content, params, dialog).also { panels.add(it) }
    }

    private fun removePanel(panel: Panel?) {
        if (panel == null) return
        panels.remove(panel)
        handles.values.remove(panel)
        if (panel.dialog != null) {
            runCatching { panel.dialog.dismiss() }
        } else {
            runCatching { windowManager?.removeViewImmediate(panel.view) }
        }
    }

    private fun updatePanel(panel: Panel, x: Int, y: Int, width: Int, height: Int) {
        val p = panel.params
        if (p.x == x && p.y == y && p.width == width && p.height == height) return
        p.x = x
        p.y = y
        p.width = width
        p.height = height
        val dialog = panel.dialog
        if (dialog != null) {
            val win = dialog.window
            if (win != null) {
                runCatching { win.setAttributes(p) }
                runCatching { win.windowManager.updateViewLayout(win.decorView, p) }
            }
        } else {
            val wm = windowManager
            if (wm != null) {
                try {
                    wm.updateViewLayout(panel.view, p)
                } catch (t: Throwable) {
                    Log.w(TAG, "updateViewLayout failed for panel; retrying after attach", t)
                    panel.view.post {
                        if (!destroyed) runCatching { windowManager?.updateViewLayout(panel.view, panel.params) }
                    }
                }
            }
        }
        panel.view.post { writeProbe() }
        scheduleProbeRefresh()
    }

    private fun parentOrigin(): Pair<Int, Int> {
        return if (state.mode == "fullscreen") {
            0 to 0
        } else {
            (geometry.originX + currentRect.left.roundToInt()) to
                (geometry.originY + currentRect.top.roundToInt())
        }
    }

    private fun containerOrigin(): Pair<Int, Int> {
        return if (state.mode == "fullscreen") 0 to 0 else geometry.originX to geometry.originY
    }

    private fun ensureHeader(show: Boolean) {
        if (!show) {
            removePanel(headerPanel)
            headerPanel = null
            headerDragView = null
            headerMinButton = null
            headerMaxButton = null
            headerTitle = null
            return
        }
        if (headerPanel != null) return
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#E611151B"))
            setPadding(dpI(24f), 0, dpI(14f), 0)
        }
        val drag = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            isClickable = true
            setOnClickListener { }
        }
        val dot = TextView(activity).apply {
            text = "●"
            textSize = 11f
            setTextColor(MINT)
            setPadding(0, 0, dpI(6f), 0)
        }
        val title = TextView(activity).apply {
            text = "Graphics · Running"
            textSize = 12f
            setTextColor(TEXT)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        drag.addView(dot)
        drag.addView(
            title,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        installHeaderDrag(drag)
        row.addView(drag)

        val minBtn = headerButton("–", "Minimize graphics window") {
            if (state.minimized) {
                setState(state.copy(minimized = false), persist = true)
            } else {
                setState(state.copy(minimized = true, maximized = false), persist = true)
            }
        }
        val maxBtn = headerButton("□", "Maximize graphics window") {
            if (state.minimized) {
                setState(state.copy(minimized = false, maximized = true), persist = true)
            } else {
                setState(state.copy(maximized = !state.maximized), persist = true)
            }
        }
        val closeBtn = headerButton("✕", "Close graphics window") {
            closeMenu()
            onStop()
        }
        row.addView(minBtn)
        row.addView(maxBtn)
        row.addView(closeBtn)

        val (parentX, parentY) = parentOrigin()
        val params = panelParams(
            currentRect.width.roundToInt().coerceAtLeast(1),
            headerPx().roundToInt().coerceAtLeast(1),
            parentX,
            parentY,
            touchable = true,
        )
        val panel = addPanel(row, params)
        headerPanel = panel
        headerDragView = drag
        headerMinButton = minBtn
        headerMaxButton = maxBtn
        headerTitle = title
        updateHeaderContent()
    }

    private fun installHeaderDrag(view: View) {
        val slop = ViewConfiguration.get(activity).scaledTouchSlop
        var startRect: WindowRect? = null
        var downRawX = 0f
        var downRawY = 0f
        var moved = false
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRect = currentRect
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val start = startRect ?: return@setOnTouchListener true
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) moved = true
                    if (moved && state.mode != "fullscreen" && !state.maximized) {
                        val movedRect = if (state.minimized) {
                            GraphicsViewportGeometry.move(
                                start, dx, dy, containerW, containerH, dp(120f), headerPx(),
                            )
                        } else {
                            GraphicsViewportGeometry.move(
                                start, dx, dy, containerW, containerH, minW(), minH(),
                            )
                        }
                        layoutLiveRect(movedRect)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val start = startRect
                    startRect = null
                    if (start != null) {
                        if (!moved && state.minimized) {
                            setState(state.copy(minimized = false), persist = true)
                        } else if (moved && state.mode != "fullscreen" && !state.maximized) {
                            val snapped = GraphicsViewportGeometry.snapWindow(
                                currentRect, containerW, containerH, dp(18f),
                            )
                            val updatedNorm = if (state.minimized) {
                                state.norm.copy(
                                    x = (snapped.left / containerW).coerceIn(0f, 1f),
                                    y = (snapped.top / containerH).coerceIn(0f, 1f),
                                )
                            } else {
                                GraphicsViewportGeometry.toNorm(snapped, containerW, containerH)
                            }
                            state = state.copy(norm = updatedNorm)
                            layoutLiveRect(snapped)
                            writeState()
                            writeProbe()
                        }
                    }
                    v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    startRect = null
                    layout(fit = false, persist = false, orientationPolicy = false)
                    true
                }
                else -> true
            }
        }
    }

    private fun headerButton(glyph: String, description: String, onClick: () -> Unit): TextView =
        TextView(activity).apply {
            text = glyph
            textSize = 15f
            setTextColor(TEXT)
            gravity = Gravity.CENTER
            contentDescription = description
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(dpI(34f), dpI(34f)).apply {
                marginStart = dpI(2f)
            }
            setOnClickListener { onClick() }
        }

    private fun updateHeaderContent() {
        headerMinButton?.text = if (state.minimized) "▢" else "–"
        headerMinButton?.contentDescription =
            if (state.minimized) "Restore graphics window" else "Minimize graphics window"
        headerMaxButton?.text = if (state.maximized) "❐" else "□"
        headerMaxButton?.contentDescription = when {
            state.minimized -> "Maximize graphics window"
            state.maximized -> "Restore graphics window"
            else -> "Maximize graphics window"
        }
        headerTitle?.text = "Graphics · Running"
    }

    private fun positionHeader() {
        val panel = headerPanel ?: return
        val width = currentRect.width.roundToInt().coerceAtLeast(1)
        val height = headerPx().roundToInt().coerceAtLeast(1)
        val (parentX, parentY) = parentOrigin()
        updatePanel(panel, parentX, parentY, width, height)
        updateHeaderContent()
    }

    private fun ensureBorders(show: Boolean) {
        if (!show) {
            borderPanels.forEach { removePanel(it) }
            borderPanels = emptyList()
            return
        }
        if (borderPanels.isNotEmpty()) return
        val borderColor = Color.argb(140, 229, 138, 94)
        val thickness = dpI(1.5f).coerceAtLeast(1)
        val w = currentRect.width.roundToInt().coerceAtLeast(1)
        val h = currentRect.height.roundToInt().coerceAtLeast(1)
        val (parentX, parentY) = parentOrigin()
        val rects = listOf(
            intArrayOf(parentX, parentY, thickness, h),
            intArrayOf(parentX + (w - thickness).coerceAtLeast(0), parentY, thickness, h),
            intArrayOf(parentX, parentY, w, thickness),
            intArrayOf(parentX, parentY + (h - thickness).coerceAtLeast(0), w, thickness),
        )
        val created = rects.map { r ->
            val view = View(activity).apply { setBackgroundColor(borderColor) }
            addPanel(view, panelParams(r[2], r[3], r[0], r[1], touchable = false))
        }
        borderPanels = created
    }

    private fun positionBorders() {
        if (borderPanels.isEmpty()) return
        val thickness = dpI(1.5f).coerceAtLeast(1)
        val w = currentRect.width.roundToInt().coerceAtLeast(1)
        val h = currentRect.height.roundToInt().coerceAtLeast(1)
        val left = borderPanels[0]
        val right = borderPanels[1]
        val top = borderPanels[2]
        val bottom = borderPanels[3]
        val (parentX, parentY) = parentOrigin()
        updatePanel(left, parentX, parentY, thickness, h)
        updatePanel(right, parentX + (w - thickness).coerceAtLeast(0), parentY, thickness, h)
        updatePanel(top, parentX, parentY, w, thickness)
        updatePanel(bottom, parentX, parentY + (h - thickness).coerceAtLeast(0), w, thickness)
    }

    private fun ensureHandles(show: Boolean) {
        if (!show) {
            handles.values.toList().forEach { removePanel(it) }
            handles.clear()
            return
        }
        if (handles.isNotEmpty()) return
        val edges = listOf(
            ResizeEdge.LEFT, ResizeEdge.RIGHT, ResizeEdge.TOP, ResizeEdge.BOTTOM,
            ResizeEdge.TOP_LEFT, ResizeEdge.TOP_RIGHT, ResizeEdge.BOTTOM_LEFT, ResizeEdge.BOTTOM_RIGHT,
        )
        val edgePx = dpI(10f)
        val cornerPx = dpI(24f)
        val w = currentRect.width.roundToInt().coerceAtLeast(1)
        val h = currentRect.height.roundToInt().coerceAtLeast(1)
        val midW = (w - 2 * cornerPx).coerceAtLeast(1)
        val midH = (h - 2 * cornerPx).coerceAtLeast(1)
        val (parentX, parentY) = parentOrigin()
        val rects = mapOf(
            ResizeEdge.LEFT to intArrayOf(parentX, parentY + cornerPx, edgePx, midH),
            ResizeEdge.RIGHT to intArrayOf(parentX + (w - edgePx).coerceAtLeast(0), parentY + cornerPx, edgePx, midH),
            ResizeEdge.TOP to intArrayOf(parentX + cornerPx, parentY, midW, edgePx),
            ResizeEdge.BOTTOM to intArrayOf(parentX + cornerPx, parentY + (h - edgePx).coerceAtLeast(0), midW, edgePx),
            ResizeEdge.TOP_LEFT to intArrayOf(parentX, parentY, cornerPx, cornerPx),
            ResizeEdge.TOP_RIGHT to intArrayOf(parentX + (w - cornerPx).coerceAtLeast(0), parentY, cornerPx, cornerPx),
            ResizeEdge.BOTTOM_LEFT to intArrayOf(parentX, parentY + (h - cornerPx).coerceAtLeast(0), cornerPx, cornerPx),
            ResizeEdge.BOTTOM_RIGHT to intArrayOf(parentX + (w - cornerPx).coerceAtLeast(0), parentY + (h - cornerPx).coerceAtLeast(0), cornerPx, cornerPx),
        )
        for (edge in edges) {
            val view = View(activity).apply {
                setBackgroundColor(Color.TRANSPARENT)
                contentDescription = "Resize graphics window ${edge.name.lowercase()}"
                isClickable = true
            }
            installResizeTouch(view, edge)
            val r = rects[edge] ?: intArrayOf(parentX, parentY, edgePx, edgePx)
            val panel = addPanel(view, panelParams(r[2], r[3], r[0], r[1], touchable = true))
            handles[edge] = panel
        }
    }

    private fun installResizeTouch(view: View, edge: ResizeEdge) {
        var startRect: WindowRect? = null
        var downRawX = 0f
        var downRawY = 0f
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRect = currentRect
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    closeMenu()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val start = startRect ?: return@setOnTouchListener true
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    val resized = GraphicsViewportGeometry.resize(
                        start, edge, dx, dy, containerW, containerH, minW(), minH(),
                    )
                    layoutLiveRect(resized)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    startRect = null
                    val snapped = GraphicsViewportGeometry.snapWindow(
                        currentRect, containerW, containerH, dp(18f),
                    )
                    state = state.copy(
                        norm = GraphicsViewportGeometry.toNorm(snapped, containerW, containerH),
                    )
                    layoutLiveRect(snapped)
                    writeState()
                    writeProbe()
                    v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    startRect = null
                    layout(fit = false, persist = false, orientationPolicy = false)
                    true
                }
                else -> true
            }
        }
    }

    private fun positionHandles() {
        if (handles.isEmpty()) return
        val edgePx = dpI(10f)
        val cornerPx = dpI(24f)
        val w = currentRect.width.roundToInt().coerceAtLeast(1)
        val h = currentRect.height.roundToInt().coerceAtLeast(1)
        val midW = (w - 2 * cornerPx).coerceAtLeast(1)
        val midH = (h - 2 * cornerPx).coerceAtLeast(1)

        val (parentX, parentY) = parentOrigin()
        handles[ResizeEdge.LEFT]?.let { updatePanel(it, parentX, parentY + cornerPx, edgePx, midH) }
        handles[ResizeEdge.RIGHT]?.let { updatePanel(it, parentX + (w - edgePx).coerceAtLeast(0), parentY + cornerPx, edgePx, midH) }
        handles[ResizeEdge.TOP]?.let { updatePanel(it, parentX + cornerPx, parentY, midW, edgePx) }
        handles[ResizeEdge.BOTTOM]?.let { updatePanel(it, parentX + cornerPx, parentY + (h - edgePx).coerceAtLeast(0), midW, edgePx) }
        handles[ResizeEdge.TOP_LEFT]?.let { updatePanel(it, parentX, parentY, cornerPx, cornerPx) }
        handles[ResizeEdge.TOP_RIGHT]?.let { updatePanel(it, parentX + (w - cornerPx).coerceAtLeast(0), parentY, cornerPx, cornerPx) }
        handles[ResizeEdge.BOTTOM_LEFT]?.let { updatePanel(it, parentX, parentY + (h - cornerPx).coerceAtLeast(0), cornerPx, cornerPx) }
        handles[ResizeEdge.BOTTOM_RIGHT]?.let { updatePanel(it, parentX + (w - cornerPx).coerceAtLeast(0), parentY + (h - cornerPx).coerceAtLeast(0), cornerPx, cornerPx) }
    }

    private fun ensureButton() {
        if (buttonPanel != null) return
        val size = dpI(44f)
        val button = TextView(activity).apply {
            text = "⋮"
            textSize = 22f
            setTextColor(PRIMARY)
            gravity = Gravity.CENTER
            contentDescription = "Graphics controls"
            isClickable = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(242, 30, 35, 42))
                setStroke(dpI(1.5f), PRIMARY)
            }
        }
        installButtonTouch(button)
        val sizePx = dp(44f)
        val landscape = containerW > containerH
        val (bx, by) = GraphicsViewportGeometry.buttonToPixels(
            state.activeButtonX(landscape),
            state.activeButtonY(landscape),
            sizePx,
            containerW,
            containerH,
        )
        val (containerX, containerY) = containerOrigin()
        val params = dialogParams(
            size,
            size,
            containerX + bx.roundToInt(),
            containerY + by.roundToInt(),
            touchable = true,
        )
        val panel = addDialogPanel(button, params)
        buttonPanel = panel
        buttonView = button
    }

    private fun installButtonTouch(view: View) {
        val slop = ViewConfiguration.get(activity).scaledTouchSlop
        val size = dp(44f)
        var downRawX = 0f
        var downRawY = 0f
        var startPxX = 0f
        var startPxY = 0f
        var totalDx = 0f
        var totalDy = 0f

        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    buttonDragging = false
                    buttonView?.animate()?.alpha(1f)?.setDuration(100)?.start()
                    handler.removeCallbacks(buttonFadeRunnable)
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startPxX = lastButtonContainerX
                    startPxY = lastButtonContainerY
                    totalDx = 0f
                    totalDy = 0f
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    totalDx = ev.rawX - downRawX
                    totalDy = ev.rawY - downRawY
                    if (!buttonDragging && (abs(totalDx) > slop || abs(totalDy) > slop)) {
                        buttonDragging = true
                        closeMenu()
                    }
                    if (buttonDragging) {
                        val nx = (startPxX + totalDx).coerceIn(0f, (containerW - size).coerceAtLeast(0f))
                        val ny = (startPxY + totalDy).coerceIn(0f, (containerH - size).coerceAtLeast(0f))
                        val panel = buttonPanel
                        if (panel != null) {
                            val (containerX, containerY) = containerOrigin()
                            updatePanel(
                                panel,
                                containerX + nx.roundToInt(),
                                containerY + ny.roundToInt(),
                                dpI(44f),
                                dpI(44f),
                            )
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val wasDragging = buttonDragging
                    buttonDragging = false
                    if (wasDragging) {
                        val nx = (startPxX + totalDx).coerceIn(0f, (containerW - size).coerceAtLeast(0f))
                        val ny = (startPxY + totalDy).coerceIn(0f, (containerH - size).coerceAtLeast(0f))
                        val (sx, sy) = GraphicsViewportGeometry.snapButtonToEdge(
                            nx, ny, size, containerW, containerH,
                        )
                        val (normX, normY) = GraphicsViewportGeometry.buttonToNorm(
                            sx, sy, size, containerW, containerH,
                        )
                        state = state.withButton(normX, normY, containerW > containerH)
                        layout(fit = false, persist = true, orientationPolicy = false)
                    } else {
                        toggleMenu()
                    }
                    scheduleButtonFade()
                    v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    buttonDragging = false
                    layout(fit = false, persist = false, orientationPolicy = false)
                    scheduleButtonFade()
                    true
                }
                else -> true
            }
        }
    }

    private fun scheduleButtonFade() {
        handler.removeCallbacks(buttonFadeRunnable)
        if (state.mode != "building" && !menuOpen) {
            handler.postDelayed(buttonFadeRunnable, 3500)
        }
    }

    private fun positionButton() {
        val panel = buttonPanel ?: return
        val sizePx = dp(44f)
        val landscape = containerW > containerH
        val (bx, by) = GraphicsViewportGeometry.buttonToPixels(
            state.activeButtonX(landscape),
            state.activeButtonY(landscape),
            sizePx,
            containerW,
            containerH,
        )
        lastButtonContainerX = bx
        lastButtonContainerY = by
        val (containerX, containerY) = containerOrigin()
        updatePanel(
            panel,
            containerX + bx.roundToInt(),
            containerY + by.roundToInt(),
            sizePx.roundToInt().coerceAtLeast(1),
            sizePx.roundToInt().coerceAtLeast(1),
        )
    }

    private fun toggleMenu() {
        if (menuOpen) closeMenu() else openMenu()
    }

    private fun openMenu() {
        if (!attached || destroyed) return
        menuOpen = true
        syncMenuPanel()
        updateOverlays()
        writeProbe()
        handler.removeCallbacks(menuTimeoutRunnable)
        handler.postDelayed(menuTimeoutRunnable, 4500)
    }

    private fun closeMenu() {
        if (!menuOpen) return
        menuOpen = false
        handler.removeCallbacks(menuTimeoutRunnable)
        removePanel(scrimPanel)
        scrimPanel = null
        menuView = null
        menuRowRects = emptyList()
        updateOverlays()
        writeProbe()
    }

    private fun syncMenuPanel() {
        if (!menuOpen) {
            removePanel(scrimPanel)
            scrimPanel = null
            menuView = null
            return
        }
        val (containerX, containerY) = containerOrigin()
        if (scrimPanel == null) {
            val root = FrameLayout(activity).apply {
                setBackgroundColor(Color.TRANSPARENT)
                contentDescription = "Close graphics menu"
                isClickable = true
                setOnClickListener { closeMenu() }
            }
            val menuWidth = dpI(222f)
            val menu = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dpI(4f), 0, dpI(4f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14f)
                    setColor(SURFACE)
                    setStroke(dpI(1f), OUTLINE)
                }
                elevation = dp(10f)
                isClickable = true
            }
            val rows = mutableListOf<Pair<String, () -> Unit>>()
            val modeLabel = if (state.mode == "fullscreen") "Floating window" else "Fullscreen"
            rows.add(Pair(modeLabel, { closeMenu(); toggleMode() }))
            rows.add(Pair("Stop", { closeMenu(); onStop() }))
            rows.add(Pair("Restart", { closeMenu(); onRestart() }))
            rows.add(Pair("Screenshot", { closeMenu(); takeScreenshot() }))
            rows.add(
                Pair(
                    "FPS / frame time: ${if (state.fpsOverlay) "On" else "Off"}",
                    { closeMenu(); toggleFps() },
                ),
            )
            rows.add(Pair("Change orientation", { closeMenu(); toggleOrientation() }))
            val nowRows = mutableListOf<Pair<String, IntArray>>()
            rows.forEachIndexed { index, (label, action) ->
                val enabled = !(label == "Screenshot" && state.minimized)
                val row = TextView(activity).apply {
                    text = label
                    textSize = 12f
                    setTextColor(if (enabled) TEXT else Color.argb(128, 165, 173, 186))
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dpI(14f), 0, dpI(14f), 0)
                    isEnabled = enabled
                    isClickable = true
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dpI(42f),
                    )
                    setOnClickListener { if (enabled) action() }
                }
                menu.addView(row)
                nowRows.add(label to intArrayOf(index))
            }
            menuRowRects = nowRows
            root.addView(
                menu,
                FrameLayout.LayoutParams(menuWidth, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            val params = dialogParams(
                containerW.roundToInt().coerceAtLeast(1),
                containerH.roundToInt().coerceAtLeast(1),
                containerX,
                containerY,
                touchable = true,
            )
            val panel = addDialogPanel(root, params)
            scrimPanel = panel
            menuView = menu
        }
        positionMenuPanel()
    }

    private fun positionMenuPanel() {
        val panel = scrimPanel ?: return
        val menu = menuView ?: return
        val (containerX, containerY) = containerOrigin()
        updatePanel(
            panel,
            containerX,
            containerY,
            containerW.roundToInt().coerceAtLeast(1),
            containerH.roundToInt().coerceAtLeast(1),
        )
        val size = dp(44f)
        val menuWidth = dp(222f)
        val estimatedMenu = dp(280f)
        val gap = dp(8f)
        val (bx, by) = lastButtonContainerX to lastButtonContainerY
        val menuX = if (bx + size / 2f > containerW / 2f) {
            (bx - menuWidth - gap).coerceAtLeast(gap)
        } else {
            (bx + size + gap).coerceAtMost((containerW - menuWidth - gap).coerceAtLeast(gap))
        }
        val menuY = if (by + size / 2f > containerH / 2f) {
            (by - estimatedMenu - gap).coerceAtLeast(gap)
        } else {
            (by + size + gap).coerceAtMost((containerH - estimatedMenu - gap).coerceAtLeast(gap))
        }
        val lp = menu.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(menuWidth.roundToInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.width = menuWidth.roundToInt()
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
        lp.leftMargin = menuX.roundToInt()
        lp.topMargin = menuY.roundToInt()
        menu.layoutParams = lp
    }

    private fun toggleMode() {
        val next = if (state.mode == "fullscreen") "floating" else "fullscreen"
        setState(state.copy(mode = next), persist = true)
    }

    private fun toggleFps() {
        setState(state.copy(fpsOverlay = !state.fpsOverlay), persist = true)
    }

    private fun toggleOrientation() {
        closeMenu()
        val next = state.orientation.toggled()
        state = state.copy(orientation = next).normalized()
        lastFitKey = null
        layout(fit = true, persist = true, orientationPolicy = true, forceBars = false)
    }

    private fun setState(newState: StandardViewportState, persist: Boolean) {
        if (destroyed) return
        val old = state
        state = newState.normalized()
        val geometryChanged = state.mode != old.mode || state.orientation != old.orientation
        layout(
            fit = geometryChanged,
            persist = persist,
            orientationPolicy = geometryChanged,
            forceBars = geometryChanged,
        )
    }

    private fun syncFpsPanel() {
        val show = state.fpsOverlay && !state.minimized
        if (!show) {
            stopFpsCallbacks()
            removePanel(fpsPanel)
            fpsPanel = null
            fpsView = null
            return
        }
        if (fpsPanel == null) {
            val tv = TextView(activity).apply {
                text = "FPS — waiting for frames"
                textSize = 10f
                typeface = Typeface.MONOSPACE
                setTextColor(MINT)
                setPadding(dpI(8f), dpI(4f), dpI(8f), dpI(4f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8f)
                    setColor(Color.argb(214, 23, 26, 31))
                    setStroke(dpI(1f), OUTLINE)
                }
            }
            val params = panelParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                0,
                0,
                touchable = false,
            )
            val panel = addPanel(tv, params)
            fpsPanel = panel
            fpsView = tv
        }
        val panel = fpsPanel ?: return
        val (parentX, parentY) = parentOrigin()
        val y = if (state.mode == "fullscreen") dpI(10f) else headerPx().roundToInt()
        updatePanel(
            panel,
            parentX + dpI(10f),
            parentY + y,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        startFpsCallbacks()
    }

    private fun startFpsCallbacks() {
        if (fpsRunning) return
        fpsRunning = true
        fpsFrames = 0
        fpsWindowStart = 0L
        fpsLastVsync = 0L
        fpsIntervals.clear()
        Choreographer.getInstance().postFrameCallback(fpsFrameCallback)
    }

    private fun stopFpsCallbacks() {
        if (!fpsRunning) return
        fpsRunning = false
        Choreographer.getInstance().removeFrameCallback(fpsFrameCallback)
    }

    private fun showNotice(text: String) {
        if (destroyed) return
        noticeText = text
        handler.removeCallbacks(clearNoticeRunnable)
        syncNoticePanel()
        updateOverlays()
        writeProbe()
        handler.postDelayed(clearNoticeRunnable, 3200)
    }

    private fun syncNoticePanel() {
        val text = noticeText
        if (text == null) {
            removePanel(noticePanel)
            noticePanel = null
            noticeView = null
            return
        }
        if (noticePanel == null) {
            val tv = TextView(activity).apply {
                gravity = Gravity.CENTER
                textSize = 12f
                setTextColor(TEXT)
                setPadding(dpI(12f), dpI(6f), dpI(12f), dpI(6f))
                maxLines = 2
                background = GradientDrawable().apply {
                    cornerRadius = dp(10f)
                    setColor(Color.argb(242, 23, 26, 31))
                    setStroke(dpI(1f), OUTLINE)
                }
            }
            val params = panelParams(
                (currentRect.width - 2 * dp(10f)).roundToInt().coerceAtLeast(1),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                0,
                0,
                touchable = false,
            )
            val panel = addPanel(tv, params)
            noticePanel = panel
            noticeView = tv
        }
        noticeView?.text = text
        val panel = noticePanel ?: return
        val (parentX, parentY) = parentOrigin()
        val width = (currentRect.width - 2 * dp(10f)).roundToInt().coerceAtLeast(1)
        val y = if (state.mode == "fullscreen") dpI(10f) else headerPx().roundToInt()
        updatePanel(panel, parentX + dpI(10f), parentY + y, width, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun takeScreenshot() {
        if (state.minimized) {
            showNotice("Screenshot unavailable")
            return
        }
        val decor = activity.window.decorView
        if (decor.width <= 0 || decor.height <= 0) {
            showNotice("Screenshot unavailable")
            return
        }
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(
                activity.window,
                bitmap,
                { result ->
                    if (result == PixelCopy.SUCCESS) {
                        ioExecutor.execute {
                            val saved = runCatching {
                                val out = ByteArrayOutputStream()
                                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                                val bytes = out.toByteArray()
                                bitmap.recycle()
                                val safe = projectName
                                    .replace(Regex("[^A-Za-z0-9._-]"), "_")
                                    .ifEmpty { "standard" }
                                val name = "$safe-visible-${System.currentTimeMillis()}.png"
                                val dir = File(activity.filesDir, "mcp/gfx/screenshots").apply { mkdirs() }
                                File(dir, name).writeBytes(bytes)
                                GfxDownloads.saveBytes(activity.applicationContext, name, "image/png", bytes)
                            }.getOrNull()
                            handler.post {
                                showNotice(
                                    if (saved != null) "Screenshot saved: $saved" else "Screenshot failed",
                                )
                            }
                        }
                    } else {
                        runCatching { bitmap.recycle() }
                        showNotice("Screenshot failed")
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        } catch (t: Throwable) {
            runCatching { bitmap.recycle() }
            Log.w(TAG, "screenshot failed", t)
            showNotice("Screenshot unavailable")
        }
    }

    private fun writeState() {
        if (stateFilePath.isEmpty()) return
        runCatching {
            val file = File(stateFilePath)
            file.parentFile?.mkdirs()
            val tmp = File("$stateFilePath.tmp")
            tmp.writeText(state.toJson())
            if (!tmp.renameTo(file)) {
                file.writeText(state.toJson())
                tmp.delete()
            }
        }.onFailure { Log.w(TAG, "could not write viewport state", it) }
    }

    private fun writeProbe() {
        if (destroyed || !BuildConfig.DEBUG || probeFilePath.isEmpty()) return
        runCatching {
            val base = JSONObject(state.toJson())
            val root = JSONObject()
            root.put("attached", attached)
            root.put("windowFocused", windowFocused)
            root.put("state", base)
            root.put("containerWidth", containerW.roundToInt())
            root.put("containerHeight", containerH.roundToInt())
            root.put("headerHeight", headerPx().roundToInt())
            root.put("menuOpen", menuOpen)
            root.put("phase", "running")
            val (parentX, parentY) = parentOrigin()
            val intendedWindow = JSONObject()
                .put("left", parentX)
                .put("top", parentY)
                .put("width", currentRect.width.roundToInt())
                .put("height", currentRect.height.roundToInt())
            root.put("intendedWindow", intendedWindow)
            root.put("systemOffsetX", systemOffsetX)
            root.put("systemOffsetY", systemOffsetY)
            root.put("calibrationAttempts", calibrationAttempts)
            root.put("viewportLocal", JSONObject()
                .put("left", currentRect.left.roundToInt())
                .put("top", currentRect.top.roundToInt())
                .put("width", currentRect.width.roundToInt())
                .put("height", currentRect.height.roundToInt()))
            root.put("headerShown", headerPanel != null)
            root.put("borderCount", borderPanels.size)
            root.put("handleCount", handles.size)
            root.put("buttonShown", buttonPanel != null)
            root.put("fpsShown", fpsPanel != null)
            root.put("notice", noticeText ?: JSONObject.NULL)
            val loc = IntArray(2)
            activity.window.decorView.getLocationOnScreen(loc)
            val decor = activity.window.decorView
            root.put("actualWindow", JSONObject()
                .put("left", loc[0])
                .put("top", loc[1])
                .put("width", decor.width)
                .put("height", decor.height))
            fun panelJson(panel: Panel): JSONObject {
                val viewLoc = IntArray(2)
                panel.view.getLocationOnScreen(viewLoc)
                return JSONObject()
                    .put("left", viewLoc[0])
                    .put("top", viewLoc[1])
                    .put("width", panel.view.width.takeIf { it > 0 } ?: panel.params.width)
                    .put("height", panel.view.height.takeIf { it > 0 } ?: panel.params.height)
                    .put("laidOut", panel.view.isLaidOut && panel.view.width > 0 && panel.view.height > 0)
            }
            headerPanel?.let { panel ->
                root.put("header", panelJson(panel))
            }
            buttonPanel?.let { panel ->
                root.put("button", panelJson(panel))
            }
            root.put("overlaysReady", attached && overlaysLaidOut() && panelsSettled())
            if (menuOpen && menuView != null) {
                val rows = JSONArray()
                val menu = menuView!!
                val loc = IntArray(2)
                menu.getLocationOnScreen(loc)
                val menuWidth = menu.width.takeIf { it > 0 } ?: dpI(222f)
                val screenLeft = loc[0]
                val screenTop = loc[1]
                menuRowRects.forEachIndexed { index, (label, _) ->
                    rows.put(JSONObject()
                        .put("label", label)
                        .put("x", (screenLeft + menuWidth / 2f).roundToInt())
                        .put("y", (screenTop + dp(4f) + dp(42f) * index + dp(21f)).roundToInt()))
                }
                root.put("menuRows", rows)
                root.put("menu", JSONObject()
                    .put("left", screenLeft)
                    .put("top", screenTop)
                    .put("width", menuWidth)
                    .put("laidOut", menu.isLaidOut && menu.width > 0 && menu.height > 0))
            }
            scrimPanel?.let { panel ->
                root.put("scrim", panelJson(panel))
            }
            val file = File(probeFilePath)
            file.parentFile?.mkdirs()
            val tmp = File("$probeFilePath.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString())
                tmp.delete()
            }
        }.onFailure { Log.w(TAG, "could not write viewport probe", it) }
    }

    companion object {
        private const val TAG = "RustyStandard"
        private const val CALIBRATION_RETRY_MS = 80L
        private const val MAX_CALIBRATION_ATTEMPTS = 8

        private val PRIMARY = Color.parseColor("#E58A5E")
        private val SURFACE = Color.parseColor("#171A1F")
        private val OUTLINE = Color.parseColor("#303744")
        private val TEXT = Color.parseColor("#ECEEF2")
        private val MUTED = Color.parseColor("#A5ADBA")
        private val MINT = Color.parseColor("#7FC8B2")
    }
}
