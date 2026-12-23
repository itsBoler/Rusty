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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.rusty.app.BuildConfig
import org.rusty.app.UiProbe
import org.rusty.app.diagnostics.CrashStore
import org.rusty.app.diagnostics.DiagnosticsStore
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.WarmUp
import org.rusty.app.toolchain.WarmUpState

/**
 * Release-visible diagnostics: versions, the content-derived cache key/size, the persisted
 * cache-decision history (across restarts and updates), the last warm-up, slow builds and
 * cache management actions.
 */
@Composable
fun DiagnosticsScreen(
    onBack: () -> Unit,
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
    val warming by WarmUpState.running.collectAsState()
    val compiledSoFar by WarmUpState.compiled.collectAsState()
    val warmFailed by WarmUpState.failed.collectAsState()
    val warmLog by WarmUpState.log.collectAsState()

    val abi = ToolchainManager.abiFor(Build.SUPPORTED_ABIS.firstOrNull() ?: "")
    val installed = abi?.let {
        ToolchainManager(context.filesDir, it).installedOrNull()
            ?: ToolchainManager(File(context.filesDir, "validation"), it).installedOrNull()
    }
    val rustc = installed?.rustVersion ?: "not installed"
    val profile = ProjectManager.CACHE_PROFILE_KEY
    // Deriving the key hashes the SDK/wrappers and the cache size walks the target tree;
    // both run off the UI thread so opening Diagnostics never janks.
    val stats by produceState<DiagnosticsStats?>(null, refresh, installed) {
        value = if (installed == null) {
            DiagnosticsStats("n/a", "(none)", false, 0L)
        } else {
            withContext(Dispatchers.IO) {
                DiagnosticsStats(
                    cacheKey = ProjectBuilder.cacheKey(context, installed),
                    storedKey = ProjectBuilder.storedKey(context) ?: "(none)",
                    warmPending = ProjectBuilder.needsWarmUp(context, installed),
                    cacheSizeBytes = ProjectBuilder.cacheSizeBytes(context),
                )
            }
        }
    }
    val cacheKey = stats?.cacheKey ?: "calculating…"
    val storedKey = stats?.storedKey ?: "calculating…"
    val warmPendingLabel = stats?.let {
        if (it.warmPending) "yes (will run before the first graphics build)" else "no"
    } ?: "calculating…"
    val cacheSize = stats?.let { humanBytes(it.cacheSizeBytes) } ?: "calculating…"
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
        scope.launch {
            WarmUp.runNow(context, tc, force = force, ignoreBattery = true)
            refresh++
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear build cache?") },
            text = {
                Text(
                    "Deletes the shared build cache ($cacheSize). Dependencies are " +
                        "recompiled once (~90 s) and the warm-up runs again; the pinned " +
                        "dependency lock is kept.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        // Deleting a large cache and warming must never run on the UI thread.
                        withContext(Dispatchers.IO) {
                            ProjectBuilder.targetDir(context).deleteRecursively()
                            DiagnosticsStore.appendCacheDecision(
                                context,
                                cleared = true,
                                oldKey = storedKey,
                                newKey = cacheKey,
                                reason = "cleared by user (diagnostics)",
                            )
                        }
                        installed?.let {
                            WarmUp.runNow(context, it, force = true, ignoreBattery = true)
                        }
                        refresh++
                    }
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
        Text(
            when {
                warming -> "Status: preparing graphics… ${WarmUpState.progressText(compiledSoFar)}"
                warmFailed -> "Status: warm-up FAILED — see the log below"
                else -> "Status: idle"
            },
            style = MaterialTheme.typography.labelSmall,
            color = if (warmFailed && !warming) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
        ) {
            // Only show the warm-up log while it is running or failed; when idle it just
            // repeats the cache/kept info already shown below.
            if (warming || warmFailed) {
                val tail = remember(warmLog, warming, warmFailed) {
                    warmLog.trim().lines().takeLast(3)
                }
                tail.forEach {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = if (warmFailed) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(6.dp))
            }
            Info("App version", BuildConfig.VERSION_NAME)
            Info("rustc version", rustc)
            Info("Template profile", profile)
            Info("Cache key (derived)", cacheKey)
            Info("Cache key (stored)", storedKey)
            Info("Warm-up pending", warmPendingLabel)
            Info("Cache size", cacheSize)
            Info("Cache dir", ProjectBuilder.targetDir(context).absolutePath)
            Info("Dependency lock", ProjectBuilder.graphicsLock(context).absolutePath)
            Hint(
                "The key is derived from real inputs (rustc, profile, SDK sources, the pinned " +
                    "dependency lock, compiler/linker wrappers). \"stored\" is what the last build stamped.",
            )

            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            Text("Cache decisions (most recent last)", style = MaterialTheme.typography.titleSmall)
            Hint(
                "kept = reused; changed = reused artifacts and rebuilt dirty units; " +
                    "CLEARED = the target was wiped. Retry and user clears are recorded too.",
            )
            if (decisions.isEmpty()) {
                Text("(none yet)", style = MaterialTheme.typography.bodySmall)
            } else {
                decisions.forEach { d ->
                    val verdict = DiagnosticsStore.cacheVerdict(d)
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
            Hint(
                "wall = total time; cargo = time inside cargo (excludes waiting for another " +
                    "build). compiled/fresh count unique crates.",
            )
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

            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            Text("Slow builds (compiled > 5, most recent last)", style = MaterialTheme.typography.titleSmall)
            Hint(
                "Builds that compiled more than 5 crates (or any Rusty SDK crate): what was " +
                    "rebuilt, how long it took and why. A normal reuse build has no entry here. " +
                    "A project with extra Cargo.toml crates shows its lock relation to graphics.lock — " +
                    "if it diverges, remove the extra crate or expect those crates to recompile.",
            )
            if (slowBuilds.isEmpty()) {
                Text("(none yet)", style = MaterialTheme.typography.bodySmall)
            } else {
                slowBuilds.forEach { s ->
                    Text(
                        "${DiagnosticsStore.formatTime(s.timestampMs)} [${s.appVersion}] " +
                            "${s.project}${if (s.projectKind.isNotEmpty()) " (${s.projectKind})" else ""}: " +
                            "compiled=${s.compiled} fresh=${s.fresh} wall=${s.durationMs}ms " +
                            "cargo=${s.cargoMs}ms (${s.reason})",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = if (s.compiled > 20) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (s.lockNote.isNotEmpty()) {
                        Text(
                            "  ${s.lockNote}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = if (s.lockNote.contains("diverges")) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    if (s.crates.isNotEmpty()) {
                        Text(
                            "  crates: ${s.crates.joinToString(", ")}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    if (s.sdkTimes.isNotEmpty()) {
                        Text(
                            "  sdk times: ${s.sdkTimes}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    s.dirty.take(6).forEach { line ->
                        Text(
                            "  dirty: $line",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            Text("Last exits / crashes (most recent last)", style = MaterialTheme.typography.titleSmall)
            Hint(
                "How the app or the :gfx process last stopped (Android exit reasons, including " +
                    "signals and low memory) plus uncaught exceptions.",
            )
            if (exits.isEmpty()) {
                Text("(no exits recorded)", style = MaterialTheme.typography.bodySmall)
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
                        color = if (isCrash) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            if (crashes.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text("Uncaught exceptions", style = MaterialTheme.typography.titleSmall)
                Hint("Java/native exceptions captured by Rusty's default exception handler.")
                Text(
                    crashes.trim().lines().takeLast(12).joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { confirmClear = true }, enabled = !warming) {
                Text("Clear build cache")
            }
            OutlinedButton(onClick = { rerunWarmUp(force = true) }, enabled = !warming) {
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

/** One-line explanation under a Diagnostics section heading. */
@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 2.dp),
    )
}

private data class DiagnosticsStats(
    val cacheKey: String,
    val storedKey: String,
    val warmPending: Boolean,
    val cacheSizeBytes: Long,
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