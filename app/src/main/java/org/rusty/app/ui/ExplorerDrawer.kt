package org.rusty.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import kotlinx.coroutines.delay
import org.rusty.app.R
import org.rusty.app.projects.ProjectManager

private data class UndoDelete(
    val relPath: String,
    val trash: File,
    val isDirectory: Boolean,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ExplorerDrawer(
    manager: ProjectManager,
    project: ProjectManager.Project,
    entries: List<ProjectManager.TreeEntry>,
    expandedFolders: Set<String>,
    onToggleFolder: (String) -> Unit,
    currentPath: String,
    dirty: Boolean,
    errorFiles: Set<String>,
    onOpenFile: (String) -> Unit,
    onPathRenamed: (String, String, Boolean) -> Unit,
    onPathDeleted: (String, Boolean) -> Unit,
    onPathRestored: (String) -> Unit,
    onRefresh: () -> Unit,
    onAllProjects: () -> Unit,
    onNotice: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var menuPath by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var dialogTarget by remember { mutableStateOf<String?>(null) }
    var dialogInput by remember { mutableStateOf("") }
    var dialogError by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    var undo by remember { mutableStateOf<UndoDelete?>(null) }

    LaunchedEffect(undo) {
        val pending = undo ?: return@LaunchedEffect
        delay(9000)
        if (undo == pending) {
            runCatching { manager.deleteRecursive(pending.trash) }
            undo = null
        }
    }

    fun openDialog(kind: String, target: String?, initial: String) {
        dialog = kind
        dialogTarget = target
        dialogInput = initial
        dialogError = null
        menuPath = null
    }

    fun isVisible(entry: ProjectManager.TreeEntry): Boolean {
        if (query.isNotBlank()) {
            return entry.path.contains(query.trim(), ignoreCase = true)
        }
        val parent = entry.path.substringBeforeLast('/', "")
        if (parent.isEmpty()) return true
        var cur = parent
        while (cur.isNotEmpty()) {
            if (cur !in expandedFolders) return false
            cur = cur.substringBeforeLast('/', "")
        }
        return true
    }

    Surface(
        modifier = modifier.fillMaxHeight().testTag("explorer_drawer"),
        color = RustyPalette.Surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 12.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().height(52.dp).padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.explorer),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = { openDialog("new_file", null, "src/new.rs") },
                    modifier = Modifier.size(48.dp).testTag("explorer_new_file"),
                ) {
                    Icon(RustyIcons.FilePlus, contentDescription = stringResource(R.string.new_file), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(
                    onClick = { openDialog("new_folder", null, "") },
                    modifier = Modifier.size(48.dp).testTag("explorer_new_folder"),
                ) {
                    Icon(RustyIcons.FolderPlus, contentDescription = stringResource(R.string.new_folder), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(
                    onClick = {
                        searchOpen = !searchOpen
                        if (!searchOpen) query = ""
                    },
                    modifier = Modifier.size(48.dp).testTag("explorer_search_toggle"),
                ) {
                    Icon(
                        RustyIcons.Search,
                        contentDescription = stringResource(R.string.search_files),
                        tint = if (searchOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                project.dir.absolutePath,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
            )
            if (searchOpen) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.search_files), style = MaterialTheme.typography.bodySmall) },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).testTag("explorer_search"),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 4.dp),
            ) {
                val shown = entries.filter { isVisible(it) }
                shown.forEach { entry ->
                    val depth = entry.path.count { it == '/' }
                    val selected = !entry.isDirectory && entry.path == currentPath
                    val expanded = entry.path in expandedFolders
                    val isProtectedEntry = manager.isProtected(entry.path) || entry.path == "src"
                    Box {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("explorer_item_${entry.path}")
                                .background(if (selected) RustyPalette.RustDeep.copy(alpha = 0.8f) else Color.Transparent)
                                .combinedClickable(
                                    onClick = {
                                        if (entry.isDirectory) onToggleFolder(entry.path)
                                        else if (manager.isEditable(entry.path)) onOpenFile(entry.path)
                                        else onNotice("${entry.path} is read-only")
                                    },
                                    onLongClick = { menuPath = entry.path },
                                )
                                .padding(start = 8.dp + (depth * 14).dp, end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (entry.isDirectory) {
                                Box(Modifier.width(18.dp), contentAlignment = Alignment.Center) {
                                    Icon(
                                        if (expanded) RustyIcons.ChevronDown else RustyIcons.ChevronUp,
                                        contentDescription = if (expanded) "Collapse ${entry.name}" else "Expand ${entry.name}",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                                Icon(
                                    if (expanded) RustyIcons.FolderOpen else RustyIcons.Folder,
                                    contentDescription = null,
                                    tint = RustyPalette.Rust,
                                    modifier = Modifier.size(17.dp),
                                )
                            } else {
                                Spacer(Modifier.width(18.dp))
                                Box(
                                    Modifier
                                        .size(6.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(if (selected) RustyPalette.Rust else Color.Transparent),
                                )
                            }
                            Text(
                                entry.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                                color = when {
                                    entry.isDirectory -> MaterialTheme.colorScheme.onSurface
                                    entry.path == "Cargo.lock" || entry.path == "src/lib.rs" -> MaterialTheme.colorScheme.onSurfaceVariant
                                    selected -> MaterialTheme.colorScheme.onSurface
                                    else -> MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (selected && dirty) {
                                Box(
                                    Modifier.size(6.dp).clip(RoundedCornerShape(3.dp))
                                        .background(RustyPalette.Rust),
                                )
                            }
                            if (!entry.isDirectory && entry.path in errorFiles) {
                                Text(stringResource(R.string.text),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        DropdownMenu(
                            expanded = menuPath == entry.path,
                            onDismissRequest = { menuPath = null },
                            offset = DpOffset(96.dp, 0.dp),
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.rename)) },
                                onClick = {
                                    if (isProtectedEntry) {
                                        menuPath = null
                                        onNotice("${entry.path} is required and cannot be renamed")
                                    } else {
                                        openDialog("rename", entry.path, entry.path)
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.duplicate)) },
                                onClick = { openDialog("duplicate", entry.path, "") },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.move_to)) },
                                onClick = {
                                    if (isProtectedEntry) {
                                        menuPath = null
                                        onNotice("${entry.path} is required and cannot be moved")
                                    } else {
                                        openDialog("move", entry.path, entry.path)
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.copy_path)) },
                                onClick = {
                                    clipboard.setText(AnnotatedString(File(project.dir, entry.path).absolutePath))
                                    menuPath = null
                                    onNotice("path copied")
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(stringResource(R.string.delete),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                },
                                onClick = {
                                    menuPath = null
                                    if (isProtectedEntry) {
                                        onNotice("${entry.path} is required and cannot be deleted")
                                    } else {
                                        confirmDelete = entry.path
                                    }
                                },
                            )
                        }
                    }
                }
            }
            undo?.let { pending ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    shape = MaterialTheme.shapes.small,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Deleted ${pending.relPath}",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            val dest = manager.safeResolve(project, pending.relPath)
                            if (dest == null) {
                                onNotice("undo failed")
                            } else {
                                runCatching {
                                    manager.copyRecursive(pending.trash, dest)
                                    if (dest.exists()) {
                                        runCatching { manager.deleteRecursive(pending.trash) }
                                        onPathRestored(pending.relPath)
                                        onRefresh()
                                        onNotice("restored ${pending.relPath}")
                                    }
                                }.onFailure { onNotice("undo failed: ${it.message}") }
                            }
                            undo = null
                        }) { Text(stringResource(R.string.undo), modifier = Modifier.testTag("explorer_undo")) }
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("all_projects_button")
                    .clickable(onClick = onAllProjects)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.all_projects),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }

    // --- Dialogs ---------------------------------------------------------------------
    dialog?.let { kind ->
        val target = dialogTarget
        val title = when (kind) {
            "new_file" -> "New file"
            "new_folder" -> "New folder"
            "rename" -> "Rename"
            "move" -> "Move to…"
            else -> "Duplicate"
        }
        if (kind == "duplicate") {
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text("Duplicate ${target ?: ""}") },
                text = { Text(stringResource(R.string.create_a_copy_in_the_same_folder)) },
                confirmButton = {
                    TextButton(onClick = {
                        val path = target ?: return@TextButton
                        runCatching { manager.duplicatePath(project, path) }
                            .onSuccess {
                                onRefresh()
                                onNotice("duplicated $path")
                                dialog = null
                            }
                            .onFailure { dialogError = it.message ?: "Duplicate failed" }
                    }) { Text(stringResource(R.string.duplicate)) }
                },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) } },
            )
        } else {
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text(title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = dialogInput,
                            onValueChange = { dialogInput = it; dialogError = null },
                            singleLine = true,
                            label = {
                                Text(
                                    when (kind) {
                                        "new_file" -> "path  (e.g. src/util.rs)"
                                        "new_folder" -> "path  (e.g. src/utils)"
                                        else -> "new path"
                                    },
                                )
                            },
                            modifier = Modifier.testTag("explorer_dialog_input"),
                        )
                        dialogError?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                },
                confirmButton = {
                    TextButton(modifier = Modifier.testTag("explorer_dialog_confirm"), onClick = {
                        val input = dialogInput.trim()
                        if (input.isEmpty()) {
                            dialogError = "Enter a path"
                            return@TextButton
                        }
                        runCatching {
                            when (kind) {
                                "new_file" -> {
                                    var rel = input.replace('\\', '/')
                                    if (!rel.contains('/') && rel != "Cargo.toml") rel = "src/$rel"
                                    if (rel.endsWith(".rs").not() && !rel.substringAfterLast('/').contains('.')) {
                                        rel += ".rs"
                                    }
                                    val created = manager.createAnyFile(project, rel)
                                    created
                                }
                                "new_folder" -> manager.createFolder(project, input)
                                "rename", "move" -> manager.movePath(project, target!!, input)
                                else -> input
                            }
                        }.onSuccess { result ->
                            dialog = null
                            onRefresh()
                            if (kind == "new_file") {
                                if (manager.isEditable(result)) onOpenFile(result)
                                onNotice("created $result")
                            } else if (kind == "new_folder") {
                                onToggleFolder(result)
                                onNotice("created folder $result")
                            } else {
                                val isDir = manager.safeResolve(project, result)?.isDirectory == true
                                onPathRenamed(target!!, result, isDir)
                                onNotice(if (kind == "rename") "renamed to $result" else "moved to $result")
                            }
                        }.onFailure { dialogError = it.message ?: "Operation failed" }
                    }) {
                        Text(
                            when (kind) {
                                "new_file" -> "Create"
                                "new_folder" -> "Create"
                                "rename" -> "Rename"
                                else -> "Move"
                            },
                        )
                    }
                },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) } },
            )
        }
    }

    confirmDelete?.let { path ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete $path?") },
            text = { Text(stringResource(R.string.you_can_undo_right_after_folders_delete_al)) },
            confirmButton = {
                TextButton(modifier = Modifier.testTag("explorer_delete_confirm"), onClick = {
                    val src = manager.safeResolve(project, path)
                    if (src == null) {
                        confirmDelete = null
                        onNotice("delete failed")
                        return@TextButton
                    }
                    val isDir = src.isDirectory
                    val trash = File(context.cacheDir, "rusty-trash/${System.currentTimeMillis()}_${path.hashCode()}")
                    runCatching {
                        manager.copyRecursive(src, trash)
                        manager.deletePath(project, path)
                    }.onSuccess {
                        confirmDelete = null
                        undo = UndoDelete(path, trash, isDir)
                        onPathDeleted(path, isDir)
                        onRefresh()
                        onNotice("deleted $path")
                    }.onFailure {
                        runCatching { manager.deleteRecursive(trash) }
                        confirmDelete = null
                        onNotice("delete failed: ${it.message}")
                    }
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
