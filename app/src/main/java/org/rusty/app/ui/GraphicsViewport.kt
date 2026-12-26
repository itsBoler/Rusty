package org.rusty.app.ui

import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import org.json.JSONObject

enum class GraphicsPhase { IDLE, BUILDING, RUNNING, STOPPED, CRASHED }

/**
 * Visible graphics viewport UI. Owns a single stable SurfaceView so split/fullscreen,
 * divider drags, resizes and rotation only change its bounds (the `:gfx` service receives
 * resize events) without recreating the view or restarting the user program.
 */
@Composable
fun GraphicsViewportPanel(
    modifier: Modifier,
    phase: GraphicsPhase,
    statusDetail: String?,
    errorMessage: String?,
    outcome: String?,
    stats: JSONObject?,
    fpsOverlay: Boolean,
    fullscreen: Boolean,
    buttonX: Float,
    buttonY: Float,
    orientationLocked: Boolean,
    canRestart: Boolean,
    notice: String?,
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
    onSurfaceViewReady: (SurfaceView?) -> Unit,
) {
    val currentAvailable = rememberUpdatedState(onSurfaceAvailable)
    val currentChanged = rememberUpdatedState(onSurfaceChanged)
    val currentDestroyed = rememberUpdatedState(onSurfaceDestroyed)
    val currentReady = rememberUpdatedState(onSurfaceViewReady)
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { currentReady.value(null) }
    }
    var menuOpen by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }

    LaunchedEffect(menuOpen) {
        if (menuOpen) {
            delay(3500)
            menuOpen = false
        }
    }
    LaunchedEffect(fullscreen, phase) {
        if (fullscreen && phase != GraphicsPhase.RUNNING) menuOpen = false
    }

    BoxWithConstraints(
        modifier = modifier
            .background(Color(0xFF0B0D10))
            .testTag("graphics_viewport"),
    ) {
        val density = LocalDensity.current
        val maxWpx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val maxHpx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val currentButtonX = rememberUpdatedState(buttonX)
        val currentButtonY = rememberUpdatedState(buttonY)
        val currentMoved = rememberUpdatedState(onButtonMoved)
        val buttonSize = 44.dp
        val buttonPx = with(density) { buttonSize.toPx() }
        val buttonOffsetX = ((maxWpx - buttonPx).coerceAtLeast(1f) * buttonX).roundToInt()
        val buttonOffsetY = ((maxHpx - buttonPx).coerceAtLeast(1f) * buttonY).roundToInt()

        AndroidView(
            modifier = Modifier.fillMaxSize().testTag("graphics_surface"),
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    currentReady.value(this)
                    setBackgroundColor(android.graphics.Color.parseColor("#0B0D10"))
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            val frame = holder.surfaceFrame
                            currentAvailable.value(holder.surface, frame.width(), frame.height())
                        }

                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
                            currentChanged.value(w, h)
                        }

                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            currentDestroyed.value()
                        }
                    })
                }
            },
            update = { },
        )

        // Status chip: Building / Running / Stopped / Crashed is always readable.
        val phaseLabel = when (phase) {
            GraphicsPhase.BUILDING -> "Building"
            GraphicsPhase.RUNNING -> "Running"
            GraphicsPhase.STOPPED -> "Stopped"
            GraphicsPhase.CRASHED -> "Crashed"
            GraphicsPhase.IDLE -> "Idle"
        }
        val phaseColor = when (phase) {
            GraphicsPhase.RUNNING -> RustyPalette.Mint
            GraphicsPhase.CRASHED -> MaterialTheme.colorScheme.error
            GraphicsPhase.STOPPED -> RustyPalette.Amber
            else -> MaterialTheme.colorScheme.primary
        }
        Surface(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp)
                .zIndex(2f)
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
                Text("●", style = MaterialTheme.typography.labelSmall, color = phaseColor)
                Text(
                    phaseLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                if (phase == GraphicsPhase.BUILDING && !statusDetail.isNullOrBlank()) {
                    Text(
                        statusDetail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(150.dp),
                    )
                }
            }
        }

        if (fpsOverlay) {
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
                }
            }
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 10.dp, top = 48.dp)
                    .zIndex(2f)
                    .testTag("graphics_fps_overlay"),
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

        if (!notice.isNullOrBlank()) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp)
                    .zIndex(4f)
                    .testTag("graphics_notice"),
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(
                    notice,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }

        when (phase) {
            GraphicsPhase.BUILDING -> CenterStateCard(
                title = "Building",
                detail = statusDetail,
                tag = "graphics_building_state",
                showSpinner = true,
            )
            GraphicsPhase.STOPPED -> CenterStateCard(
                title = "Stopped",
                detail = outcome?.takeIf { it.isNotBlank() && it != "stopped by user" }
                    ?: "Program stopped. Use the controls to restart.",
                tag = "graphics_stopped_state",
            )
            GraphicsPhase.CRASHED -> CenterCrashCard(
                message = errorMessage ?: outcome ?: "Graphics program crashed",
                onOpenTerminal = onOpenTerminal,
            )
            else -> Unit
        }

        if (menuOpen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(5f)
                    .pointerInput(Unit) {
                        detectTapGestures { menuOpen = false }
                    },
            )
        }

        // Draggable floating controls button (fixed size; position remembered).
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset { IntOffset(buttonOffsetX, buttonOffsetY) }
                .size(buttonSize)
                .zIndex(6f)
                .clip(CircleShape)
                .testTag("graphics_controls_button")
                .clickable {
                    if (!dragging) menuOpen = !menuOpen
                }
                .pointerInput(maxWpx, maxHpx) {
                    detectDragGestures(
                        onDragStart = {
                            dragging = true
                            menuOpen = false
                        },
                        onDragEnd = {
                            dragging = false
                            currentMoved.value(currentButtonX.value, currentButtonY.value)
                        },
                        onDragCancel = {
                            dragging = false
                            currentMoved.value(currentButtonX.value, currentButtonY.value)
                        },
                    ) { change, drag ->
                        change.consume()
                        val rangeX = (maxWpx - buttonPx).coerceAtLeast(1f)
                        val rangeY = (maxHpx - buttonPx).coerceAtLeast(1f)
                        val nx = (currentButtonX.value + drag.x / rangeX).coerceIn(0f, 1f)
                        val ny = (currentButtonY.value + drag.y / rangeY).coerceIn(0f, 1f)
                        currentMoved.value(nx, ny)
                    }
                },
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                shape = CircleShape,
                color = RustyPalette.Surface.copy(alpha = 0.92f),
                contentColor = MaterialTheme.colorScheme.primary,
                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)),
                shadowElevation = 6.dp,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        RustyIcons.More,
                        contentDescription = "Graphics controls",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        if (menuOpen) {
            val menuWidth = 212.dp
            val menuWidthPx = with(density) { menuWidth.toPx() }
            val estimatedMenuPx = with(density) { 280.dp.toPx() }
            val gap = with(density) { 8.dp.toPx() }
            val menuX = if (buttonX > 0.5f) {
                (buttonOffsetX - menuWidthPx - gap).coerceAtLeast(gap)
            } else {
                (buttonOffsetX + buttonPx + gap).coerceAtMost((maxWpx - menuWidthPx - gap).coerceAtLeast(gap))
            }
            val placeAbove = buttonY > 0.55f
            val menuY = if (placeAbove) {
                (buttonOffsetY - estimatedMenuPx - gap).coerceAtLeast(gap)
            } else {
                (buttonOffsetY + buttonPx + gap).coerceAtMost((maxHpx - estimatedMenuPx - gap).coerceAtLeast(gap))
            }
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset { IntOffset(menuX.roundToInt(), menuY.roundToInt()) }
                    .width(menuWidth)
                    .heightIn(max = (maxHeight - 16.dp).coerceAtLeast(120.dp))
                    .zIndex(7f)
                    .testTag("graphics_menu"),
                color = RustyPalette.Surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = 10.dp,
            ) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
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
                    ControlRow("Screenshot", "graphics_screenshot", enabled = phase == GraphicsPhase.RUNNING || phase == GraphicsPhase.STOPPED) {
                        menuOpen = false
                        onScreenshot()
                    }
                    ControlRow(
                        "FPS / frame time: ${if (fpsOverlay) "On" else "Off"}",
                        "graphics_fps_toggle",
                    ) {
                        menuOpen = false
                        onToggleFps()
                    }
                    ControlRow(
                        "Orientation lock: ${if (orientationLocked) "On" else "Off"}",
                        "graphics_orientation_toggle",
                    ) {
                        menuOpen = false
                        onToggleOrientation()
                    }
                    ControlRow(
                        if (fullscreen) "Split view" else "Fullscreen",
                        "graphics_mode_toggle",
                    ) {
                        menuOpen = false
                        onToggleMode()
                    }
                }
            }
        }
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
            .height(42.dp)
            .testTag(tag)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            maxLines = 1,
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
) {
    Box(
        modifier = Modifier.fillMaxSize().zIndex(3f),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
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
}

@Composable
private fun CenterCrashCard(message: String, onOpenTerminal: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().zIndex(3f),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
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
                Text(
                    "Crashed",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                SelectionContainer {
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                }
                Button(
                    onClick = onOpenTerminal,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("graphics_open_terminal"),
                ) {
                    Text("Open terminal")
                }
            }
        }
    }
}
