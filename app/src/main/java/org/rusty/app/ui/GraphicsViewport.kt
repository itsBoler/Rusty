package org.rusty.app.ui

import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import org.json.JSONObject
import org.rusty.app.R
import org.rusty.app.graphics.GraphicsHost

enum class GraphicsPhase { IDLE, BUILDING, RUNNING, STOPPED, CRASHED }

/** Holds the Java Surface created from the TextureView's SurfaceTexture. */
private class TextureSurfaceSlot {
    var surface: Surface? = null
    fun replace(newSurface: Surface?): Surface? {
        val old = surface
        surface = newSurface
        return old
    }
    fun release() {
        val old = surface
        surface = null
        runCatching { old?.release() }
    }
}

/**
 * Single stable TextureView that renders the graphics program. It is a normal View drawn
 * in the activity window, so Compose overlays, moving/resizing windows and mode switches
 * never rely on SurfaceView hole-punching or separate-surface z-order.
 */
@Composable
private fun GraphicsProgramSurface(
    modifier: Modifier,
    onSurfaceAvailable: (Surface, Int, Int) -> Unit,
    onSurfaceChanged: (Int, Int) -> Unit,
    onSurfaceDestroyed: () -> Unit,
    onTouch: (Int, Int, Float, Float) -> Unit,
    onTextureViewReady: (TextureView?) -> Unit,
) {
    val currentAvailable = rememberUpdatedState(onSurfaceAvailable)
    val currentChanged = rememberUpdatedState(onSurfaceChanged)
    val currentDestroyed = rememberUpdatedState(onSurfaceDestroyed)
    val currentTouch = rememberUpdatedState(onTouch)
    val currentReady = rememberUpdatedState(onTextureViewReady)
    val slot = remember { TextureSurfaceSlot() }
    val surfaceSize = remember { intArrayOf(0, 0) }
    DisposableEffect(Unit) {
        onDispose {
            currentReady.value(null)
            slot.release()
        }
    }
    Box(
        modifier = modifier
            .testTag("graphics_surface")
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    val lastScaled = mutableMapOf<Long, Offset>()
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val boxW = size.width.toFloat().coerceAtLeast(1f)
                            val boxH = size.height.toFloat().coerceAtLeast(1f)
                            val sw = surfaceSize[0].takeIf { it > 0 }?.toFloat() ?: boxW
                            val sh = surfaceSize[1].takeIf { it > 0 }?.toFloat() ?: boxH
                            fun scaled(pos: Offset): Offset =
                                Offset(pos.x * sw / boxW, pos.y * sh / boxH)
                            fun emit(
                                kind: Int,
                                change: androidx.compose.ui.input.pointer.PointerInputChange,
                            ) {
                                val p = scaled(change.position)
                                lastScaled[change.id.value] = p
                                currentTouch.value(
                                    kind,
                                    change.id.value.toInt(),
                                    p.x,
                                    p.y,
                                )
                            }
                            for (change in event.changes) {
                                if (change.pressed && !change.previousPressed) {
                                    emit(GraphicsHost.EVENT_TOUCH_DOWN, change)
                                } else if (!change.pressed && change.previousPressed) {
                                    emit(GraphicsHost.EVENT_TOUCH_UP, change)
                                    lastScaled.remove(change.id.value)
                                }
                            }
                            if (event.type == PointerEventType.Move) {
                                for (change in event.changes) {
                                    if (change.pressed) emit(GraphicsHost.EVENT_TOUCH_MOVE, change)
                                }
                            }
                        }
                    } finally {
                        for ((id, pos) in lastScaled) {
                            currentTouch.value(
                                GraphicsHost.EVENT_TOUCH_CANCEL,
                                id.toInt(),
                                pos.x,
                                pos.y,
                            )
                        }
                        lastScaled.clear()
                    }
                }
            },
    ) {
        AndroidView(
            modifier = Modifier.matchParentSize(),
            factory = { ctx ->
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                            if (w > 0 && h > 0) {
                                st.setDefaultBufferSize(w, h)
                                surfaceSize[0] = w
                                surfaceSize[1] = h
                            }
                            val old = slot.replace(Surface(st))
                            runCatching { old?.release() }
                            currentAvailable.value(slot.surface!!, w, h)
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                            if (w > 0 && h > 0) {
                                st.setDefaultBufferSize(w, h)
                                surfaceSize[0] = w
                                surfaceSize[1] = h
                            }
                            currentChanged.value(w, h)
                        }

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            currentDestroyed.value()
                            surfaceSize[0] = 0
                            surfaceSize[1] = 0
                            slot.release()
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                    currentReady.value(this)
                }
            },
            update = { },
        )
    }
}

/**
 * Visible graphics viewport overlay. Emits the program surface frame and the draggable
 * three-dot controls button as siblings inside the editor root.
 */
@Composable
fun GraphicsViewportOverlay(
    containerWidthPx: Int,
    containerHeightPx: Int,
    mode: String,
    phase: GraphicsPhase,
    statusDetail: String?,
    errorMessage: String?,
    outcome: String?,
    stats: JSONObject?,
    fpsOverlay: Boolean,
    notice: String?,
    waitingForFrames: Boolean,
    windowNorm: WindowNorm,
    maximized: Boolean,
    minimized: Boolean,
    buttonXNorm: Float,
    buttonYNorm: Float,
    orientation: ViewportOrientation,
    canRestart: Boolean,
    onWindowNormChanged: (WindowNorm) -> Unit,
    onMaximizedChanged: (Boolean) -> Unit,
    onMinimizedChanged: (Boolean) -> Unit,
    onClose: () -> Unit,
    onButtonMoved: (Float, Float) -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onScreenshot: () -> Unit,
    onToggleFps: () -> Unit,
    onToggleOrientation: () -> Unit,
    onToggleMode: () -> Unit,
    onOpenTerminal: () -> Unit,
    onSurfaceAvailable: (Surface, Int, Int) -> Unit,
    onSurfaceChanged: (Int, Int) -> Unit,
    onSurfaceDestroyed: () -> Unit,
    onTouch: (Int, Int, Float, Float) -> Unit,
    onTextureViewReady: (TextureView?) -> Unit,
) {
    val density = LocalDensity.current
    val cw = containerWidthPx.toFloat().coerceAtLeast(1f)
    val ch = containerHeightPx.toFloat().coerceAtLeast(1f)
    val fullscreen = mode == "fullscreen"
    val minW = with(density) { 190.dp.toPx() }.coerceAtMost(cw)
    val minH = with(density) { 140.dp.toPx() }.coerceAtMost(ch)
    val headerPx = with(density) { 46.dp.toPx() }.coerceAtMost(ch)
    val snapThreshold = with(density) { 18.dp.toPx() }
    val edgePx = with(density) { 10.dp.toPx() }
    val cornerPx = with(density) { 24.dp.toPx() }

    LaunchedEffect(orientation, cw, ch, minW, minH) {
        val fitted = GraphicsViewportGeometry.fitWindowNorm(
            windowNorm, orientation, cw, ch, minW, minH,
        )
        if (kotlin.math.abs(fitted.x - windowNorm.x) > 1e-3f ||
            kotlin.math.abs(fitted.y - windowNorm.y) > 1e-3f ||
            kotlin.math.abs(fitted.w - windowNorm.w) > 1e-3f ||
            kotlin.math.abs(fitted.h - windowNorm.h) > 1e-3f
        ) {
            onWindowNormChanged(fitted)
        }
    }

    val computedWindow = remember(windowNorm, cw, ch, minW, minH, maximized, minimized, headerPx, fullscreen) {
        when {
            fullscreen || maximized -> WindowRect(0f, 0f, cw, ch)
            minimized -> {
                val base = GraphicsViewportGeometry.toPixels(windowNorm, cw, ch, minW, minH)
                val h = headerPx.coerceAtMost(ch)
                val w = base.width.coerceIn(minW.coerceAtMost(cw), cw)
                val left = base.left.coerceIn(0f, (cw - w).coerceAtLeast(0f))
                val top = base.top.coerceIn(0f, (ch - h).coerceAtLeast(0f))
                WindowRect(left, top, w, h)
            }
            else -> GraphicsViewportGeometry.toPixels(windowNorm, cw, ch, minW, minH)
        }
    }
    var gestureActive by remember { mutableStateOf(false) }
    var liveRect by remember { mutableStateOf(computedWindow) }
    LaunchedEffect(computedWindow) {
        if (!gestureActive) liveRect = computedWindow
    }

    val frameModifier = if (fullscreen) {
        Modifier.fillMaxSize().zIndex(8f)
    } else {
        Modifier
            .offset { IntOffset(liveRect.left.roundToInt(), liveRect.top.roundToInt()) }
            .size(
                with(density) { liveRect.width.toDp() },
                with(density) { liveRect.height.toDp() },
            )
            .zIndex(3f)
    }

    Box(
        modifier = frameModifier
            .background(RustyPalette.EditorBackground)
            .then(
                if (fullscreen) Modifier else Modifier.border(
                    BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                ),
            )
            .testTag("graphics_viewport"),
    ) {
        // First child, always present: stable TextureView across floating/fullscreen/min/max.
        GraphicsProgramSurface(
            modifier = Modifier.fillMaxSize(),
            onSurfaceAvailable = onSurfaceAvailable,
            onSurfaceChanged = onSurfaceChanged,
            onSurfaceDestroyed = onSurfaceDestroyed,
            onTouch = onTouch,
            onTextureViewReady = onTextureViewReady,
        )

        if (!fullscreen && !minimized) {
            FloatingWindowHeader(
                phase = phase,
                minimized = minimized,
                maximized = maximized,
                cw = cw,
                ch = ch,
                minW = minW,
                minH = minH,
                snapThreshold = snapThreshold,
                headerPx = headerPx,
                liveRect = { liveRect },
                onLiveRect = { liveRect = it },
                onGestureActive = { gestureActive = it },
                onWindowNormChanged = onWindowNormChanged,
                onMinimizedChanged = onMinimizedChanged,
                onMaximizedChanged = onMaximizedChanged,
                onClose = onClose,
            )
        } else if (!fullscreen && minimized) {
            MinimizedWindowHeader(
                phase = phase,
                cw = cw,
                ch = ch,
                headerPx = headerPx,
                liveRect = { liveRect },
                onLiveRect = { liveRect = it },
                onGestureActive = { gestureActive = it },
                onWindowNormChanged = onWindowNormChanged,
                onMinimizedChanged = onMinimizedChanged,
                onMaximizedChanged = onMaximizedChanged,
                onClose = onClose,
            )
        }

        // Resize handles (floating, normal state only). Corners sit above the header.
        if (!fullscreen && !maximized && !minimized) {
            FloatingResizeHandles(
                edgePx = edgePx,
                cornerPx = cornerPx,
                liveRect = { liveRect },
                onLiveRect = { liveRect = it },
                onGestureActive = { gestureActive = it },
                onWindowNormChanged = onWindowNormChanged,
                cw = cw,
                ch = ch,
                minW = minW,
                minH = minH,
                snapThreshold = snapThreshold,
            )
        }

        // Status overlays / crash cards.
        if (!minimized || fullscreen) {
            when {
                phase == GraphicsPhase.BUILDING -> CenterStateCard(
                    title = "Building",
                    detail = statusDetail,
                    tag = "graphics_building_state",
                    showSpinner = true,
                    modifier = Modifier.align(Alignment.Center),
                )
                phase == GraphicsPhase.RUNNING && waitingForFrames -> CenterStateCard(
                    title = "Starting",
                    detail = "Waiting for the first frame…",
                    tag = "graphics_starting_state",
                    showSpinner = true,
                    modifier = Modifier.align(Alignment.Center),
                )
                phase == GraphicsPhase.STOPPED -> CenterStateCard(
                    title = "Stopped",
                    detail = outcome?.takeIf { it.isNotBlank() && it != "stopped by user" }
                        ?: "Program stopped. Use Restart to run it again.",
                    tag = "graphics_stopped_state",
                    modifier = Modifier.align(Alignment.Center),
                )
                phase == GraphicsPhase.CRASHED -> CenterCrashCard(
                    message = errorMessage ?: outcome ?: "Graphics program crashed",
                    onOpenTerminal = onOpenTerminal,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }

        if (fullscreen && (phase != GraphicsPhase.RUNNING || waitingForFrames)) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
                    .zIndex(11f)
                    .testTag("graphics_status"),
                color = RustyPalette.Surface.copy(alpha = 0.88f),
                contentColor = MaterialTheme.colorScheme.onSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(stringResource(R.string.text), style = MaterialTheme.typography.labelSmall, color = phaseColor(phase))
                    Text(phaseLabel(phase), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                }
            }
        } else if (!fullscreen && !minimized) {
            // Hidden status tag holder keeps automation/status checks stable without clutter.
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .size(1.dp)
                    .testTag("graphics_status"),
            )
        }

        if (fpsOverlay && !minimized) {
            FpsOverlay(
                stats = stats,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 10.dp, top = if (fullscreen) 10.dp else 46.dp)
                    .zIndex(12f),
            )
        }

        if (!notice.isNullOrBlank()) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = if (fullscreen) 10.dp else 46.dp, start = 10.dp, end = 10.dp)
                    .zIndex(13f)
                    .testTag("graphics_notice"),
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(
                    notice,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }

    // Three-dot controls button: freely draggable in Rusty, edge-snapping, idle fade.
    GraphicsControlButton(
        containerWidthPx = cw,
        containerHeightPx = ch,
        buttonXNorm = buttonXNorm,
        buttonYNorm = buttonYNorm,
        phase = phase,
        fullscreen = fullscreen,
        fpsOverlay = fpsOverlay,
        orientation = orientation,
        canRestart = canRestart,
        minimized = minimized,
        onButtonMoved = onButtonMoved,
        onStop = onStop,
        onRestart = onRestart,
        onScreenshot = onScreenshot,
        onToggleFps = onToggleFps,
        onToggleOrientation = onToggleOrientation,
        onToggleMode = onToggleMode,
    )
}

@Composable
private fun BoxScope.FloatingWindowHeader(
    phase: GraphicsPhase,
    minimized: Boolean,
    maximized: Boolean,
    cw: Float,
    ch: Float,
    minW: Float,
    minH: Float,
    snapThreshold: Float,
    headerPx: Float,
    liveRect: () -> WindowRect,
    onLiveRect: (WindowRect) -> Unit,
    onGestureActive: (Boolean) -> Unit,
    onWindowNormChanged: (WindowNorm) -> Unit,
    onMinimizedChanged: (Boolean) -> Unit,
    onMaximizedChanged: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val density = LocalDensity.current
    val cornerPad = with(density) { 24.dp.toPx() }
    val cornerPadDp = with(density) { cornerPad.toDp() }
    var dragStart by remember { mutableStateOf<WindowRect?>(null) }
    var totalDx = 0f
    var totalDy = 0f
    val currentNormChanged = rememberUpdatedState(onWindowNormChanged)
    var interaction by remember { mutableStateOf(0) }
    Row(
        modifier = Modifier
            .align(Alignment.TopStart)
            .fillMaxWidth()
            .height(with(density) { headerPx.toDp() })
            .background(RustyPalette.HeaderSurface)
            .zIndex(10f)
            .padding(start = cornerPadDp, end = cornerPadDp, top = 10.dp)
            .testTag("graphics_window_header"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .pointerInput(cw, ch, minW, minH, maximized) {
                    detectDragGestures(
                        onDragStart = {
                            if (!maximized) {
                                interaction++
                                dragStart = liveRect()
                                totalDx = 0f
                                totalDy = 0f
                                onGestureActive(true)
                            }
                        },
                        onDrag = { change, drag ->
                            if (!maximized) {
                                change.consume()
                                val start = dragStart ?: return@detectDragGestures
                                totalDx += drag.x
                                totalDy += drag.y
                                val moved = GraphicsViewportGeometry.move(
                                    start, totalDx, totalDy, cw, ch, minW, minH,
                                )
                                onLiveRect(moved)
                                currentNormChanged.value(GraphicsViewportGeometry.toNorm(moved, cw, ch))
                            }
                        },
                        onDragEnd = {
                            if (!maximized && dragStart != null) {
                                val snapped = GraphicsViewportGeometry.snapWindow(
                                    liveRect(), cw, ch, snapThreshold,
                                )
                                onLiveRect(snapped)
                                currentNormChanged.value(GraphicsViewportGeometry.toNorm(snapped, cw, ch))
                            }
                            dragStart = null
                            onGestureActive(false)
                        },
                        onDragCancel = {
                            dragStart = null
                            onGestureActive(false)
                        },
                    )
                }
                .testTag("graphics_window_drag"),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(stringResource(R.string.text), style = MaterialTheme.typography.labelSmall, color = phaseColor(phase))
                Text(
                    "Graphics · ${phaseLabel(phase)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        HeaderIconButton("–", "Minimize graphics window", "graphics_window_minimize") {
            onMinimizedChanged(!minimized)
        }
        HeaderIconButton(
            if (maximized) "❐" else "□",
            if (maximized) "Restore graphics window" else "Maximize graphics window",
            "graphics_window_maximize",
        ) {
            onMaximizedChanged(!maximized)
        }
        HeaderIconButton("✕", "Close graphics window", "graphics_window_close") {
            onClose()
        }
    }
}

@Composable
private fun MinimizedWindowHeader(
    phase: GraphicsPhase,
    cw: Float,
    ch: Float,
    headerPx: Float,
    liveRect: () -> WindowRect,
    onLiveRect: (WindowRect) -> Unit,
    onGestureActive: (Boolean) -> Unit,
    onWindowNormChanged: (WindowNorm) -> Unit,
    onMinimizedChanged: (Boolean) -> Unit,
    onMaximizedChanged: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val cornerPadDp = 20.dp
    var dragStart by remember { mutableStateOf<WindowRect?>(null) }
    var totalDx = 0f
    var totalDy = 0f
    val currentNormChanged = rememberUpdatedState(onWindowNormChanged)
    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(RustyPalette.WindowChrome)
            .zIndex(10f)
            .padding(start = cornerPadDp, end = cornerPadDp)
            .testTag("graphics_window_header"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .pointerInput(cw, ch) {
                    detectDragGestures(
                        onDragStart = {
                            dragStart = liveRect()
                            totalDx = 0f
                            totalDy = 0f
                            onGestureActive(true)
                        },
                        onDrag = { change, drag ->
                            change.consume()
                            val start = dragStart ?: return@detectDragGestures
                            totalDx += drag.x
                            totalDy += drag.y
                            val moved = GraphicsViewportGeometry.move(
                                start, totalDx, totalDy, cw, ch, 120f, headerPx,
                            )
                            onLiveRect(moved)
                            currentNormChanged.value(GraphicsViewportGeometry.toNorm(moved, cw, ch))
                        },
                        onDragEnd = {
                            if (dragStart != null) {
                                val snapped = GraphicsViewportGeometry.snapWindow(
                                    liveRect(), cw, ch, 18f,
                                )
                                onLiveRect(snapped)
                                currentNormChanged.value(GraphicsViewportGeometry.toNorm(snapped, cw, ch))
                            }
                            dragStart = null
                            onGestureActive(false)
                        },
                        onDragCancel = {
                            dragStart = null
                            onGestureActive(false)
                        },
                    )
                }
                .clickable { onMinimizedChanged(false) }
                .testTag("graphics_window_drag"),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(stringResource(R.string.text), style = MaterialTheme.typography.labelSmall, color = phaseColor(phase))
                Text(
                    "Graphics · ${phaseLabel(phase)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        HeaderIconButton("▢", "Restore graphics window", "graphics_window_minimize") { onMinimizedChanged(false) }
        HeaderIconButton("□", "Maximize graphics window", "graphics_window_maximize") {
            onMinimizedChanged(false)
            onMaximizedChanged(true)
        }
        HeaderIconButton("✕", "Close graphics window", "graphics_window_close") { onClose() }
    }
}

@Composable
private fun HeaderIconButton(
    glyph: String,
    description: String,
    tag: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            glyph,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun BoxScope.FloatingResizeHandles(
    edgePx: Float,
    cornerPx: Float,
    liveRect: () -> WindowRect,
    onLiveRect: (WindowRect) -> Unit,
    onGestureActive: (Boolean) -> Unit,
    onWindowNormChanged: (WindowNorm) -> Unit,
    cw: Float,
    ch: Float,
    minW: Float,
    minH: Float,
    snapThreshold: Float,
) {
    val density = LocalDensity.current
    val edgeDp = with(density) { edgePx.toDp() }
    val cornerDp = with(density) { cornerPx.toDp() }
    val currentNormChanged = rememberUpdatedState(onWindowNormChanged)
    val handles = listOf(
        ResizeEdge.LEFT to Alignment.CenterStart,
        ResizeEdge.RIGHT to Alignment.CenterEnd,
        ResizeEdge.TOP to Alignment.TopCenter,
        ResizeEdge.BOTTOM to Alignment.BottomCenter,
        ResizeEdge.TOP_LEFT to Alignment.TopStart,
        ResizeEdge.TOP_RIGHT to Alignment.TopEnd,
        ResizeEdge.BOTTOM_LEFT to Alignment.BottomStart,
        ResizeEdge.BOTTOM_RIGHT to Alignment.BottomEnd,
    )
    handles.forEach { (edge, alignment) ->
        val isCorner = edge == ResizeEdge.TOP_LEFT || edge == ResizeEdge.TOP_RIGHT ||
            edge == ResizeEdge.BOTTOM_LEFT || edge == ResizeEdge.BOTTOM_RIGHT
        val isHorizontalEdge = edge == ResizeEdge.LEFT || edge == ResizeEdge.RIGHT
        val isVerticalEdge = edge == ResizeEdge.TOP || edge == ResizeEdge.BOTTOM
        var dragStart by remember(edge) { mutableStateOf<WindowRect?>(null) }
        var totalDx = 0f
        var totalDy = 0f
        val base = Modifier
            .align(alignment)
            .then(
                when {
                    isCorner -> Modifier.size(cornerDp)
                    isHorizontalEdge -> Modifier.width(edgeDp).fillMaxHeight()
                    isVerticalEdge -> Modifier.fillMaxWidth().height(edgeDp)
                    else -> Modifier.size(edgeDp)
                },
            )
            .then(
                if (edge == ResizeEdge.BOTTOM_RIGHT) {
                    Modifier
                        .background(Color.White.copy(alpha = 0.10f), RoundedCornerShape(6.dp))
                } else {
                    Modifier
                },
            )
            .zIndex(if (isCorner) 20f else 15f)
            .testTag("graphics_resize_${edge.name.lowercase()}")
            .pointerInput(edge, cw, ch, minW, minH) {
                detectDragGestures(
                    onDragStart = {
                        dragStart = liveRect()
                        totalDx = 0f
                        totalDy = 0f
                        onGestureActive(true)
                    },
                    onDrag = { change, drag ->
                        change.consume()
                        val start = dragStart ?: return@detectDragGestures
                        totalDx += drag.x
                        totalDy += drag.y
                        val resized = GraphicsViewportGeometry.resize(
                            start, edge, totalDx, totalDy, cw, ch, minW, minH,
                        )
                        onLiveRect(resized)
                        currentNormChanged.value(GraphicsViewportGeometry.toNorm(resized, cw, ch))
                    },
                    onDragEnd = {
                        if (dragStart != null) {
                            val snapped = GraphicsViewportGeometry.snapWindow(
                                liveRect(), cw, ch, snapThreshold,
                            )
                            onLiveRect(snapped)
                            currentNormChanged.value(GraphicsViewportGeometry.toNorm(snapped, cw, ch))
                        }
                        dragStart = null
                        onGestureActive(false)
                    },
                    onDragCancel = {
                        dragStart = null
                        onGestureActive(false)
                    },
                )
            }
        Box(base)
    }
}

@Composable
private fun GraphicsControlButton(
    containerWidthPx: Float,
    containerHeightPx: Float,
    buttonXNorm: Float,
    buttonYNorm: Float,
    phase: GraphicsPhase,
    fullscreen: Boolean,
    fpsOverlay: Boolean,
    orientation: ViewportOrientation,
    canRestart: Boolean,
    minimized: Boolean,
    onButtonMoved: (Float, Float) -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onScreenshot: () -> Unit,
    onToggleFps: () -> Unit,
    onToggleOrientation: () -> Unit,
    onToggleMode: () -> Unit,
) {
    val density = LocalDensity.current
    val sizeDp = 48.dp
    val sizePx = with(density) { sizeDp.toPx() }
    val cw = containerWidthPx.coerceAtLeast(1f)
    val ch = containerHeightPx.coerceAtLeast(1f)
    val computed = remember(buttonXNorm, buttonYNorm, sizePx, cw, ch) {
        GraphicsViewportGeometry.buttonToPixels(buttonXNorm, buttonYNorm, sizePx, cw, ch)
    }
    var dragging by remember { mutableStateOf(false) }
    var dragPx by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    LaunchedEffect(buttonXNorm, buttonYNorm, cw, ch) {
        if (!dragging) dragPx = null
    }
    val buttonPx = dragPx ?: computed
    val currentButtonPx = rememberUpdatedState(buttonPx)
    val currentMoved = rememberUpdatedState(onButtonMoved)
    var menuOpen by remember { mutableStateOf(false) }
    var gestureSerial by remember { mutableStateOf(0) }
    var dragStart by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var totalDx = 0f
    var totalDy = 0f
    var idleFaded by remember { mutableStateOf(false) }
    val buttonAlpha by animateFloatAsState(
        targetValue = if (idleFaded && !menuOpen && !dragging && phase == GraphicsPhase.RUNNING) 0.38f else 1f,
        animationSpec = tween(durationMillis = 400),
        label = "graphicsButtonAlpha",
    )
    LaunchedEffect(menuOpen) {
        if (menuOpen) {
            delay(4500)
            menuOpen = false
        }
    }
    LaunchedEffect(gestureSerial, menuOpen, dragging, phase) {
        idleFaded = false
        if (!menuOpen && !dragging && phase == GraphicsPhase.RUNNING) {
            delay(3500)
            idleFaded = true
        }
    }
    LaunchedEffect(buttonPx, sizePx, cw, ch) {
        val (bx, by) = buttonPx
        val rangeX = (cw - sizePx).coerceAtLeast(0f)
        val rangeY = (ch - sizePx).coerceAtLeast(0f)
        if (bx < -1f || by < -1f || bx > rangeX + 1f || by > rangeY + 1f) {
            val (nx, ny) = GraphicsViewportGeometry.buttonToNorm(bx, by, sizePx, cw, ch)
            currentMoved.value(nx, ny)
        }
    }

    val controlsDescription = stringResource(R.string.graphics_controls_and_menu)
    Box(
        modifier = Modifier
            .offset { IntOffset(buttonPx.first.roundToInt(), buttonPx.second.roundToInt()) }
            .size(sizeDp)
            .zIndex(30f)
            .semantics { contentDescription = controlsDescription }
            .alpha(buttonAlpha)
            .clip(CircleShape)
            .testTag("graphics_controls_button")
            .clickable {
                gestureSerial++
                if (!dragging) menuOpen = !menuOpen
            }
            .pointerInput(cw, ch, sizePx) {
                detectDragGestures(
                    onDragStart = {
                        dragging = true
                        menuOpen = false
                        dragStart = currentButtonPx.value
                        totalDx = 0f
                        totalDy = 0f
                        gestureSerial++
                    },
                    onDrag = { change, drag ->
                        change.consume()
                        val start = dragStart ?: return@detectDragGestures
                        totalDx += drag.x
                        totalDy += drag.y
                        val rangeX = (cw - sizePx).coerceAtLeast(0f)
                        val rangeY = (ch - sizePx).coerceAtLeast(0f)
                        val nx = (start.first + totalDx).coerceIn(0f, rangeX)
                        val ny = (start.second + totalDy).coerceIn(0f, rangeY)
                        dragPx = nx to ny
                        val (normX, normY) = GraphicsViewportGeometry.buttonToNorm(nx, ny, sizePx, cw, ch)
                        currentMoved.value(normX, normY)
                    },
                    onDragEnd = {
                        val end = dragPx ?: currentButtonPx.value
                        val (sx, sy) = GraphicsViewportGeometry.snapButtonToEdge(
                            end.first, end.second, sizePx, cw, ch,
                        )
                        dragPx = sx to sy
                        val (normX, normY) = GraphicsViewportGeometry.buttonToNorm(sx, sy, sizePx, cw, ch)
                        currentMoved.value(normX, normY)
                        dragging = false
                        dragStart = null
                        gestureSerial++
                    },
                    onDragCancel = {
                        dragging = false
                        dragStart = null
                        gestureSerial++
                    },
                )
            },
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = CircleShape,
            color = RustyPalette.Surface.copy(alpha = 0.94f),
            contentColor = MaterialTheme.colorScheme.primary,
            border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)),
            shadowElevation = 6.dp,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    RustyIcons.More,
                    contentDescription = stringResource(R.string.graphics_controls),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }

    if (menuOpen) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(28f)
                .pointerInput(Unit) {
                    detectTapGestures { menuOpen = false }
                },
        )
        val menuWidth = 222.dp
        val menuWidthPx = with(density) { menuWidth.toPx() }
        val estimatedMenuPx = with(density) { 280.dp.toPx() }
        val gap = with(density) { 8.dp.toPx() }
        val (bx, by) = buttonPx
        val menuX = if (bx + sizePx / 2f > cw / 2f) {
            (bx - menuWidthPx - gap).coerceAtLeast(gap)
        } else {
            (bx + sizePx + gap).coerceAtMost((cw - menuWidthPx - gap).coerceAtLeast(gap))
        }
        val menuY = if (by + sizePx / 2f > ch / 2f) {
            (by - estimatedMenuPx - gap).coerceAtLeast(gap)
        } else {
            (by + sizePx + gap).coerceAtMost((ch - estimatedMenuPx - gap).coerceAtLeast(gap))
        }
        Surface(
            modifier = Modifier
                .offset { IntOffset(menuX.roundToInt(), menuY.roundToInt()) }
                .width(menuWidth)
                .heightIn(max = (with(density) { ch.toDp() } - 16.dp).coerceAtLeast(120.dp))
                .zIndex(29f)
                .testTag("graphics_menu"),
            color = RustyPalette.Surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 10.dp,
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
                ControlRow(if (fullscreen) "Floating window" else "Fullscreen", "graphics_mode_toggle") {
                    menuOpen = false
                    onToggleMode()
                }
                ControlRow("Stop", "graphics_stop", enabled = phase == GraphicsPhase.RUNNING) {
                    menuOpen = false
                    onStop()
                }
                ControlRow(
                    "Restart",
                    "graphics_restart",
                    enabled = canRestart && phase != GraphicsPhase.BUILDING && phase != GraphicsPhase.IDLE,
                ) {
                    menuOpen = false
                    onRestart()
                }
                ControlRow(
                    "Screenshot",
                    "graphics_screenshot",
                    enabled = (phase == GraphicsPhase.RUNNING || phase == GraphicsPhase.STOPPED) && !minimized,
                ) {
                    menuOpen = false
                    onScreenshot()
                }
                ControlRow("FPS / frame time: ${if (fpsOverlay) "On" else "Off"}", "graphics_fps_toggle") {
                    menuOpen = false
                    onToggleFps()
                }
                ControlRow(
                    "Change orientation",
                    "graphics_orientation_toggle",
                ) {
                    menuOpen = false
                    onToggleOrientation()
                }
            }
        }
    }
}

@Composable
private fun FpsOverlay(stats: JSONObject?, modifier: Modifier = Modifier) {
    val fps = stats?.optDouble("fps", Double.NaN) ?: Double.NaN
    val render = stats?.optJSONObject("render")
    val interval = stats?.optJSONObject("interval")
    val avgFrame = render?.optDouble("avgMs", Double.NaN) ?: Double.NaN
    val p90 = interval?.optDouble("p90Ms", Double.NaN) ?: Double.NaN
    val text = when {
        stats == null -> "FPS — waiting for frames"
        else -> buildString {
            if (!fps.isNaN()) append(String.format(Locale.US, "%.1f FPS", fps))
            if (!avgFrame.isNaN()) {
                if (isNotEmpty()) append(" · ")
                append(String.format(Locale.US, "frame %.2f ms", avgFrame))
            }
            if (!p90.isNaN()) {
                if (isNotEmpty()) append(" · ")
                append(String.format(Locale.US, "p90 %.2f ms", p90))
            }
        }.ifEmpty { "FPS — waiting for frames" }
    }
    Surface(
        modifier = modifier.testTag("graphics_fps_overlay"),
        color = RustyPalette.Surface.copy(alpha = 0.84f),
        contentColor = RustyPalette.Mint,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun ControlRow(
    label: String,
    tag: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag(tag)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CenterStateCard(
    title: String,
    detail: String?,
    tag: String,
    showSpinner: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .padding(24.dp)
            .width(280.dp)
            .testTag(tag),
        color = RustyPalette.Surface.copy(alpha = 0.94f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showSpinner) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            if (!detail.isNullOrBlank()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun CenterCrashCard(
    message: String,
    onOpenTerminal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .padding(24.dp)
            .width(300.dp)
            .testTag("graphics_crashed_state"),
        color = RustyPalette.Surface.copy(alpha = 0.96f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.program_crashed),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.error,
            )
            Text(stringResource(R.string.the_program_stopped_unexpectedly_open_the),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            SelectionContainer {
                Text(
                    message,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            Button(
                onClick = onOpenTerminal,
                modifier = Modifier.heightIn(min = 48.dp).testTag("graphics_open_terminal"),
            ) {
                Text(stringResource(R.string.open_terminal))
            }
        }
    }
}

private fun phaseLabel(phase: GraphicsPhase): String = when (phase) {
    GraphicsPhase.BUILDING -> "Building"
    GraphicsPhase.RUNNING -> "Running"
    GraphicsPhase.STOPPED -> "Stopped"
    GraphicsPhase.CRASHED -> "Crashed"
    GraphicsPhase.IDLE -> "Idle"
}

@Composable
private fun phaseColor(phase: GraphicsPhase): Color = when (phase) {
    GraphicsPhase.RUNNING -> RustyPalette.Mint
    GraphicsPhase.CRASHED -> MaterialTheme.colorScheme.error
    GraphicsPhase.STOPPED -> RustyPalette.Amber
    else -> MaterialTheme.colorScheme.primary
}
