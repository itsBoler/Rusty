package org.rusty.app.ui

import android.os.Build
import android.os.StatFs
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.ToolchainProvisioner
import org.rusty.app.toolchain.WarmUpState

/**
 * Settings (item 3.3): toolchain/cache/free-space sizes, reinstall or remove the toolchain,
 * clear the build cache, and a free-space warning. All destructive actions confirm and run
 * off the UI thread.
 */
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val provisioner = remember { ToolchainProvisioner(context) }
    val state by provisioner.state.collectAsState()
    val warming by WarmUpState.running.collectAsState()
    var refresh by remember { mutableStateOf(0) }
    var confirm by remember { mutableStateOf<String?>(null) }

    val abi = ToolchainManager.abiFor(Build.SUPPORTED_ABIS.firstOrNull() ?: "")
    val production = remember(abi) { abi?.let { ToolchainManager(context.filesDir, it) } }
    val validation = remember(abi) {
        abi?.let { ToolchainManager(File(context.filesDir, "validation"), it) }
    }
    val installedPair = production?.installedOrNull()?.let { it to production }
        ?: validation?.installedOrNull()?.let { it to validation }
    val rustVersion = installedPair?.first?.rustVersion ?: "not installed"
    // Sizes walk the toolchain and the target tree (thousands of files) — never on the UI
    // thread. The screen shows "calculating…" until they are ready.
    val stats by produceState<SettingsStats?>(null, refresh, installedPair?.first) {
        value = withContext(Dispatchers.IO) {
            SettingsStats(
                toolchainBytes = installedPair?.second?.installedSizeBytes() ?: 0L,
                cacheBytes = ProjectBuilder.cacheSizeBytes(context),
                freeBytes = StatFs(context.filesDir.absolutePath).availableBytes,
            )
        }
    }
    val sizesReady = stats != null
    val toolchainBytes = stats?.toolchainBytes ?: 0L
    val cacheBytes = stats?.cacheBytes ?: 0L
    val freeBytes = stats?.freeBytes ?: 0L
    val lowSpace = sizesReady && freeBytes < REQUIRED_FREE_BYTES

    fun refreshAll() {
        refresh++
    }

    fun clearCache() {
        scope.launch {
            withContext(Dispatchers.IO) { ProjectBuilder.targetDir(context).deleteRecursively() }
            refreshAll()
        }
    }

    fun removeToolchain() {
        scope.launch {
            withContext(Dispatchers.IO) {
                production?.uninstall()
                validation?.uninstall()
            }
            provisioner.refresh()
            refreshAll()
        }
    }

    fun reinstallToolchain() {
        scope.launch {
            withContext(Dispatchers.IO) {
                production?.uninstall()
                validation?.uninstall()
            }
            provisioner.install()
            refreshAll()
        }
    }

    confirm?.let { action ->
        val (title, body) = when (action) {
            "clear" -> "Clear build cache?" to
                "Deletes the shared build cache (${humanBytes(cacheBytes)}). The next graphics build recompiles dependencies once."
            "remove" -> "Remove toolchain?" to
                "Deletes the installed Rust toolchain (${humanBytes(toolchainBytes)}). You will need to download it again (~470 MB)."
            else -> "Reinstall toolchain?" to
                "Deletes the installed toolchain and downloads it again (~470 MB). The build cache is kept."
        }
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = {
                TextButton(onClick = {
                    val a = action
                    confirm = null
                    when (a) {
                        "clear" -> clearCache()
                        "remove" -> removeToolchain()
                        else -> reinstallToolchain()
                    }
                }) { Text(if (action == "clear") "Clear" else if (action == "remove") "Remove" else "Reinstall") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Back") }
            Text("Settings", style = MaterialTheme.typography.titleLarge)
        }

        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
            Info("Toolchain", if (installedPair == null) "not installed" else "rustc $rustVersion")
            Info("Toolchain size", if (sizesReady) humanBytes(toolchainBytes) else "calculating…")
            Info("Build cache", if (sizesReady) humanBytes(cacheBytes) else "calculating…")
            Info("Free space", if (sizesReady) humanBytes(freeBytes) else "calculating…")
            if (lowSpace) {
                Text(
                    "Low storage: a toolchain install needs about 2.5 GB free.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (warming) {
                Text(
                    "A build/warm-up is running; cache and toolchain actions are disabled.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            Text("Actions", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { confirm = "clear" },
                    enabled = !warming,
                ) { Text("Clear build cache") }
                OutlinedButton(
                    onClick = { confirm = "reinstall" },
                    enabled = !warming && abi != null,
                ) { Text("Reinstall toolchain") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { confirm = "remove" },
                    enabled = !warming && installedPair != null,
                ) { Text("Remove toolchain") }
            }
            Text(
                "Reinstall/remove need a network connection for the toolchain download. " +
                    "Clearing the cache keeps the pinned dependency lock.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Info(label: String, value: String) {
    Text("$label: $value", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
}

private data class SettingsStats(
    val toolchainBytes: Long,
    val cacheBytes: Long,
    val freeBytes: Long,
)

private const val REQUIRED_FREE_BYTES = 2_500_000_000L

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