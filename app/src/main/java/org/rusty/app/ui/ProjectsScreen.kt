package org.rusty.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.rusty.app.UiProbe
import org.rusty.app.benchmark.ColdStartRecorder
import org.rusty.app.compilation.BuildOptions
import org.rusty.app.projects.ProjectImporter
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainProvisioner
import org.rusty.app.toolchain.WarmUpState

/**
 * Home: first-run toolchain onboarding (when needed), then the project list and
 * "New project" with templates. The execution mode follows the project type.
 */
@Composable
fun ProjectsScreen(
    manager: ProjectManager,
    provisioner: ToolchainProvisioner,
    onOpen: (ProjectManager.Project) -> Unit,
    graphicsSdkDir: () -> File? = { null },
    showDeveloperTools: Boolean = false,
    onOpenValidation: () -> Unit = {},
    onOpenDiagnostics: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var projects by remember { mutableStateOf(manager.list()) }
    var recent by remember { mutableStateOf(manager.recent()) }
    var importUri by remember { mutableStateOf<Uri?>(null) }
    var importName by remember { mutableStateOf("") }
    var importError by remember { mutableStateOf<String?>(null) }
    var importNotice by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            importUri = uri
            importName = ProjectImporter.suggestName(context, uri)
            importError = null
            importNotice = null
        }
    }
    var showNew by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var template by remember { mutableStateOf(ProjectManager.Template.TerminalHello) }
    var error by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<ProjectManager.Project?>(null) }
    var renameName by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<ProjectManager.Project?>(null) }
    val toolchain by provisioner.state.collectAsState()
    val warming by WarmUpState.running.collectAsState()
    val warmCompiled by WarmUpState.compiled.collectAsState()
    val isResumed by rememberIsResumed()
    SideEffect {
        UiProbe.setHome(projects.map { it.name })
        ColdStartRecorder.recordHomeReady(context)
    }

    // M2b: refresh the project list/recent chips while Home is visible so AI
    // create/import/delete changes appear without reopening the screen.
    LaunchedEffect(isResumed) {
        if (!isResumed) return@LaunchedEffect
        while (true) {
            val nextProjects = manager.list()
            if (nextProjects != projects) projects = nextProjects
            val nextRecent = manager.recent()
            if (nextRecent != recent) recent = nextRecent
            delay(500)
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Rusty", style = MaterialTheme.typography.headlineMedium)
                Text("Projects", style = MaterialTheme.typography.titleMedium)
            }
            AiActiveIndicator()
            TextButton(onClick = onOpenDiagnostics) { Text("Diagnostics") }
            TextButton(onClick = onOpenSettings) { Text("Settings") }
        }

        ToolchainSection(toolchain, provisioner, showDeveloperTools, onOpenValidation)

        if (warming) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Preparing graphics… (${WarmUpState.progressText(warmCompiled)} crates; first run only)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { WarmUpState.progress(warmCompiled) },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { showNew = true }) { Text("New project") }
            OutlinedButton(onClick = { importLauncher.launch(null) }) { Text("Import project") }
        }

        if (showNew) {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it },
                label = { Text("Project name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ProjectManager.Template.entries.forEach { option ->
                    FilterChip(
                        selected = template == option,
                        onClick = { template = option },
                        label = { Text(option.label) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    try {
                        manager.create(newName, template, graphicsSdkDir())
                        projects = manager.list()
                        newName = ""
                        showNew = false
                        error = null
                    } catch (e: Exception) {
                        error = e.message
                    }
                }) { Text("Create") }
                OutlinedButton(onClick = { showNew = false; error = null }) { Text("Cancel") }
            }
        }

        error?.let {
            Spacer(Modifier.height(4.dp))
            Text("Error: $it", color = MaterialTheme.colorScheme.error)
        }

        renameTarget?.let { target ->
            AlertDialog(
                onDismissRequest = { renameTarget = null },
                title = { Text("Rename project") },
                text = {
                    OutlinedTextField(
                        value = renameName,
                        onValueChange = { renameName = it },
                        label = { Text("Project name") },
                        singleLine = true,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        runCatching { manager.renameProject(target, renameName) }
                            .onSuccess {
                                renameTarget = null
                                projects = manager.list()
                                recent = manager.recent()
                                error = null
                            }
                            .onFailure { error = it.message }
                    }) { Text("Rename") }
                },
                dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } },
            )
        }
        deleteTarget?.let { target ->
            AlertDialog(
                onDismissRequest = { deleteTarget = null },
                title = { Text("Delete ${target.name}?") },
                text = { Text("Deletes the project and its build outputs. This cannot be undone.") },
                confirmButton = {
                    TextButton(onClick = {
                        manager.delete(target)
                        deleteTarget = null
                        projects = manager.list()
                        recent = manager.recent()
                    }) { Text("Delete") }
                },
                dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } },
            )
        }

        importUri?.let { uri ->
            AlertDialog(
                onDismissRequest = { if (!importing) importUri = null },
                title = { Text("Import project") },
                text = {
                    Column {
                        Text(
                            "Imports a copy into Rusty. Edits here do not affect the original " +
                                "folder. Requires Cargo.toml and src/main.rs.",
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = importName,
                            onValueChange = { importName = it },
                            label = { Text("New project name") },
                            singleLine = true,
                        )
                        importError?.let {
                            Spacer(Modifier.height(6.dp))
                            Text("Error: $it", color = MaterialTheme.colorScheme.error)
                        }
                        if (importing) {
                            Spacer(Modifier.height(6.dp))
                            Text("Copying…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                confirmButton = {
                    TextButton(enabled = !importing, onClick = {
                        importing = true
                        importError = null
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    ProjectImporter.importFromTree(
                                        context,
                                        manager.projectsDir,
                                        uri,
                                        importName,
                                    )
                                }
                            }
                            importing = false
                            result.onSuccess { imported ->
                                manager.markOpened(imported.project)
                                projects = manager.list()
                                recent = manager.recent()
                                importUri = null
                                importNotice = buildString {
                                    append("Imported \"${imported.project.name}\" as a copy")
                                    if (imported.warnings.isNotEmpty()) {
                                        append(" — ")
                                        append(imported.warnings.joinToString("; "))
                                    }
                                }
                            }.onFailure {
                                importError = it.message ?: "Import failed"
                            }
                        }
                    }) { Text("Import") }
                },
                dismissButton = {
                    TextButton(enabled = !importing, onClick = { importUri = null }) { Text("Cancel") }
                },
            )
        }

        importNotice?.let {
            Spacer(Modifier.height(4.dp))
            Text(it, style = MaterialTheme.typography.bodySmall)
        }

        if (recent.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("Recent", style = MaterialTheme.typography.titleSmall)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                recent.forEach { project ->
                    OutlinedButton(onClick = {
                        manager.markOpened(project)
                        recent = manager.recent()
                        onOpen(project)
                    }) { Text(project.name) }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        if (projects.isEmpty()) {
            Text("No projects yet. Create one to start writing Rust.")
        } else {
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(projects) { project ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(project.name)
                            Text(
                                if (project.kind == ProjectManager.Kind.Graphics) "wgpu graphics" else "terminal",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            modifier = Modifier.testTag("open_project_${project.name}"),
                            onClick = {
                                manager.markOpened(project)
                                recent = manager.recent()
                                onOpen(project)
                            },
                        ) { Text("Open") }
                            TextButton(onClick = {
                                renameTarget = project
                                renameName = project.name
                            }) { Text("Rename") }
                            TextButton(onClick = { deleteTarget = project }) { Text("Delete") }
                    }
                    HorizontalDivider()
                }
            }
        }

        if (showDeveloperTools) {
            var jobs by remember { mutableStateOf(BuildOptions.jobs) }
            val warmLog by WarmUpState.log.collectAsState()
            val warmFailed by WarmUpState.failed.collectAsState()

            if (warmFailed) {
                TextButton(onClick = { provisioner.warmUp() }) { Text("Developer: retry warm-up") }
            }
            if (warmLog.isNotBlank()) {
                Text(
                    "warm-up: " + warmLog.trim().lines().last(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = {
                BuildOptions.jobs = when (BuildOptions.jobs) {
                    0 -> 1; 1 -> 2; 2 -> 4; 4 -> 6; 6 -> 8; else -> 0
                }
                jobs = BuildOptions.jobs
            }) {
                Text("Build jobs: ${if (jobs == 0) "auto" else jobs.toString()}")
            }
            TextButton(onClick = {
                File(context.filesDir, "rusty/target").deleteRecursively()
            }) { Text("Developer: clear build cache") }
            TextButton(onClick = onOpenValidation) { Text("Developer: Phase 2.5 validation") }
        }
    }
}

@Composable
private fun ToolchainSection(
    state: ToolchainProvisioner.State,
    provisioner: ToolchainProvisioner,
    showDeveloperTools: Boolean,
    onOpenValidation: () -> Unit,
) {
    if (state is ToolchainProvisioner.State.Installed) return

    val busy = state is ToolchainProvisioner.State.Downloading ||
        state is ToolchainProvisioner.State.Extracting

    Spacer(Modifier.height(8.dp))
    Surface(
        Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(Modifier.padding(12.dp)) {
            Text("Rust toolchain", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            when (state) {
                is ToolchainProvisioner.State.Downloading -> {
                    val pct = if (state.total > 0) (state.bytes * 100 / state.total).toInt() else null
                    Text(
                        "Downloading" + (pct?.let { " $it%" } ?: "") +
                            " — ${state.bytes / MB} MB" +
                            if (state.total > 0) " / ${state.total / MB} MB" else "",
                    )
                    Spacer(Modifier.height(4.dp))
                    if (state.total > 0) {
                        LinearProgressIndicator(
                            progress = { (state.bytes.toFloat() / state.total).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                is ToolchainProvisioner.State.Extracting -> {
                    Text("Extracting toolchain…")
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                is ToolchainProvisioner.State.Failed ->
                    Text("Error: ${state.message}", color = MaterialTheme.colorScheme.error)
                else ->
                    Text("Install the Rust toolchain to build and run programs (~470 MB download, ~1.5 GB on disk).")
            }

            Spacer(Modifier.height(8.dp))
            if (provisioner.configured) {
                Button(onClick = { provisioner.install() }, enabled = !busy) {
                    Text(if (state is ToolchainProvisioner.State.Failed) "Retry install" else "Download toolchain")
                }
            } else if (showDeveloperTools) {
                TextButton(onClick = onOpenValidation) {
                    Text("Developer: install via Phase 2.5 validation")
                }
            } else {
                Text(
                    "Toolchain download is not configured in this build.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

private const val MB = 1024 * 1024