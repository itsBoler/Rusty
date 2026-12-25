package org.rusty.app.ui

import android.content.Intent
import android.os.Build
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.rusty.app.UiProbe
import org.rusty.app.diagnostics.ResourceStats
import org.rusty.app.mcp.McpAuth
import org.rusty.app.mcp.McpRuntime
import org.rusty.app.mcp.McpTokenStore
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
fun SettingsScreen(onBack: () -> Unit, onOpenMcp: () -> Unit = {}) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val mcpState by McpRuntime.status.state.collectAsState()
    val mcpTestMode by McpRuntime.testMode.collectAsState()
    var mcpEnabled by remember { mutableStateOf(McpRuntime.isEnabled(context)) }
    var mcpToken by remember { mutableStateOf(McpTokenStore.getOrCreate(context)) }
    var mcpPortInput by remember { mutableStateOf(McpRuntime.configuredPort(context).toString()) }
    var showToken by remember { mutableStateOf(false) }
    var mcpNotice by remember { mutableStateOf("") }
    var mcpSetupCommand by remember { mutableStateOf<String?>(null) }
    val provisioner = remember { ToolchainProvisioner(context) }
    val state by provisioner.state.collectAsState()
    val warming by WarmUpState.running.collectAsState()
    var refresh by remember { mutableStateOf(0) }
    var confirm by remember { mutableStateOf<String?>(null) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) provisioner.importBundle(uri)
    }
    DisposableEffect(Unit) {
        UiProbe.setScreen("settings")
        onDispose { }
    }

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
    val stats by produceState<SettingsStats?>(null, refresh, installedPair?.first, state) {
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

    // Live resource sample, only while this screen is composed; always off the UI thread.
    val resources by produceState<ResourceStats.Snapshot?>(null) {
        var prevCpu = Process.getElapsedCpuTime()
        var prevWall = SystemClock.elapsedRealtime()
        while (true) {
            value = withContext(Dispatchers.IO) { ResourceStats.sample(context, prevCpu, prevWall) }
            prevCpu = Process.getElapsedCpuTime()
            prevWall = SystemClock.elapsedRealtime()
            delay(2000)
        }
    }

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
        // installFromZip replaces the toolchain atomically only after download+checksum
        // succeed; do not delete the working toolchain before the new one is ready.
        provisioner.install()
        refreshAll()
    }

    confirm?.let { action ->
        val (title, body) = when (action) {
            "clear" -> "Clear build cache?" to
                "Deletes the shared build cache (${humanBytes(cacheBytes)}). The next graphics build recompiles dependencies once."
            "remove" -> "Remove toolchain?" to
                "Deletes the installed Rust toolchain (${humanBytes(toolchainBytes)}). You will need to download it again (~470 MB)."
            "rotate" -> "Rotate MCP token?" to
                "Generates a new token and restarts the MCP server. All existing clients/sessions stop working until you copy the setup command to ~/.rusty-mcp.env and restart OpenCode."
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
                        "rotate" -> {
                            mcpToken = McpTokenStore.rotate(context)
                            showToken = false
                            val setup = McpAuth.setupCommand(mcpToken)
                            mcpSetupCommand = setup
                            clipboard.setText(AnnotatedString(setup))
                            mcpNotice = "Token rotated — new setup command copied to clipboard and shown below. Paste it in the terminal to update ~/.rusty-mcp.env, then restart OpenCode."
                            if (McpRuntime.isEnabled(context)) McpRuntime.restartService(context)
                        }
                        else -> reinstallToolchain()
                    }
                }) { Text(if (action == "clear") "Clear" else if (action == "remove") "Remove" else if (action == "rotate") "Rotate" else "Reinstall") }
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
            val toolchainBusy = state is ToolchainProvisioner.State.Downloading ||
                state is ToolchainProvisioner.State.Extracting
            Info(
                "Toolchain",
                when {
                    state is ToolchainProvisioner.State.Downloading -> {
                        val s = state as ToolchainProvisioner.State.Downloading
                        val pct = if (s.total > 0) " ${s.bytes * 100 / s.total}%" else ""
                        "downloading$pct — ${s.bytes / (1024 * 1024)} / ${s.total / (1024 * 1024)} MB"
                    }
                    state is ToolchainProvisioner.State.Extracting -> "extracting / importing…"
                    installedPair == null -> "not installed"
                    else -> "rustc $rustVersion"
                },
            )
            (state as? ToolchainProvisioner.State.Failed)?.let {
                Text("Toolchain error: ${it.message}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Info("Toolchain size", if (sizesReady) humanBytes(toolchainBytes) else "calculating…")
            Info("Build cache", if (sizesReady) humanBytes(cacheBytes) else "calculating…")
            Info("Free space", if (sizesReady) humanBytes(freeBytes) else "calculating…")
            resources?.let { r ->
                Info("App memory (main, PSS)", "${r.mainPssKb / 1024} MB")
                Info(
                    "App memory (:gfx, PSS)",
                    r.gfxPssKb?.let { "${it / 1024} MB" } ?: "not running",
                )
                Info(
                    "System memory",
                    "${humanBytes(r.availMemBytes)} free / ${humanBytes(r.totalMemBytes)}" +
                        if (r.lowMemory) " (low)" else "",
                )
                Info("Main-process CPU", "%.0f%% (100%% = one core)".format(r.cpuPercent))
            } ?: Info("Resources", "sampling…")
            Text(
                "PSS = proportional set size; memory is per process (main and :gfx). " +
                    "CPU covers the main process only. Sampled only while Settings is open.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
            Text("AI access (MCP)", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val next = !mcpEnabled
                    mcpEnabled = next
                    mcpNotice = if (next) "Starting MCP server…" else "Stopping MCP server…"
                    McpRuntime.setEnabled(context, next)
                }) { Text(if (mcpEnabled) "Disable AI access (MCP)" else "Enable AI access (MCP)") }
                OutlinedButton(onClick = onOpenMcp) { Text("MCP status / report") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val setup = McpAuth.setupCommand(mcpToken)
                    mcpSetupCommand = setup
                    clipboard.setText(AnnotatedString(setup))
                    mcpNotice = "Setup command copied and shown below — paste it in the Acode Alpine terminal"
                }) { Text("Copy setup command") }
                TextButton(onClick = { confirm = "rotate" }) { Text("Rotate token") }
            }
            if (mcpNotice.isNotEmpty()) {
                Text(mcpNotice, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            mcpSetupCommand?.let { setup ->
                Text(
                    "Setup command (copied to clipboard; paste into the Acode Alpine/Termux terminal):",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SelectionContainer {
                    Text(
                        setup,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
            val portLine = when {
                mcpState.running && mcpState.port != null ->
                    "port ${mcpState.port}" +
                        if (mcpState.reselected) " (fixed ${mcpState.fixedPort} busy; reselected)" else " (fixed ${mcpState.fixedPort})"
                mcpState.starting -> "starting… (fixed port ${mcpState.fixedPort})"
                else -> "not running (fixed port ${mcpState.fixedPort})"
            }
            Info("MCP server", if (mcpState.running) "on" else if (mcpState.starting) "starting" else "off")
            Info("MCP active port", portLine)
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = mcpPortInput,
                    onValueChange = { mcpPortInput = it },
                    label = { Text("MCP port (1024–65535)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = {
                    val parsed = McpRuntime.parsePort(mcpPortInput)
                    if (parsed == null) {
                        mcpNotice = "Invalid port: enter an integer 1024–65535 (default 8765)"
                    } else {
                        McpRuntime.setConfiguredPort(context, parsed)
                        mcpPortInput = parsed.toString()
                        mcpNotice = if (McpRuntime.isEnabled(context)) {
                            "Port set to $parsed — restarting MCP server…"
                        } else {
                            "Port set to $parsed (applies when AI access is enabled)"
                        }
                    }
                }) { Text("Apply port") }
            }
            mcpState.error?.let {
                Text("MCP error: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Column {
                Text(
                    "MCP token: " + if (showToken) mcpToken else "••••••••••••",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { showToken = !showToken }) { Text(if (showToken) "Hide" else "Show") }
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString(mcpToken))
                        mcpNotice = "Token copied"
                    }) { Text("Copy token") }
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("MCP test mode", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Test-only /test/fixture and /test/status endpoints. OFF by default; " +
                            "auto-off when the MCP service or app restarts.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = mcpTestMode,
                    onCheckedChange = { McpRuntime.setTestMode(it) },
                )
            }
            Text(
                "The server listens only on 127.0.0.1. OpenCode 2.5.1 (Acode Alpine/Termux) config: " +
                    "mcp.servers.rusty, type remote, protocol legacy, oauth false, " +
                    "Authorization: Bearer {file:<absolute-token-path>} (or {env:RUSTY_MCP_TOKEN}). " +
                    "See docs/mcp-client-setup.md and docs/mcp/spikes/README.md.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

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
                    enabled = !warming && !toolchainBusy && abi != null,
                ) { Text("Reinstall toolchain") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { importLauncher.launch(arrayOf("*/*")) },
                    enabled = !warming && !toolchainBusy && abi != null,
                ) { Text("Import toolchain") }
                OutlinedButton(
                    onClick = { confirm = "remove" },
                    enabled = !warming && !toolchainBusy && installedPair != null,
                ) { Text("Remove toolchain") }
            }
            Text(
                "Import toolchain installs a .zip bundle you already downloaded (no network; " +
                    "manifest rust version/ABI and layout are verified). Reinstall downloads the " +
                    "bundle via network. Clearing the cache keeps the pinned dependency lock.",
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