package org.rusty.app.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import org.rusty.app.R
import org.rusty.app.BuildConfig
import org.rusty.app.UiProbe
import org.rusty.app.mcp.McpRuntime

/** In-app MCP status/session log with selectable report and Copy report. */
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

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        RustyTopBar(
            title = "MCP status",
            subtitle = "Localhost only · token never included in reports",
            onBack = onBack,
            showAi = true,
        )
        Column(
            Modifier.fillMaxSize().weight(1f).padding(horizontal = 16.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = {
                        clipboard.setText(AnnotatedString(report))
                        notice = "Report copied to clipboard"
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) { Text(stringResource(R.string.copy_report), maxLines = 2) }
                OutlinedButton(
                    onClick = { tab = "report" },
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) { Text(stringResource(R.string.report), maxLines = 2) }
                OutlinedButton(
                    onClick = { tab = "session" },
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                ) { Text(stringResource(R.string.session_log), maxLines = 2) }
            }
            if (notice.isNotEmpty()) {
                Text(
                    notice,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(4.dp))
            RustyCard(Modifier.fillMaxSize().weight(1f)) {
                Box(
                    Modifier.fillMaxSize().padding(12.dp).background(
                        RustyPalette.EditorBackground,
                        MaterialTheme.shapes.small,
                    ).padding(10.dp),
                ) {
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
                                color = RustyPalette.CodeText,
                            )
                        } else {
                            Text(
                                report,
                                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = RustyPalette.CodeText,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
