package org.rusty.app.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.rusty.app.UiProbe
import org.rusty.app.mcp.McpRuntime
import org.rusty.app.mcp.McpStatusStore

/**
 * Non-blocking app-wide "AI active" chip: shown while any MCP session made a request in
 * the last 60 s or a tool call is executing. State-only; never focuses or covers the UI.
 */
@Composable
fun AiActiveIndicator(modifier: Modifier = Modifier) {
    val sessions by McpRuntime.status.sessions.collectAsState()
    val activeTools by McpRuntime.status.activeCalls.collectAsState()
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val sessionActive = sessions.any { now - it.lastSeenMs <= McpStatusStore.ACTIVE_SESSION_MS }
    val active = activeTools.isNotEmpty() || sessionActive
    val label = if (activeTools.isNotEmpty()) "● AI active: ${activeTools.last()}" else "● AI active"
    SideEffect { UiProbe.setChip(active, if (active) label else null) }
    DisposableEffect(Unit) { onDispose { UiProbe.setChip(false, null) } }
    if (!active) return
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}
