package org.rusty.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.rusty.app.R
import org.rusty.app.UiProbe
import org.rusty.app.mcp.McpRuntime

/**
 * Non-blocking app-wide "AI active" chip with a FIXED reserved slot, so active sessions
 * and changing tool names never shift adjacent navigation/layout. State-only; never
 * requests focus. Ticks only while a session is active and never writes state while
 * inactive (no idle recomposition).
 */
@Composable
fun AiActiveIndicator(modifier: Modifier = Modifier, compact: Boolean = false) {
    val activeTools by McpRuntime.status.activeCalls.collectAsState()
    var sessionActive by remember { mutableStateOf(false) }

    // Poll only the session-active boolean; never write state while unchanged (no idle
    // recomposition, and session-touch bursts don't recompose the UI).
    LaunchedEffect(Unit) {
        while (true) {
            val active = McpRuntime.status.hasActiveSession()
            if (active != sessionActive) sessionActive = active
            delay(if (active) 500 else 1000)
        }
    }
    val active = activeTools.isNotEmpty() || sessionActive
    val label = if (activeTools.isNotEmpty()) "● AI active: ${activeTools.last()}" else "● AI active"
    SideEffect { UiProbe.setChip(active, if (active) label else null) }
    DisposableEffect(Unit) { onDispose { UiProbe.setChip(false, null) } }

    if (compact) {
        // Editor top bar has no room for the full chip: a fixed 28dp slot keeps the title
        // and action icons stable while still showing/semantics-announcing AI activity.
        Box(
            modifier = modifier.width(44.dp).height(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (active) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.semantics { contentDescription = label },
                ) {
                    Text(stringResource(R.string.ai),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
            } else {
                Box(Modifier.size(1.dp))
            }
        }
        return
    }
    Box(
        modifier = modifier.width(156.dp).heightIn(min = 28.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        if (active) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = MaterialTheme.shapes.small,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        } else {
            // Keep the reserved slot empty (same width/height) so nav never jumps.
            Box(Modifier.size(1.dp))
        }
    }
}
