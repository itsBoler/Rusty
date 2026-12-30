package org.rusty.app.ui

import android.content.Intent
import android.net.Uri
import android.os.StatFs
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.rusty.app.R
import org.rusty.app.RustyApp
import org.rusty.app.StorageState
import org.rusty.app.UiProbe
import org.rusty.app.benchmark.ColdStartRecorder
import org.rusty.app.compilation.BuildOptions
import org.rusty.app.projects.ProjectImporter
import org.rusty.app.projects.ProjectManager
import org.rusty.app.projects.ProjectsDiskWatcher
import org.rusty.app.storage.StorageAccess
import org.rusty.app.toolchain.SetupCopy
import org.rusty.app.toolchain.ToolchainProvisioner
import org.rusty.app.toolchain.WarmUpState

/**
 * Home: toolchain onboarding, quick actions, recent projects and the project list.
 * A single LazyColumn keeps it responsive with many projects, landscape, keyboard and
 * large font scale; background polling runs on Dispatchers.IO.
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
    val domain = (context.applicationContext as RustyApp).domain
    val storage by domain.storage.collectAsState()
    val toolchainState by provisioner.state.collectAsState()
    val warmRunning by WarmUpState.running.collectAsState()
    val warmFailed by WarmUpState.failed.collectAsState()
    val warmCompiled by WarmUpState.compiled.collectAsState()
    val warmLog by WarmUpState.log.collectAsState()
    val scope = rememberCoroutineScope()
    var projects by remember { mutableStateOf<List<ProjectManager.Project>>(emptyList()) }
    var recent by remember { mutableStateOf<List<ProjectManager.Project>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var importUri by remember { mutableStateOf<Uri?>(null) }
    var importName by remember { mutableStateOf("") }
    var importError by remember { mutableStateOf<String?>(null) }
    var importNotice by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var zipProject by remember { mutableStateOf<ProjectManager.Project?>(null) }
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
    var busyAction by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<ProjectManager.Project?>(null) }
    var renameName by remember { mutableStateOf("") }
    var duplicateTarget by remember { mutableStateOf<ProjectManager.Project?>(null) }
    var duplicateName by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<ProjectManager.Project?>(null) }
    var pendingMeteredDownload by remember { mutableStateOf(false) }
    val zipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val target = zipProject
        zipProject = null
        if (uri != null && target != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val out = context.contentResolver.openOutputStream(uri)
                            ?: throw IllegalStateException("Could not open the selected file")
                        out.use { manager.writeProjectZip(target, it) }
                    }
                }
                result.onSuccess {
                    error = null
                    importNotice = "Exported ${target.name}.zip"
                }.onFailure { error = it.message ?: "Export failed" }
            }
        }
    }
    val isResumed by rememberIsResumed()
    SideEffect {
        UiProbe.setHome(projects.map { it.name })
        ColdStartRecorder.recordHomeReady(context)
    }

    // Keep Home in sync with AI/other apps. One cheap watcher polls the directory
    // fingerprint; ProjectManager.list()/recent() run only after something changes.
    val resumedState = rememberUpdatedState(isResumed)
    val diskWatcher = remember(manager) { ProjectsDiskWatcher(manager) }
    LaunchedEffect(manager) {
        while (true) {
            if (resumedState.value) {
                try {
                    val update = withContext(Dispatchers.IO) { diskWatcher.poll() }
                    if (update != null) {
                        if (update.projects != projects) {
                            if (org.rusty.app.BuildConfig.DEBUG) {
                                android.util.Log.d(
                                    "RustyProjects",
                                    "projects=" + update.projects.map { it.name },
                                )
                            }
                            projects = update.projects
                        }
                        if (update.recent != recent) recent = update.recent
                        if (!loaded) loaded = true
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    if (org.rusty.app.BuildConfig.DEBUG) {
                        android.util.Log.e("RustyProjects", "poll failed", t)
                    }
                }
            }
            delay(500)
        }
    }

    fun reload() {
        scope.launch {
            val snap = withContext(Dispatchers.IO) { manager.list() to manager.recent() }
            projects = snap.first
            recent = snap.second
            loaded = true
        }
    }

    val storagePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        scope.launch {
            withContext(Dispatchers.IO) { domain.refreshStorage() }
            reload()
        }
    }
    val storageSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        scope.launch {
            withContext(Dispatchers.IO) { domain.refreshStorage() }
            reload()
        }
    }
    LaunchedEffect(isResumed) {
        if (isResumed && !domain.storage.value.external) {
            val state = withContext(Dispatchers.IO) { domain.refreshStorage() }
            if (state.external) reload()
        }
    }

    fun grantStorage() {
        val intent = StorageAccess.permissionIntent(context)
        if (intent != null) {
            runCatching { storageSettingsLauncher.launch(intent) }
                .onFailure {
                    runCatching {
                        storageSettingsLauncher.launch(
                            Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
                        )
                    }
                }
        } else if (StorageAccess.needsLegacyPermission(context)) {
            storagePermissionLauncher.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            scope.launch {
                withContext(Dispatchers.IO) { domain.refreshStorage() }
                reload()
            }
        }
    }

    fun requestToolchainDownload() {
        if (ToolchainProvisioner.isMeteredNetwork(context)) {
            pendingMeteredDownload = true
        } else {
            provisioner.install()
        }
    }

    val toolchainInstalled = toolchainState is ToolchainProvisioner.State.Installed
    val showFirstRun = loaded && projects.isEmpty() && (!toolchainInstalled || !storage.external)

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        RustyTopBar(title = "Rusty", subtitle = "Projects", showAi = true)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(onClick = onOpenDiagnostics) { Text(stringResource(R.string.diagnostics)) }
            TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.settings)) }
            Spacer(Modifier.weight(1f))
            Text(
                "${projects.size} project" + if (projects.size == 1) "" else "s",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 8.dp),
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!showFirstRun) {
                item(key = "toolchain") {
                    ToolchainCard(provisioner, showDeveloperTools, onOpenValidation, ::requestToolchainDownload)
                }
                item(key = "warmup") {
                    WarmUpBanner()
                }
            }
            item(key = "actions") {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = { showNew = !showNew; error = null },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(if (showNew) "Close" else "New project", maxLines = 2) }
                    OutlinedButton(
                        onClick = { importLauncher.launch(null) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.import_project), maxLines = 2) }
                }
            }
            if (showFirstRun) {
                item(key = "setup") {
                    FirstRunSetupCard(
                        storage = storage,
                        storageLabel = StorageAccess.permissionLabel(context),
                        onGrantStorage = ::grantStorage,
                        provisioner = provisioner,
                        toolchainState = toolchainState,
                        freeBytes = runCatching { StatFs(context.filesDir.absolutePath).availableBytes }.getOrDefault(0L),
                        warmRunning = warmRunning,
                        warmFailed = warmFailed,
                        warmCompiled = warmCompiled,
                        warmLog = warmLog,
                        showDeveloperTools = showDeveloperTools,
                        onOpenValidation = onOpenValidation,
                        onDownload = ::requestToolchainDownload,
                    )
                }
            }
            if (!showFirstRun && (!storage.external || storage.migrated.isNotEmpty() || storage.error != null)) {
                item(key = "storage") {
                    StorageCard(
                        state = storage,
                        label = StorageAccess.permissionLabel(context),
                        onGrant = ::grantStorage,
                    )
                }
            }
            if (showNew) {
                item(key = "new_form") {
                    NewProjectCard(
                        newName = newName,
                        onNameChange = { newName = it },
                        template = template,
                        onTemplate = { template = it },
                        busy = busyAction,
                        onCreate = {
                            if (!busyAction) {
                                busyAction = true
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching { manager.create(newName, template, graphicsSdkDir()) }
                                    }
                                    busyAction = false
                                    result.onSuccess {
                                        newName = ""
                                        showNew = false
                                        error = null
                                        reload()
                                    }.onFailure { error = it.message ?: "Could not create project" }
                                }
                            }
                        },
                        onCancel = { showNew = false; error = null },
                    )
                }
            }
            error?.let { message ->
                item(key = "error") {
                    MessageCard(message, error = true)
                }
            }
            importNotice?.let { message ->
                item(key = "import_notice") {
                    MessageCard(message, error = false)
                }
            }
            if (recent.isNotEmpty()) {
                item(key = "recent") {
                    RustyCard {
                        Column(Modifier.padding(12.dp)) {
                            RustySectionTitle("Recent")
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                recent.forEach { project ->
                                    OutlinedButton(
                                        onClick = {
                                            manager.markOpened(project)
                                            recent = manager.recent()
                                            onOpen(project)
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                    ) { Text(project.name, maxLines = 2) }
                                }
                            }
                        }
                    }
                }
            }
            if (projects.isEmpty() && !showFirstRun) {
                item(key = "empty") {
                    if (loaded) {
                        RustyEmptyState(
                            title = "No projects yet",
                            body = "Create your first Rust project to start writing and running code on this device.",
                        )
                    } else {
                        RustyEmptyState(
                            title = "Loading projects…",
                            body = "Reading your local projects.",
                        )
                    }
                }
            } else {
                items(projects, key = { it.name }) { project ->
                    ProjectCard(
                        project = project,
                        onOpen = {
                            manager.markOpened(project)
                            recent = manager.recent()
                            onOpen(project)
                        },
                        onRename = {
                            renameTarget = project
                            renameName = project.name
                        },
                        onDuplicate = {
                            duplicateTarget = project
                            duplicateName = manager.defaultDuplicateName(project)
                        },
                        onExportZip = {
                            error = null
                            importNotice = null
                            zipProject = project
                            zipLauncher.launch("${project.name}.zip")
                        },
                        onDelete = { deleteTarget = project },
                    )
                }
            }
            if (showDeveloperTools) {
                item(key = "developer") {
                    DeveloperCard(
                        context = context,
                        provisioner = provisioner,
                        onOpenValidation = onOpenValidation,
                    )
                }
            }
        }
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(stringResource(R.string.rename_project)) },
            text = {
                OutlinedTextField(
                    value = renameName,
                    onValueChange = { renameName = it },
                    label = { Text(stringResource(R.string.project_name)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val name = renameName
                    renameTarget = null
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { manager.renameProject(target, name) }
                        }
                        result.onSuccess {
                            error = null
                            reload()
                        }.onFailure { error = it.message ?: "Rename failed" }
                    }
                }) { Text(stringResource(R.string.rename)) }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (pendingMeteredDownload) {
        AlertDialog(
            onDismissRequest = { pendingMeteredDownload = false },
            title = { Text(stringResource(R.string.metered_network)) },
            text = { Text(SetupCopy.meteredNotice(true) ?: "") },
            confirmButton = {
                TextButton(onClick = {
                    pendingMeteredDownload = false
                    provisioner.install()
                }) { Text(stringResource(R.string.continue_action)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingMeteredDownload = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    duplicateTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { duplicateTarget = null },
            title = { Text(stringResource(R.string.duplicate_project)) },
            text = {
                OutlinedTextField(
                    value = duplicateName,
                    onValueChange = { duplicateName = it },
                    label = { Text(stringResource(R.string.project_name)) },
                    singleLine = true,
                    modifier = Modifier.testTag("duplicate_project_input"),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = duplicateName
                        duplicateTarget = null
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching { manager.duplicateProject(target, name) }
                            }
                            result.onSuccess {
                                error = null
                                importNotice = "Duplicated as ${it.name}"
                                reload()
                            }.onFailure { error = it.message ?: "Duplicate failed" }
                        }
                    },
                    modifier = Modifier.testTag("duplicate_project_confirm"),
                ) { Text(stringResource(R.string.duplicate)) }
            },
            dismissButton = { TextButton(onClick = { duplicateTarget = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete ${target.name}?") },
            text = { Text(stringResource(R.string.deletes_the_project_and_its_build_outputs)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { manager.delete(target) } }
                        domain.terminalSessions.close(target.name)
                        domain.workspace.clear(target.name)
                        reload()
                    }
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    importUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { if (!importing) importUri = null },
            title = { Text(stringResource(R.string.import_project)) },
            text = {
                Column {
                    Text(stringResource(R.string.imports_a_copy_into_rusty_edits_here_do_no) +
                            "folder. Requires Cargo.toml and src/main.rs.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = importName,
                        onValueChange = { importName = it },
                        label = { Text(stringResource(R.string.new_project_name)) },
                        singleLine = true,
                    )
                    importError?.let {
                        Spacer(Modifier.height(6.dp))
                        Text("Error: $it", color = MaterialTheme.colorScheme.error)
                    }
                    if (importing) {
                        Spacer(Modifier.height(6.dp))
                        Text(stringResource(R.string.copying), style = MaterialTheme.typography.bodySmall)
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
                            val snap = withContext(Dispatchers.IO) {
                                manager.markOpened(imported.project)
                                manager.list() to manager.recent()
                            }
                            projects = snap.first
                            recent = snap.second
                            loaded = true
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
                }) { Text(stringResource(R.string.import_action)) }
            },
            dismissButton = {
                TextButton(enabled = !importing, onClick = { importUri = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun StorageCard(
    state: StorageState,
    label: String,
    onGrant: () -> Unit,
) {
    RustyCard(Modifier.testTag("storage_card")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            RustySectionTitle("Project storage")
            Text(
                if (state.external) state.path else "Projects stay app-private until shared storage is allowed.",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!state.external) {
                Text(
                    state.error ?: "Allow storage access so projects are saved in /storage/emulated/0/Rusty/project. " +
                        "You can keep using app-private storage if you skip this.",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onGrant,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("storage_grant_button"),
                    ) { Text(label, maxLines = 2) }
                    if (state.granted) {
                        TextButton(onClick = onGrant) { Text(stringResource(R.string.retry), maxLines = 2) }
                    }
                }
            } else if (state.migrated.isNotEmpty()) {
                Text(
                    "Migrated ${state.migrated.size} project(s) from app storage; originals kept until you confirm.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun NewProjectCard(
    newName: String,
    onNameChange: (String) -> Unit,
    template: ProjectManager.Template,
    onTemplate: (ProjectManager.Template) -> Unit,
    busy: Boolean,
    onCreate: () -> Unit,
    onCancel: () -> Unit,
) {
    RustyCard {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RustySectionTitle("New project", "Choose a name and a starting template.")
            OutlinedTextField(
                value = newName,
                onValueChange = onNameChange,
                label = { Text(stringResource(R.string.project_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ProjectManager.Template.entries.forEach { option ->
                    FilterChip(
                        selected = template == option,
                        onClick = { onTemplate(option) },
                        label = { Text(option.label) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onCreate, enabled = !busy) {
                    Text(if (busy) "Creating…" else "Create", maxLines = 2)
                }
                OutlinedButton(onClick = onCancel, enabled = !busy) { Text(stringResource(R.string.cancel), maxLines = 2) }
            }
        }
    }
}

@Composable
private fun ProjectCard(
    project: ProjectManager.Project,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onExportZip: () -> Unit,
    onDelete: () -> Unit,
) {
    val graphics = remember(project) { project.kind == ProjectManager.Kind.Graphics }
    RustyCard {
        Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable(onClick = onOpen)) {
                    Text(
                        project.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    RustyBadge(
                        text = if (graphics) "wgpu graphics" else "terminal",
                        color = if (graphics) RustyPalette.Mint else RustyPalette.Amber,
                    )
                }
                TextButton(
                    modifier = Modifier.testTag("open_project_${project.name}"),
                    onClick = onOpen,
                ) { Text(stringResource(R.string.open)) }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TextButton(onClick = onRename) { Text(stringResource(R.string.rename)) }
                TextButton(
                    onClick = onDuplicate,
                    modifier = Modifier.testTag("duplicate_project_${project.name}"),
                ) { Text(stringResource(R.string.duplicate)) }
                TextButton(
                    onClick = onExportZip,
                    modifier = Modifier.testTag("export_zip_${project.name}"),
                ) { Text(stringResource(R.string.export_zip)) }
                TextButton(onClick = onDelete) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@Composable
private fun MessageCard(message: String, error: Boolean) {
    RustyCard {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ToolchainCard(
    provisioner: ToolchainProvisioner,
    showDeveloperTools: Boolean,
    onOpenValidation: () -> Unit,
    onDownload: () -> Unit,
) {
    val state by provisioner.state.collectAsState()
    if (state is ToolchainProvisioner.State.Installed) return
    val busy = state is ToolchainProvisioner.State.Downloading ||
        state is ToolchainProvisioner.State.Extracting
    RustyCard {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RustySectionTitle("Rust toolchain", "Install once to build and run Rust programs on-device.")
            Text(
                SetupCopy.DOWNLOAD_SIZE_LINE,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when (val toolchain = state) {
                is ToolchainProvisioner.State.Downloading -> {
                    val s = toolchain
                    Text(SetupCopy.downloadProgress(s.bytes, s.total), style = MaterialTheme.typography.bodySmall)
                    if (s.total > 0) {
                        LinearProgressIndicator(
                            progress = { (s.bytes.toFloat() / s.total).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                is ToolchainProvisioner.State.Extracting -> {
                    Text(stringResource(R.string.extracting_toolchain), style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                is ToolchainProvisioner.State.Failed ->
                    Text(
                        SetupCopy.toolchainFailure(toolchain.message),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                else ->
                    Text(stringResource(R.string.download_the_rust_toolchain_once_to_build),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
            }
            if (provisioner.configured) {
                Button(
                    onClick = onDownload,
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(if (state is ToolchainProvisioner.State.Failed) "Retry download" else "Download toolchain")
                }
            } else if (showDeveloperTools) {
                TextButton(onClick = onOpenValidation) {
                    Text(stringResource(R.string.developer_install_via_phase_2_5_validation))
                }
            } else {
                Text(stringResource(R.string.toolchain_download_is_not_configured_in_th),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun FirstRunSetupCard(
    storage: StorageState,
    storageLabel: String,
    onGrantStorage: () -> Unit,
    provisioner: ToolchainProvisioner,
    toolchainState: ToolchainProvisioner.State,
    freeBytes: Long,
    warmRunning: Boolean,
    warmFailed: Boolean,
    warmCompiled: Int,
    warmLog: String,
    showDeveloperTools: Boolean,
    onOpenValidation: () -> Unit,
    onDownload: () -> Unit,
) {
    val busy = toolchainState is ToolchainProvisioner.State.Downloading ||
        toolchainState is ToolchainProvisioner.State.Extracting
    val installed = toolchainState is ToolchainProvisioner.State.Installed
    RustyCard(Modifier.testTag("first_run_setup")) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RustySectionTitle("Set up Rusty", "Three steps, once. You can leave this screen; setup continues in the background.")
            // 1. Storage
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    (if (storage.external) "✓ " else "") + "1. Storage access",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (storage.external) RustyPalette.Mint else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    if (storage.external) "Projects are saved in Rusty/project."
                    else "Allow storage access to save projects in Rusty/project, or keep using app-private storage.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!storage.external) {
                    Button(
                        onClick = onGrantStorage,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("storage_grant_button"),
                    ) { Text(storageLabel, maxLines = 2) }
                }
            }
            // 2. Toolchain
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    (if (installed) "✓ " else "") + "2. Rust toolchain",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (installed) RustyPalette.Mint else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    SetupCopy.DOWNLOAD_SIZE_LINE,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    SetupCopy.freeSpaceLine(freeBytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (freeBytes < SetupCopy.REQUIRED_FREE_BYTES) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                when (val st = toolchainState) {
                    is ToolchainProvisioner.State.Downloading -> {
                        Text(SetupCopy.downloadProgress(st.bytes, st.total), style = MaterialTheme.typography.bodySmall)
                        if (st.total > 0) {
                            LinearProgressIndicator(
                                progress = { (st.bytes.toFloat() / st.total).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                    is ToolchainProvisioner.State.Extracting -> {
                        Text(stringResource(R.string.extracting_toolchain), style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    is ToolchainProvisioner.State.Failed ->
                        Text(
                            SetupCopy.toolchainFailure(st.message),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    is ToolchainProvisioner.State.Installed ->
                        Text(stringResource(R.string.installed_next_prepare_graphics), style = MaterialTheme.typography.bodySmall)
                    else -> Text(stringResource(R.string.download_once_to_build_and_run_projects_on),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!installed) {
                    if (provisioner.configured) {
                        Button(
                            onClick = onDownload,
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("setup_download_toolchain"),
                        ) {
                            Text(if (toolchainState is ToolchainProvisioner.State.Failed) "Retry download" else "Download toolchain")
                        }
                    } else if (showDeveloperTools) {
                        TextButton(onClick = onOpenValidation) {
                            Text(stringResource(R.string.developer_install_via_phase_2_5_validation))
                        }
                    } else {
                        Text(stringResource(R.string.toolchain_download_is_not_configured_in_th),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            // 3. Prepare graphics / warm-up
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    (if (installed && !warmRunning && !warmFailed) "✓ " else "") + "3. Prepare graphics",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (installed && !warmRunning && !warmFailed) RustyPalette.Mint else MaterialTheme.colorScheme.onSurface,
                )
                when {
                    warmRunning -> {
                        Text(
                            "Preparing graphics… ${WarmUpState.progressText(warmCompiled)} · runs once, a few minutes",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        LinearProgressIndicator(
                            progress = { WarmUpState.progress(warmCompiled) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    warmFailed -> {
                        Text(
                            SetupCopy.warmUpFailure(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        val tail = warmLog.trim().lines().lastOrNull()?.takeIf { it.isNotBlank() }
                        if (tail != null) {
                            Text(
                                tail,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = RustyPalette.CodeMuted,
                                maxLines = 3,
                            )
                        }
                        if (installed) {
                            Button(
                                onClick = { provisioner.warmUp(force = true) },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("setup_retry_warmup"),
                            ) { Text(stringResource(R.string.retry_preparation)) }
                        }
                    }
                    installed -> Text(stringResource(R.string.graphics_dependencies_are_ready_new_graphi),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> Text(stringResource(R.string.runs_once_after_the_toolchain_is_installed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun WarmUpBanner() {
    val warming by WarmUpState.running.collectAsState()
    val warmCompiled by WarmUpState.compiled.collectAsState()
    if (!warming) return
    RustyCard {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "Preparing graphics… (${WarmUpState.progressText(warmCompiled)} crates; first run only)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            LinearProgressIndicator(
                progress = { WarmUpState.progress(warmCompiled) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun DeveloperCard(
    context: android.content.Context,
    provisioner: ToolchainProvisioner,
    onOpenValidation: () -> Unit,
) {
    var jobs by remember { mutableStateOf(BuildOptions.jobs) }
    var releaseBuild by remember { mutableStateOf(BuildOptions.releaseBuild) }
    val warmLog by WarmUpState.log.collectAsState()
    val warmFailed by WarmUpState.failed.collectAsState()
    RustyCard {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            RustySectionTitle("Developer tools", "Debug build helpers; not shown in release builds.")
            if (warmFailed) {
                TextButton(onClick = { provisioner.warmUp(force = true) }) { Text(stringResource(R.string.developer_retry_warm_up)) }
            }
            if (warmLog.isNotBlank()) {
                Text(stringResource(R.string.warm_up) + warmLog.trim().lines().last(),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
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
            TextButton(
                onClick = {
                    BuildOptions.releaseBuild = !BuildOptions.releaseBuild
                    releaseBuild = BuildOptions.releaseBuild
                },
                modifier = Modifier.testTag("build_profile_toggle"),
            ) {
                Text("Build profile: ${if (releaseBuild) "release (--release)" else "debug"}")
            }
            TextButton(onClick = {
                File(context.filesDir, "rusty/target").deleteRecursively()
            }) { Text(stringResource(R.string.developer_clear_build_cache)) }
            TextButton(onClick = onOpenValidation) { Text(stringResource(R.string.developer_phase_2_5_validation)) }
        }
    }
}

private const val MB = 1024 * 1024
