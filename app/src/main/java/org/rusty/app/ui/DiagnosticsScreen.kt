package org.rusty.app.ui

import android.content.Intent
import android.os.Build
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.rusty.app.BuildConfig
import org.rusty.app.UiProbe
import org.rusty.app.diagnostics.CrashStore
import org.rusty.app.diagnostics.DiagnosticsStore
import org.rusty.app.projects.BuildCache
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.WarmUp
import org.rusty.app.toolchain.WarmUpState

@Composable
fun DiagnosticsScreen(
    onBack: () -> Unit,
    projects: ProjectManager? = null,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        UiProbe.setScreen("diagnostics")
        onDispose { }
    }
    var refresh by remember { mutableStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }

    val abi = ToolchainManager.abiFor(Build.SUPPORTED_ABIS.firstOrNull() ?: "")
    val installed = abi?.let {
        ToolchainManager(context.filesDir, it).installedOrNull()
            ?: ToolchainManager(File(context.filesDir, "validation"), it).installedOrNull()
    }
    val rustc = installed?.rustVersion ?: "not installed"
    val profile = ProjectManager.CACHE_PROFILE_KEY
    val stats by produceState<DiagnosticsStats?>(null, refresh, installed) {
        value = withContext(Dispatchers.IO) {
            val projectList = projects?.list() ?: BuildCache.liveProjects(context)
            if (!WarmUpState.running.value) {
                runCatching { BuildCache.cleanOrphanProjectTargets(context.filesDir, projectList) }
            }
            val breakdown = BuildCache.breakdown(context.filesDir, projectList)
            if (installed == null) {
                DiagnosticsStats("n/a", "(none)", false, breakdown)
            } else {
                DiagnosticsStats(
                    cacheKey = ProjectBuilder.cacheKey(context, installed),
                    storedKey = ProjectBuilder.storedKey(context) ?: "(none)",
                    warmPending = ProjectBuilder.needsWarmUp(context, installed),
                    breakdown = breakdown,
                )
            }
        }
    }
    val cacheKey = stats?.cacheKey ?: "calculating…"
    val storedKey = stats?.storedKey ?: "calculating…"
    val warmPendingLabel = stats?.let {
        if (it.warmPending) "yes (will run before the first graphics build)" else "no"
    } ?: "calculating…"
    val breakdown = stats?.breakdown
    val cacheSize = breakdown?.let { humanBytes(it.totalBytes) } ?: "calculating…"
    val decisions = remember(refresh) { DiagnosticsStore.readCacheDecisions(context) }
    val lastWarmUp = remember(refresh) { DiagnosticsStore.readWarmUp(context) }
    val slowBuilds = remember(refresh) { DiagnosticsStore.readSlowBuilds(context) }
    val exits = remember(refresh) { CrashStore.readExits(context) }
    val crashes = remember(refresh) { CrashStore.readCrashes(context) }
    val fullText = remember(refresh) {
        DiagnosticsStore.summaryText(context) + "\n" + CrashStore.summaryText(context)
    }

    fun rerunWarmUp(force: Boolean) {
        val tc = installed ?: return
        // Process-level background scope: closing Diagnostics must not cancel the build.
        WarmUp.run(context, tc, force = force, ignoreBattery = true)
    }

    val warming by WarmUpState.running.collectAsState()
    var wasWarming by remember { mutableStateOf(false) }
    LaunchedEffect(warming) {
        if (wasWarming && !warming) refresh++
        wasWarming = warming
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear build cache?") },
            text = {
                Text(
                    "Deletes all build folders ($cacheSize): shared graphics target, standard " +
                        "warm deps, private project targets, analyzer and validation targets. " +
                        "Cargo registries are kept for offline rebuilds; dependencies are " +
                        "recompiled once and the warm-up runs again.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    val tc = installed
                    if (tc != null) {
                        WarmUp.run(
                            context,
                            tc,
                            force = true,
                            ignoreBattery = true,
                            preWork = {
                                withContext(Dispatchers.IO) {
                                    BuildCache.clearAll(context.filesDir)
                                    DiagnosticsStore.appendCacheDecision(
                                        context,
                                        cleared = true,
                                        oldKey = storedKey,
                                        newKey = cacheKey,
                                        reason = "cleared by user (diagnostics)",
                                    )
                                }
                            },
                        )
                    } else {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                BuildCache.clearAll(context.filesDir)
                            }
                            refresh++
                        }
                    }
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        RustyTopBar(title = "Diagnostics", subtitle = "Build cache, warm-up and crash history", onBack = onBack, showAi = true)
        Column(
            Modifier.fillMaxSize().weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = 12.dp, end = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            WarmUpStatusCard()

            RustyCard {
                Column(Modifier.padding(14.dp)) {
                    RustySectionTitle("Environment")
                    RustyInfoRow("App version", BuildConfig.VERSION_NAME)
                    RustyInfoRow("rustc version", rustc)
                    RustyInfoRow("Template profile", profile, mono = true)
                    RustyInfoRow("Cache key (derived)", cacheKey, mono = true)
                    RustyInfoRow("Cache key (stored)", storedKey, mono = true)
                    RustyInfoRow("Warm-up pending", warmPendingLabel)
                    RustyInfoRow("Build cache (all folders)", cacheSize)
                    breakdown?.let { b ->
                        RustyInfoRow("  Shared graphics target", humanBytes(b.sharedBytes))
                        RustyInfoRow("  Standard warm deps", humanBytes(b.standardWarmBytes))
                        val live = b.projectTargets.count { !it.orphan }
                        val orphan = b.projectTargets.count { it.orphan }
                        RustyInfoRow(
                            "  Project targets ($live live, $orphan orphan)",
                            humanBytes(b.projectTargetsBytes),
                        )
                        RustyInfoRow("  Analyzer target", humanBytes(b.analyzerBytes))
                        RustyInfoRow("  Validation target", humanBytes(b.validationTargetBytes))
                        RustyInfoRow("Cargo registry (kept offline)", humanBytes(b.cargoHomeBytes))
                        if (b.validationCargoBytes > 0) {
                            RustyInfoRow("Validation cargo registry", humanBytes(b.validationCargoBytes))
                        }
                    }
                    RustyInfoRow("Shared cache dir", BuildCache.sharedTargetDir(context.filesDir).absolutePath, mono = true)
                    RustyInfoRow("Standard warm dir", ProjectBuilder.standardWarmDir(context.filesDir).absolutePath, mono = true)
                    RustyInfoRow("Project targets dir", BuildCache.projectTargetsDir(context.filesDir).absolutePath, mono = true)
                    RustyInfoRow("Dependency lock", ProjectBuilder.graphicsLock(context).absolutePath, mono = true)
                    Text(
                        "The key derives from real inputs (rustc, profile, SDK sources, pinned lock, wrappers). " +
                            "\"stored\" is what the last build stamped.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }

            breakdown?.let { b ->
                if (b.projectTargets.isNotEmpty()) {
                    RustyCard {
                        Column(Modifier.padding(14.dp)) {
                            RustySectionTitle(
                                "Project build targets",
                                "Private target dirs; orphan entries are removed when this screen opens.",
                            )
                            b.projectTargets.forEach { t ->
                                RustyInfoRow(
                                    if (t.projectName != null) "${t.projectName} (${t.id.take(8)}…)"
                                    else "orphan ${t.id.take(8)}…",
                                    humanBytes(t.bytes),
                                )
                            }
                        }
                    }
                }
            }

            RustyCard {
                Column(Modifier.padding(14.dp)) {
                    RustySectionTitle(
                        "Cache decisions",
                        "kept = reused; changed = dirty units rebuilt; CLEARED = target wiped.",
                    )
                    if (decisions.isEmpty()) {
                        Text("(none yet)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        decisions.forEach { d ->
                            val verdict = DiagnosticsStore.cacheVerdict(d)
                            Text(
                                "${DiagnosticsStore.formatTime(d.timestampMs)} [${d.appVersion}] $verdict " +
                                    "old=${d.oldKey ?: "none"} -> ${d.newKey} (${d.reason})",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = if (d.cleared) MaterialTheme.colorScheme.error else RustyPalette.CodeMuted,
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            RustyCard {
                Column(Modifier.padding(14.dp)) {
                    RustySectionTitle("Last warm-up", "wall = total; cargo = inside cargo (excludes lock wait).")
                    Text(
                        lastWarmUp?.let {
                            "${DiagnosticsStore.formatTime(it.timestampMs)} [${it.appVersion}] " +
                                if (it.ok) {
                                    "ok: wall ${it.durationMs} ms, cargo ${it.cargoMs} ms " +
                                        "(compiled=${it.compiled}, fresh=${it.fresh})"
                                } else {
                                    "FAILED: wall ${it.durationMs} ms — ${it.detail}"
                                }
                        } ?: "(none yet)",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = if (lastWarmUp?.ok == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            RustyCard {
                Column(Modifier.padding(14.dp)) {
                    RustySectionTitle(
                        "Slow builds",
                        "Compiled > 5 crates (or any Rusty SDK crate): what rebuilt, how long and why.",
                    )
                    if (slowBuilds.isEmpty()) {
                        Text("(none yet)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        slowBuilds.forEach { s ->
                            Text(
                                "${DiagnosticsStore.formatTime(s.timestampMs)} [${s.appVersion}] " +
                                    "${s.project}${if (s.projectKind.isNotEmpty()) " (${s.projectKind})" else ""}: " +
                                    "compiled=${s.compiled} fresh=${s.fresh} wall=${s.durationMs}ms " +
                                    "cargo=${s.cargoMs}ms (${s.reason})",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = if (s.compiled > 20) MaterialTheme.colorScheme.error else RustyPalette.CodeMuted,
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                            if (s.lockNote.isNotEmpty()) {
                                Text(
                                    "  ${s.lockNote}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (s.lockNote.contains("diverges")) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        RustyPalette.CodeMuted
                                    },
                                )
                            }
                            if (s.crates.isNotEmpty()) {
                                Text(
                                    "  crates: ${s.crates.joinToString(", ")}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = RustyPalette.CodeMuted,
                                )
                            }
                            if (s.sdkTimes.isNotEmpty()) {
                                Text(
                                    "  sdk times: ${s.sdkTimes}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = RustyPalette.CodeMuted,
                                )
                            }
                            s.dirty.take(6).forEach { line ->
                                Text(
                                    "  dirty: $line",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = RustyPalette.CodeMuted,
                                )
                            }
                        }
                    }
                }
            }

            RustyCard {
                Column(Modifier.padding(14.dp)) {
                    RustySectionTitle("Last exits / crashes", "Android exit reasons plus uncaught exceptions.")
                    if (exits.isEmpty()) {
                        Text("(no exits recorded)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        exits.takeLast(6).forEach { e ->
                            val isCrash = e.importance < 400 &&
                                (e.reason.contains("crash") || e.reason == "anr")
                            Text(
                                "${DiagnosticsStore.formatTime(e.timestampMs)} ${e.processName} " +
                                    "reason=${CrashStore.exitLabel(e)} status=${e.status} importance=${e.importance}" +
                                    if (e.description.isNotEmpty()) " — ${e.description}" else "",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = if (isCrash) MaterialTheme.colorScheme.error else RustyPalette.CodeMuted,
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                    }
                    if (crashes.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text("Uncaught exceptions", style = MaterialTheme.typography.titleSmall)
                        Text(
                            crashes.trim().lines().takeLast(12).joinToString("\n"),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }

            RustyCard {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RustySectionTitle("Actions")
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { confirmClear = true },
                            modifier = Modifier.heightIn(min = 40.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        ) { Text("Clear build cache", maxLines = 1) }
                        OutlinedButton(
                            onClick = { rerunWarmUp(force = true) },
                            modifier = Modifier.heightIn(min = 40.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        ) { Text("Retry warm-up", maxLines = 1) }
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { clipboard.setText(AnnotatedString(fullText)) },
                            modifier = Modifier.heightIn(min = 40.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        ) { Text("Copy diagnostics", maxLines = 1) }
                        OutlinedButton(
                            onClick = {
                                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, fullText)
                                context.startActivity(Intent.createChooser(send, "Share diagnostics"))
                            },
                            modifier = Modifier.heightIn(min = 40.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        ) { Text("Share diagnostics", maxLines = 1) }
                    }
                }
            }
        }
    }
}

@Composable
private fun WarmUpStatusCard() {
    val running by WarmUpState.running.collectAsState()
    val compiledSoFar by WarmUpState.compiled.collectAsState()
    val warmFailed by WarmUpState.failed.collectAsState()
    val warmLog by WarmUpState.log.collectAsState()
    RustyCard {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Status", style = MaterialTheme.typography.titleMedium)
                RustyBadge(
                    text = when {
                        running -> "preparing graphics"
                        warmFailed -> "warm-up failed"
                        else -> "idle"
                    },
                    color = if (warmFailed && !running) RustyPalette.Danger else if (running) RustyPalette.Amber else RustyPalette.Mint,
                )
            }
            Text(
                when {
                    running -> "Preparing graphics… ${WarmUpState.progressText(compiledSoFar)}"
                    warmFailed -> "Warm-up failed — see log below."
                    else -> "No build or warm-up running."
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (warmFailed && !running) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (running) {
                LinearProgressIndicator(
                    progress = { WarmUpState.progress(compiledSoFar) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (running || warmFailed || warmLog.isNotBlank()) {
                val tail = remember(warmLog, running, warmFailed) {
                    warmLog.trim().lines().takeLast(3)
                }
                if (tail.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().background(
                            RustyPalette.EditorBackground,
                            MaterialTheme.shapes.small,
                        ).padding(8.dp),
                    ) {
                        tail.forEach {
                            Text(
                                it,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = if (warmFailed) MaterialTheme.colorScheme.error else RustyPalette.CodeMuted,
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class DiagnosticsStats(
    val cacheKey: String,
    val storedKey: String,
    val warmPending: Boolean,
    val breakdown: BuildCache.Breakdown,
)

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
