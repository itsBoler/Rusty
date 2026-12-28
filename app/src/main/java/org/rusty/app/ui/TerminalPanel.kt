package org.rusty.app.ui

import android.content.Context
import android.graphics.Typeface
import android.text.Selection
import android.text.Spannable
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CoroutineScope
import com.termux.view.TerminalView
import org.rusty.app.compilation.Diagnostic
import org.rusty.app.projects.AiLogStore
import org.rusty.app.terminal.RustyTerminalSession

private val TerminalBg = RustyPalette.EditorBackground
private val TerminalText = RustyPalette.CodeText
private val TerminalMuted = RustyPalette.CodeMuted
private val AiLogBg = 0xFF0B0D10.toInt()
private val AiLogText = 0xFFE6E8EC.toInt()
private val AiLogMuted = 0xFF8C95A3.toInt()

@Composable
fun TerminalCollapsedBar(
    status: String,
    line: Int,
    column: Int,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
    error: Boolean = false,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .testTag("terminal_collapsed")
            .clickable(onClick = onExpand),
        color = RustyPalette.Surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                RustyIcons.ChevronUp,
                contentDescription = "Expand terminal",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Text(
                "Terminal · $status",
                style = MaterialTheme.typography.labelMedium,
                color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                "Ln $line, Col $column",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun TerminalExpandedPanel(
    modifier: Modifier,
    session: RustyTerminalSession?,
    activeTab: String,
    onTabSelected: (String) -> Unit,
    aiLogStore: AiLogStore,
    projectName: String,
    status: String,
    aiSeenLen: Int,
    onAiSeen: (Int) -> Unit,
    dragState: DraggableState,
    onDragStopped: suspend CoroutineScope.(Float) -> Unit,
    maximized: Boolean,
    onCopy: () -> Unit,
    onAiSelectionChanged: (String?) -> Unit,
    onClear: () -> Unit,
    onMaximize: () -> Unit,
    diagnostics: List<Diagnostic>,
    onDiagnosticClick: (Diagnostic) -> Unit,
    onTerminalFocus: (Boolean) -> Unit,
    onTerminalLineTap: (String) -> Boolean,
    modifierExtra: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("terminal_panel"),
        color = TerminalBg,
        contentColor = TerminalText,
        shape = if (maximized) RoundedCornerShape(0.dp) else RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.fillMaxSize()) {
            // Drag handle (fixed 12dp) + header row. Tapping the handle/header never
            // changes the height; only an explicit drag does.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(12.dp)
                    .draggable(
                        state = dragState,
                        orientation = Orientation.Vertical,
                        onDragStopped = onDragStopped,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .width(34.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.outline),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .draggable(
                        state = dragState,
                        orientation = Orientation.Vertical,
                        onDragStopped = onDragStopped,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TerminalTabLabel("Terminal", activeTab == "terminal", Modifier.testTag("terminal_tab_terminal")) {
                    onTabSelected("terminal")
                }
                AiLogTabLabel(
                    aiLogStore = aiLogStore,
                    projectName = projectName,
                    aiSeenLen = aiSeenLen,
                    active = activeTab == "ai",
                    onClick = { onTabSelected("ai") },
                )
                Box(Modifier.weight(1f))
                IconButton(onClick = onCopy, modifier = Modifier.size(44.dp).testTag("terminal_copy")) {
                    Icon(RustyIcons.Copy, contentDescription = "Copy terminal", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onClear, modifier = Modifier.size(44.dp).testTag("terminal_clear")) {
                    Icon(RustyIcons.Trash, contentDescription = "Clear terminal", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onMaximize, modifier = Modifier.size(44.dp).testTag("terminal_maximize")) {
                    Icon(
                        if (maximized) RustyIcons.Minimize else RustyIcons.Maximize,
                        contentDescription = if (maximized) "Restore terminal" else "Maximize terminal",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (status.isNotEmpty()) {
                Text(
                    status,
                    style = MaterialTheme.typography.labelSmall,
                    color = TerminalMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp)
                        .testTag("terminal_status"),
                )
            }
            if (activeTab == "ai") {
                AiLogContent(
                    aiLogStore = aiLogStore,
                    projectName = projectName,
                    onSeen = onAiSeen,
                    onSelectionChanged = onAiSelectionChanged,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            } else {
                Box(Modifier.weight(1f).fillMaxWidth().background(TerminalBg)) {
                    if (session != null) {
                        TerminalViewHost(
                            session = session,
                            modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 2.dp).testTag("terminal_view"),
                            onFocusChanged = onTerminalFocus,
                            onLineTap = onTerminalLineTap,
                        )
                    } else {
                        Text(
                            "Starting terminal…",
                            color = TerminalMuted,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                    if (diagnostics.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .padding(4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            diagnostics.take(3).forEachIndexed { index, diag ->
                                val isError = diag.level == "error" || diag.level == "failure"
                                Surface(
                                    color = if (isError) MaterialTheme.colorScheme.errorContainer else RustyPalette.SurfaceHigh,
                                    contentColor = if (isError) MaterialTheme.colorScheme.onErrorContainer else TerminalMuted,
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("terminal_diagnostic_$index")
                                        .clickable(enabled = diag.line != null) { onDiagnosticClick(diag) },
                                ) {
                                    Text(
                                        diag.render(),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TerminalTabLabel(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .height(44.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onSurface else TerminalMuted,
        )
        if (selected) {
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .width(40.dp)
                    .height(2.dp)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

@Composable
private fun AiLogTabLabel(
    aiLogStore: AiLogStore,
    projectName: String,
    aiSeenLen: Int,
    active: Boolean,
    onClick: () -> Unit,
) {
    val logs by aiLogStore.logs.collectAsState()
    val unread = logs[projectName].orEmpty().length > aiSeenLen && !active
    Row(
        modifier = Modifier
            .height(44.dp)
            .testTag("terminal_tab_ai_log")
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "AI log",
            style = MaterialTheme.typography.labelLarge,
            color = if (active) MaterialTheme.colorScheme.onSurface else TerminalMuted,
        )
        if (unread) {
            Box(
                Modifier.size(6.dp).clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

@Composable
private fun AiLogContent(
    aiLogStore: AiLogStore,
    projectName: String,
    onSeen: (Int) -> Unit,
    onSelectionChanged: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val logs by aiLogStore.logs.collectAsState()
    val text = logs[projectName].orEmpty()
    val seen = rememberUpdatedState(onSeen)
    LaunchedEffect(text) { seen.value.invoke(text.length) }
    AiLogView(text, onSelectionChanged, modifier)
}

/** Selectable read-only log TextView that reports the current selection text. */
private class SelectableLogTextView(context: Context) : TextView(context) {
    var onSelectionTextChanged: ((String?) -> Unit)? = null
    var suppressSelectionCallback = false
    private var lastNotified: String? = null

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (!suppressSelectionCallback) notifySelection(selStart, selEnd)
    }

    fun notifyCurrentSelection() = notifySelection(selectionStart, selectionEnd)

    fun resetNotifiedSelection() {
        lastNotified = null
    }

    private fun notifySelection(selStart: Int, selEnd: Int) {
        val content = text?.toString().orEmpty()
        val start = minOf(selStart, selEnd).coerceIn(0, content.length)
        val end = maxOf(selStart, selEnd).coerceIn(0, content.length)
        val selected = if (start == end) null else content.substring(start, end).ifEmpty { null }
        if (selected != lastNotified) {
            lastNotified = selected
            onSelectionTextChanged?.invoke(selected)
        }
    }
}

@Composable
private fun AiLogView(
    text: String,
    onSelectionChanged: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val placeholder = "AI builds and runs appear here (read-only)."
    val display = text.ifEmpty { placeholder }
    val callback = rememberUpdatedState(onSelectionChanged)
    val holder = remember { arrayOfNulls<SelectableLogTextView>(1) }
    DisposableEffect(Unit) {
        onDispose {
            holder[0]?.onSelectionTextChanged = null
            holder[0] = null
        }
    }
    AndroidView(
        modifier = modifier
            .background(TerminalBg)
            .testTag("ai_log_view"),
        factory = { ctx ->
            val density = ctx.resources.displayMetrics.scaledDensity
            val pad = (10f * density).toInt()
            val tv = SelectableLogTextView(ctx).apply {
                tag = "ai_log_text"
                setTextIsSelectable(true)
                typeface = Typeface.MONOSPACE
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setLineSpacing(0f, 1.15f)
                setTextColor(AiLogText)
                setBackgroundColor(AiLogBg)
                setPadding(pad, pad, pad, pad)
                onSelectionTextChanged = { selected -> callback.value(selected) }
            }
            holder[0] = tv
            ScrollView(ctx).apply {
                isFillViewport = true
                setBackgroundColor(AiLogBg)
                addView(
                    tv,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
        },
        update = { view ->
            val scroll = view as ScrollView
            val tv = scroll.getChildAt(0) as SelectableLogTextView
            tv.setTextColor(if (text.isEmpty()) AiLogMuted else AiLogText)
            val current = tv.text?.toString().orEmpty()
            val selStart = tv.selectionStart
            val selEnd = tv.selectionEnd
            val hadSelection = selStart >= 0 && selEnd >= 0 && selStart != selEnd
            if (current != display) {
                tv.suppressSelectionCallback = true
                if (tv.text.isNullOrEmpty() && display.isNotEmpty()) tv.resetNotifiedSelection()
                tv.setText(display, TextView.BufferType.SPANNABLE)
                val textBuffer = tv.text as? Spannable
                if (textBuffer != null) {
                    if (hadSelection) {
                        val start = minOf(selStart, selEnd).coerceIn(0, display.length)
                        val end = maxOf(selStart, selEnd).coerceIn(0, display.length)
                        Selection.setSelection(textBuffer, start, end)
                    } else {
                        Selection.setSelection(textBuffer, 0, 0)
                    }
                }
                tv.suppressSelectionCallback = false
                tv.notifyCurrentSelection()
            }
            val selectionActive = tv.selectionStart >= 0 && tv.selectionEnd >= 0 &&
                tv.selectionStart != tv.selectionEnd
            if (text.isNotEmpty() && !selectionActive) {
                scroll.post { scroll.scrollTo(0, maxOf(0, tv.height - scroll.height)) }
            }
        },
    )
}

@Composable
private fun TerminalViewHost(
    session: RustyTerminalSession,
    modifier: Modifier,
    onFocusChanged: (Boolean) -> Unit,
    onLineTap: (String) -> Boolean,
) {
    val currentFocus = rememberUpdatedState(onFocusChanged)
    val currentTap = rememberUpdatedState(onLineTap)
    key(session) {
        val holder = androidx.compose.runtime.remember { arrayOfNulls<TerminalView>(1) }
        DisposableEffect(session) {
            session.onFocusChanged = { currentFocus.value(it) }
            session.onLineTap = { line -> currentTap.value(line) }
            onDispose {
                session.onFocusChanged = null
                session.onLineTap = null
                holder[0]?.let { session.detach(it) }
            }
        }
        AndroidView(
            modifier = modifier,
            factory = { ctx ->
                TerminalView(ctx, null).also { view ->
                    holder[0] = view
                    session.attach(view)
                }
            },
            update = { },
        )
    }
}

@Composable
fun TerminalAccessoryRow(
    ctrlOn: Boolean,
    onEsc: () -> Unit,
    onTab: () -> Unit,
    onCtrl: () -> Unit,
    onCtrlC: () -> Unit,
    onLeft: () -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onRight: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("terminal_accessory"),
        color = RustyPalette.Surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            TerminalKey("Esc", Modifier.testTag("terminal_key_esc"), onEsc)
            TerminalKey("Tab", Modifier.testTag("terminal_key_tab"), onTab)
            TerminalKey(
                "Ctrl",
                Modifier.testTag("terminal_key_ctrl"),
                onCtrl,
                highlighted = ctrlOn,
            )
            TerminalKey("⌃C", Modifier.testTag("terminal_key_ctrl_c"), onCtrlC)
            TerminalKey("←", Modifier.testTag("terminal_key_left"), onLeft)
            TerminalKey("↑", Modifier.testTag("terminal_key_up"), onUp)
            TerminalKey("↓", Modifier.testTag("terminal_key_down"), onDown)
            TerminalKey("→", Modifier.testTag("terminal_key_right"), onRight)
        }
    }
}

@Composable
private fun TerminalKey(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    highlighted: Boolean = false,
) {
    Box(
        modifier = modifier
            .height(44.dp)
            .widthIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = if (highlighted) MaterialTheme.colorScheme.primaryContainer else RustyPalette.SurfaceHigh,
            contentColor = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxHeight(),
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, maxLines = 1)
            }
        }
    }
}
