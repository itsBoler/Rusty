package org.rusty.app.ui

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.io.File
import org.rusty.app.BuildConfig
import org.rusty.app.diagnostics.DiagnosticsStore
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.WarmUp
import org.rusty.app.toolchain.WarmUpState

/**
 * Release-visible diagnostics: versions, cache key/size, the persisted cache-decision
 * history (across restarts and updates), the last warm-up, and cache management actions.
 */
@Composable
fun DiagnosticsScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var refresh by remember { mutableStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }
    val warming by WarmUpState.running.collectAsState()

    val abi = ToolchainManager.abiFor(Build.SUPPORTED_ABIS.firstOrNull() ?: "")
    val installed = abi?.let {
        ToolchainManager(context.filesDir, it).installedOrNull()
            ?: ToolchainManager(File(context.filesDir, "validation"), it).installedOrNull()
    }
    val rustc = installed?.rustVersion ?: "not installed"
    val profile = ProjectManager.CACHE_PROFILE_KEY
    val cacheKey = installed?.let { ProjectBuilder.cacheKey(it) } ?: "n/a"
    val cacheSize = humanBytes(ProjectBuilder.cacheSizeBytes(context))
    val decisions = remember(refresh) { DiagnosticsStore.readCacheDecisions(context) }
    val lastWarmUp = remember(refresh) { DiagnosticsStore.readWarmUp(context) }
    val fullText = remember(refresh) { DiagnosticsStore.summaryText(context) }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear build cache?") },
            text = { Text("Deletes the shared build cache ($cacheSize). The next build recompiles dependencies (~90 s), then a warm-up runs again.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    ProjectBuilder.targetDir(context).deleteRecursively()
                    DiagnosticsStore.appendCacheDecision(
                        context,
                        cleared = true,
                        oldKey = if (installed != null) cacheKey else null,
                        newKey = if (installed != null) cacheKey else "n/a",
                        reason = "cleared by user (diagnostics)",
                    )
                    installed?.let { WarmUp.run(context, it) }
                    refresh++
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Back") }
            Text("Diagnostics", style = MaterialTheme.typography.titleLarge)
        }
        Text("Status: ${if (warming) "warm-up running…" else "idle"}", style = MaterialTheme.typography.labelSmall)

        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
        ) {
            Info("App version", BuildConfig.VERSION_NAME)
            Info("rustc version", rustc)
            Info("Template profile", profile)
            Info("Cache key", cacheKey)
            Info("Cache size", cacheSize)
            Info("Cache dir", ProjectBuilder.targetDir(context).absolutePath)

            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            Text("Cache decisions (most recent last)", style = MaterialTheme.typography.titleSmall)
            if (decisions.isEmpty()) {
                Text("(none yet)", style = MaterialTheme.typography.bodySmall)
            } else {
                decisions.forEach { d ->
                    val verdict = if (d.cleared) "CLEARED" else "kept"
                    Text(
                        "${DiagnosticsStore.formatTime(d.timestampMs)} [${d.appVersion}] $verdict " +
                            "old=${d.oldKey ?: "none"} -> ${d.newKey} (${d.reason})",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = if (d.cleared) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            Text("Last warm-up", style = MaterialTheme.typography.titleSmall)
            Text(
                lastWarmUp?.let {
                    "${DiagnosticsStore.formatTime(it.timestampMs)} [${it.appVersion}] " +
                        if (it.ok) {
                            "ok in ${it.durationMs} ms (compiled=${it.compiled}, fresh=${it.fresh})"
                        } else {
                            "FAILED in ${it.durationMs} ms — ${it.detail}"
                        }
                } ?: "(none yet)",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = if (lastWarmUp?.ok == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { confirmClear = true }) { Text("Clear build cache") }
            OutlinedButton(onClick = { installed?.let { WarmUp.run(context, it) }; refresh++ }) {
                Text("Retry warm-up")
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(fullText)) }) { Text("Copy diagnostics") }
            OutlinedButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, fullText)
                context.startActivity(Intent.createChooser(send, "Share diagnostics"))
            }) { Text("Share diagnostics") }
        }
    }
}

@Composable
private fun Info(label: String, value: String) {
    Text("$label: $value", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
}

private fun humanBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = listOf("B", "KB", "MB", "GB")
    var v = bytes.toDouble()
    var i = 0
    while (v >= 1024 && i < units.size - 1) {
        v /= 1024
        i++
    }
    return "%.1f %s".format(v, units[i])
}