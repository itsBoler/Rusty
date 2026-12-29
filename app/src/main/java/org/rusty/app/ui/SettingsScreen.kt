package org.rusty.app.ui

import android.os.Build
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.text.style.TextOverflow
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
import org.rusty.app.projects.BuildCache
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.ToolchainProvisioner
import org.rusty.app.toolchain.WarmUpState

/**
 * Settings: AI access (MCP) controls first, then resources, toolchain/storage and
 * dangerous actions. Heavy reads/sampling stay off the UI thread; resource sampling is
 * isolated to its own card so it never recomposes the whole screen.
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenMcp: () -> Unit = {},
    projects: ProjectManager? = null,
) {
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
    val stats by produceState<SettingsStats?>(null, refresh, installedPair?.first, state) {
        value = withContext(Dispatchers.IO) {
            val projectList = projects?.list() ?: BuildCache.liveProjects(context)
            if (!WarmUpState.running.value) {
                runCatching { BuildCache.cleanOrphanProjectTargets(context.filesDir, projectList) }
            }
            val breakdown = BuildCache.breakdown(context.filesDir, projectList)
            SettingsStats(
                toolchainBytes = installedPair?.second?.installedSizeBytes() ?: 0L,
                breakdown = breakdown,
                freeBytes = StatFs(context.filesDir.absolutePath).availableBytes,
            )
        }
    }
    val sizesReady = stats != null
    val toolchainBytes = stats?.toolchainBytes ?: 0L
    val breakdown = stats?.breakdown
    val cacheBytes = breakdown?.totalBytes ?: 0L
    val freeBytes = stats?.freeBytes ?: 0L
    val lowSpace = sizesReady && freeBytes < REQUIRED_FREE_BYTES

    fun refreshAll() {
        refresh++
    }

    fun clearCache() {
        scope.launch {
            withContext(Dispatchers.IO) { BuildCache.clearAll(context.filesDir) }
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
        provisioner.install()
        refreshAll()
    }

    confirm?.let { action ->
        val (title, body) = when (action) {
            "clear" -> "Clear build cache?" to
                "Deletes all build folders (${humanBytes(cacheBytes)}): shared graphics target, " +
                "standard warm deps, private project targets, analyzer and validation targets. " +
                "Cargo registries are kept for offline builds; the next build recompiles dependencies once."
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

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        RustyTopBar(title = "Settings", onBack = onBack, showAi = true)

        Column(
            Modifier.fillMaxSize().weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = 12.dp, end = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // ---- AI access (MCP) — kept first so status/config controls are immediately visible.
            RustyCard {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("AI access (MCP)", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Localhost-only server for local AI agents.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        RustyBadge(
                            text = if (mcpState.running) "running" else if (mcpState.starting) "starting" else "off",
                            color = if (mcpState.running) RustyPalette.Mint else RustyPalette.Amber,
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                val next = !mcpEnabled
                                mcpEnabled = next
                                mcpNotice = if (next) "Starting MCP server…" else "Stopping MCP server…"
                                McpRuntime.setEnabled(context, next)
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            modifier = Modifier.heightIn(min = 40.dp),
                        ) { Text(if (mcpEnabled) "Disable AI access (MCP)" else "Enable AI access (MCP)", maxLines = 1) }
                        OutlinedButton(
                            onClick = onOpenMcp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            modifier = Modifier.heightIn(min = 40.dp),
                        ) { Text("MCP status / report", maxLines = 1) }
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                val setup = McpAuth.setupCommand(mcpToken)
                                mcpSetupCommand = setup
                                clipboard.setText(AnnotatedString(setup))
                                mcpNotice = "Setup command copied and shown below — paste it in the Acode Alpine terminal"
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            modifier = Modifier.heightIn(min = 40.dp),
                        ) { Text("Copy setup command", maxLines = 1) }
                        TextButton(
                            onClick = { confirm = "rotate" },
                            modifier = Modifier.heightIn(min = 40.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        ) { Text("Rotate token", maxLines = 1) }
                    }
                    if (mcpNotice.isNotEmpty()) {
                        Text(
                            mcpNotice,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    mcpSetupCommand?.let { setup ->
                        Column(
                            Modifier.fillMaxWidth().background(
                                RustyPalette.EditorBackground,
                                MaterialTheme.shapes.small,
                            ).padding(10.dp),
                        ) {
                            Text(
                                "Setup command (copied to clipboard; paste into the Acode Alpine/Termux terminal):",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(4.dp))
                            SelectionContainer {
                                Text(
                                    setup,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = RustyPalette.CodeText,
                                )
                            }
                        }
                    }
                    val portLine = when {
                        mcpState.running && mcpState.port != null ->
                            "port ${mcpState.port}" +
                                if (mcpState.reselected) " (fixed ${mcpState.fixedPort} busy; reselected)" else " (fixed ${mcpState.fixedPort})"
                        mcpState.starting -> "starting… (fixed port ${mcpState.fixedPort})"
                        else -> "not running (fixed port ${mcpState.fixedPort})"
                    }
                    RustyInfoRow("Server", if (mcpState.running) "on" else if (mcpState.starting) "starting" else "off")
                    RustyInfoRow("Active port", portLine)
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
                        OutlinedButton(
                            onClick = {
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
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        ) { Text("Apply port", maxLines = 1) }
                    }
                    mcpState.error?.let {
                        Text("MCP error: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    Column {
                        Text(
                            "MCP token: " + if (showToken) mcpToken else "••••••••••••",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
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
                                    "auto-off on service/app restart.",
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
                        "127.0.0.1 only. Client setup: docs/mcp-client-setup.md; config: mcp.servers.rusty " +
                            "(remote, protocol legacy, oauth false, Bearer via token file/env).",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            ResourceStatsCard(context)

            RustyCard {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RustySectionTitle("Toolchain & storage")
                    val toolchainBusy = state is ToolchainProvisioner.State.Downloading ||
                        state is ToolchainProvisioner.State.Extracting
                    val toolchainText = when {
                        state is ToolchainProvisioner.State.Downloading -> {
                            val s = state as ToolchainProvisioner.State.Downloading
                            val pct = if (s.total > 0) " ${s.bytes * 100 / s.total}%" else ""
                            "downloading$pct — ${s.bytes / (1024 * 1024)} / ${s.total / (1024 * 1024)} MB"
                        }
                        state is ToolchainProvisioner.State.Extracting -> "extracting / importing…"
                        installedPair == null -> "not installed"
                        else -> "rustc $rustVersion"
                    }
                    RustyInfoRow("Toolchain", toolchainText)
                    (state as? ToolchainProvisioner.State.Failed)?.let {
                        Text(
                            "Toolchain error: ${it.message}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    RustyInfoRow("Toolchain size", if (sizesReady) humanBytes(toolchainBytes) else "calculating…")
                    RustyInfoRow("Build cache (all folders)", if (sizesReady) humanBytes(cacheBytes) else "calculating…")
                    if (breakdown != null) {
                        RustyInfoRow("  Shared graphics target", humanBytes(breakdown.sharedBytes))
                        RustyInfoRow("  Standard warm deps", humanBytes(breakdown.standardWarmBytes))
                        val liveCount = breakdown.projectTargets.count { !it.orphan }
                        val orphanCount = breakdown.projectTargets.count { it.orphan }
                        val targetLabel = buildString {
                            append("  Project targets ($liveCount live")
                            if (orphanCount > 0) append(", $orphanCount orphan")
                            append(")")
                        }
                        RustyInfoRow(targetLabel, humanBytes(breakdown.projectTargetsBytes))
                        if (breakdown.analyzerBytes > 0) {
                            RustyInfoRow("  Analyzer target", humanBytes(breakdown.analyzerBytes))
                        }
                        if (breakdown.validationTargetBytes > 0) {
                            RustyInfoRow("  Validation target", humanBytes(breakdown.validationTargetBytes))
                        }
                        if (breakdown.cargoHomeBytes > 0) {
                            RustyInfoRow("Cargo registry (kept offline)", humanBytes(breakdown.cargoHomeBytes))
                        }
                        if (breakdown.validationCargoBytes > 0) {
                            RustyInfoRow("Validation cargo registry", humanBytes(breakdown.validationCargoBytes))
                        }
                    }
                    RustyInfoRow("Free space", if (sizesReady) humanBytes(freeBytes) else "calculating…")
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
                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { confirm = "clear" },
                            enabled = !warming,
                            modifier = Modifier.heightIn(min = 40.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        ) { Text("Clear build cache", maxLines = 1) }
                        OutlinedButton(
                            onClick = { confirm = "reinstall" },
                            enabled = !warming && !toolchainBusy && abi != null,
                            modifier = Modifier.heightIn(min = 40.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        ) { Text("Reinstall toolchain", maxLines = 1) }
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { importLauncher.launch(arrayOf("*/*")) },
                            enabled = !warming && !toolchainBusy && abi != null,
                            modifier = Modifier.heightIn(min = 40.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        ) { Text("Import toolchain", maxLines = 1) }
                        OutlinedButton(
                            onClick = { confirm = "remove" },
                            enabled = !warming && !toolchainBusy && installedPair != null,
                            modifier = Modifier.heightIn(min = 40.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        ) { Text("Remove toolchain", maxLines = 1) }
                    }
                    Text(
                        "Import installs a .zip bundle offline (manifest/layout verified). Reinstall downloads the bundle. " +
                            "Clearing all build folders keeps the pinned dependency lock and Cargo registry for offline rebuilds.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ResourceStatsCard(context: android.content.Context) {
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
    RustyCard {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            RustySectionTitle("Resources", "Live sample only while Settings is open; off the UI thread.")
            val r = resources
            if (r == null) {
                Text("Sampling…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                RustyInfoRow("App memory (main, PSS)", "${r.mainPssKb / 1024} MB")
                RustyInfoRow(
                    "App memory (:gfx, PSS)",
                    r.gfxPssKb?.let { "${it / 1024} MB" } ?: "not running",
                )
                RustyInfoRow(
                    "System memory",
                    "${humanBytes(r.availMemBytes)} free / ${humanBytes(r.totalMemBytes)}" +
                        if (r.lowMemory) " (low)" else "",
                )
                RustyInfoRow("Main-process CPU", "%.0f%% (100%% = one core)".format(r.cpuPercent))
            }
            Text(
                "PSS = proportional set size; memory is per process (main and :gfx). CPU covers the main process only.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private data class SettingsStats(
    val toolchainBytes: Long,
    val breakdown: BuildCache.Breakdown,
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
