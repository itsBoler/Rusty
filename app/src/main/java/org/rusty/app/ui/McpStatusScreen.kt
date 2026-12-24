package org.rusty.app.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import org.rusty.app.BuildConfig
import org.rusty.app.UiProbe
import org.rusty.app.mcp.McpRuntime

/** In-app MCP status/self-test screen (M1): selectable text + Copy report. */
@Composable
fun McpStatusScreen(onBack: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val state by McpRuntime.status.state.collectAsState()
    val sessions by McpRuntime.status.sessions.collectAsState()
    val calls by McpRuntime.status.calls.collectAsState()
    val non2xx by McpRuntime.status.non2xx.collectAsState()
    val auth by McpRuntime.status.auth.collectAsState()
    val activeCalls by McpRuntime.status.activeCalls.collectAsState()
    val abi = remember { Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown" }
    val report = remember(state, sessions, calls, non2xx, auth, activeCalls, abi) {
        McpRuntime.status.reportText(BuildConfig.VERSION_NAME, abi)
    }
    var notice by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf("report") }
    DisposableEffect(Unit) {
        UiProbe.setScreen("mcp")
        onDispose { }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Back") }
            Text("MCP status", style = MaterialTheme.typography.titleLarge)
        }
        Text(
            "Localhost only: 127.0.0.1. The token is never included in this report.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                clipboard.setText(AnnotatedString(report))
                notice = "Report copied to clipboard"
            }) { Text("Copy report") }
            OutlinedButton(onClick = { tab = "report" }) { Text("Report") }
            OutlinedButton(onClick = { tab = "session" }) { Text("Session log") }
        }
        if (notice.isNotEmpty()) {
            Text(notice, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().weight(1f)) {
            SelectionContainer {
                if (tab == "session") {
                    val logText = remember(state, sessions, calls, activeCalls) {
                        buildString {
                            appendLine("Sessions (${sessions.size})")
                            sessions.sortedByDescending { it.lastSeenMs }.forEach { s ->
                                appendLine(
                                    "  - client=${s.clientName} ${s.clientVersion} " +
                                        "id=${s.id.take(8)}… lastSeenMs=${s.lastSeenMs}",
                                )
                            }
                            appendLine()
                            appendLine("Session log — recent tool calls (${calls.size}, newest first)")
                            if (calls.isEmpty()) appendLine("  (none yet)")
                            calls.asReversed().forEach { call ->
                                appendLine(
                                    "  - #${call.id} ${call.timestampMs} ${call.tool} " +
                                        "${if (call.ok) "ok" else "error"} ${call.durationMs}ms " +
                                        "args=${call.argsSummary}" +
                                        (call.error?.let { " error=$it" } ?: ""),
                                )
                            }
                            if (activeCalls.isNotEmpty()) {
                                appendLine()
                                appendLine("Active tool calls: ${activeCalls.joinToString(",")}")
                            }
                        }
                    }
                    Text(
                        logText,
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                } else {
                    Text(
                        report,
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}
