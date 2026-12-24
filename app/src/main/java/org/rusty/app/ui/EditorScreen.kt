package org.rusty.app.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.rusty.app.GraphicsActivity
import org.rusty.app.GraphicsExit
import org.rusty.app.UiProbe
import org.rusty.app.projects.EditorBufferStore
import org.rusty.app.projects.EditorLogic
import org.rusty.app.projects.EditorSync
import org.rusty.app.projects.ProjectManager
import org.rusty.app.projects.ProjectRunnerController

/** Result file the `:gfx` process writes its outcome to, next to the project. */
private const val RESULT_FILE = ".rusty-graphics-result"

@Composable
fun EditorScreen(
    manager: ProjectManager,
    runner: ProjectRunnerController,
    project: ProjectManager.Project,
    onBack: () -> Unit,
) {
    val status by runner.status.collectAsState()
    val output by runner.output.collectAsState()
    val diagnostics by runner.diagnostics.collectAsState()
    val graphicsLaunch by runner.graphicsLaunch.collectAsState()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var graphicsStartedAt by remember { mutableStateOf(0L) }

    val graphicsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val fromActivity = result.data?.getStringExtra(GraphicsActivity.EXTRA_OUTCOME)
        val fromFile = runCatching {
            File(project.dir, RESULT_FILE).readText().trim().lines().lastOrNull()
        }.getOrNull()
        val raw = fromActivity
            ?: fromFile
            ?: GraphicsExit.describe(context, graphicsStartedAt)
            ?: "graphics program crashed (no result)"
        runner.reportGraphicsOutcome(GraphicsExit.humanize(raw))
    }
    LaunchedEffect(graphicsLaunch) {
        val so = graphicsLaunch ?: return@LaunchedEffect
        val intent = Intent(context, GraphicsActivity::class.java)
            .putExtra(GraphicsActivity.EXTRA_PROGRAM, so.absolutePath)
            .putExtra(GraphicsActivity.EXTRA_PROJECT, project.name)
            .putExtra(GraphicsActivity.EXTRA_RESULT_PATH, File(project.dir, RESULT_FILE).absolutePath)
        graphicsStartedAt = System.currentTimeMillis()
        graphicsLauncher.launch(intent)
        runner.consumeGraphicsLaunch()
    }
    val isResumed by rememberIsResumed()
    val highlight = remember { RustSyntaxHighlight() }
    val isGraphics = project.kind == ProjectManager.Kind.Graphics
    val restored = remember(project) { EditorBufferStore.get(project.name) }
    val initialPath = restored?.path ?: "src/main.rs"
    val initialText = remember(project) {
        restored?.editorText
            ?: runCatching { manager.readFile(project, initialPath) }.getOrElse { "" }
    }
    var files by remember(project) { mutableStateOf(manager.listFiles(project)) }
    var currentPath by remember(project) { mutableStateOf(initialPath) }
    var editor by remember(project) { mutableStateOf(TextFieldValue(initialText)) }
    var savedText by remember(project) { mutableStateOf(restored?.savedText ?: initialText) }
    var notice by remember(project) { mutableStateOf(restored?.notice ?: "") }
    var fileMissing by remember(project) { mutableStateOf(restored?.fileMissing ?: false) }
    var snapshotText by remember(project) { mutableStateOf(restored?.snapshotText) }
    var snapshotDiskText by remember(project) { mutableStateOf(restored?.snapshotDiskText) }
    var snapshotPath by remember(project) { mutableStateOf(restored?.snapshotPath) }
    var fileMenu by remember { mutableStateOf(false) }
    var showNewFile by remember { mutableStateOf(false) }
    var newFileName by remember { mutableStateOf("") }
    var showRename by remember { mutableStateOf(false) }
    var renameName by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }

    fun clearSnapshot() {
        snapshotText = null
        snapshotDiskText = null
        snapshotPath = null
    }

    fun refreshFiles() {
        files = manager.listFiles(project)
    }

    /** Write the current buffer; returns false (and shows a notice) if it can't. */
    fun saveCurrent(): Boolean {
        if (fileMissing) {
            notice = "save failed: file removed from disk"
            return false
        }
        return runCatching {
            manager.writeFile(project, currentPath, editor.text)
            savedText = editor.text
            fileMissing = false
            clearSnapshot()
            notice = "saved $currentPath"
            true
        }.getOrElse {
            notice = "save failed: ${it.message}"
            false
        }
    }

    /** Auto-save the current buffer, then load [path] (optionally selecting [selection]). */
    fun loadFile(path: String, selection: TextRange? = null) {
        if (path == currentPath) return
        if (!fileMissing) saveCurrent()
        currentPath = path
        val text = runCatching { manager.readFile(project, path) }.getOrElse { "" }
        editor = TextFieldValue(text, selection = selection ?: TextRange(0))
        savedText = text
        fileMissing = false
        clearSnapshot()
        notice = ""
    }

    /** Open the file a diagnostic refers to and select its span. */
    fun openDiagnostic(diag: org.rusty.app.compilation.Diagnostic) {
        val path = manager.diagnosticPath(project, diag.file) ?: return
        if (path != currentPath) {
            if (!fileMissing) saveCurrent()
            currentPath = path
        }
        val text = runCatching { manager.readFile(project, path) }.getOrElse { editor.text }
        savedText = text
        fileMissing = false
        clearSnapshot()
        val start = EditorLogic.offsetOf(text, diag.line ?: 1, diag.column ?: 1)
        val end = if (diag.endLine != null) {
            EditorLogic.offsetOf(text, diag.endLine, diag.endColumn ?: 1)
        } else {
            start
        }
        editor = TextFieldValue(text, selection = TextRange(start, maxOf(start, end)))
    }

    /** M2b: Run never saves; it builds from the saved bytes on disk. */
    fun runFromDisk() {
        if (isGraphics) runner.runGraphics(project) else runner.run(project)
    }

    // M2b polling watcher: only while the editor is visible/resumed; immediate check on
    // resume. Updates are state-only — no focus request, dialog, navigation or scroll.
    LaunchedEffect(project, currentPath, isResumed) {
        if (!isResumed) return@LaunchedEffect
        while (true) {
            val diskFiles = withContext(Dispatchers.IO) {
                if (project.dir.isDirectory) manager.listFiles(project) else emptyList()
            }
            if (diskFiles != files) files = diskFiles
            val diskText = withContext(Dispatchers.IO) {
                val file = manager.safeResolve(project, currentPath)
                if (file != null && file.isFile) runCatching { file.readText() }.getOrNull() else null
            }
            val result = EditorSync.observeDisk(
                diskText = diskText,
                editorText = editor.text,
                savedText = savedText,
                fileMissing = fileMissing,
                snapshotText = snapshotText,
                snapshotDiskText = snapshotDiskText,
            )
            if (result != null) {
                val old = editor
                val (start, end) = EditorSync.clampSelection(
                    old.selection.start,
                    old.selection.end,
                    result.editorText.length,
                )
                editor = TextFieldValue(result.editorText, selection = TextRange(start, end))
                savedText = result.savedText
                notice = result.notice
                snapshotText = result.snapshotText
                snapshotDiskText = result.snapshotDiskText
                snapshotPath = if (result.snapshotText != null) currentPath else null
                fileMissing = result.fileMissing
            }
            delay(500)
        }
    }

    val dirty = editor.text != savedText
    val canRestore = snapshotPath == currentPath &&
        EditorSync.canRestore(snapshotText, snapshotDiskText, savedText, fileMissing)
    // Read files in the composition (not only inside the closed dropdown menu) so an AI
    // create/rename/delete triggers recomposition and the UI-state probe/list update.
    val filesSnapshot = files
    SideEffect {
        EditorBufferStore.save(
            EditorBufferStore.State(
                project = project.name,
                path = currentPath,
                editorText = editor.text,
                savedText = savedText,
                notice = notice,
                fileMissing = fileMissing,
                snapshotText = snapshotText,
                snapshotDiskText = snapshotDiskText,
                snapshotPath = snapshotPath,
            ),
        )
        UiProbe.updateEditor(
            project = project.name,
            file = currentPath,
            files = filesSnapshot,
            content = editor.text,
            dirty = dirty,
            saveEnabled = !fileMissing,
            fileMissing = fileMissing,
            notice = notice,
            restoreButton = canRestore,
            restoreButtonShown = canRestore && notice.isNotEmpty(),
            unsavedMarkerShown = dirty,
            runStatus = status,
            runOutput = output,
        )
    }
    DisposableEffect(Unit) {
        onDispose { UiProbe.clearEditor() }
    }

    fun asRsPath(name: String): String {
        val trimmed = name.trim()
        return "src/" + if (trimmed.endsWith(".rs")) trimmed else "$trimmed.rs"
    }

    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var viewportWidth by remember { mutableStateOf(0) }
    var viewportHeight by remember { mutableStateOf(0) }
    var input by remember { mutableStateOf("") }
    var showRawLog by remember { mutableStateOf(false) }
    // The code field's inner padding; the cursor rect is in text-layout space, so it must
    // be added before comparing against the scroll-content coordinates.
    val padPx = with(LocalDensity.current) { 8.dp.roundToPx() }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                EditorBufferStore.clear()
                onBack()
            }) { Text("← Back") }
            Text(project.name, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            AiActiveIndicator()
        }

        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box {
                OutlinedButton(
                    onClick = { fileMenu = true },
                    modifier = Modifier.testTag("file_dropdown"),
                ) {
                    Text(currentPath, fontFamily = FontFamily.Monospace)
                }
                DropdownMenu(expanded = fileMenu, onDismissRequest = { fileMenu = false }) {
                    files.forEach { path ->
                        DropdownMenuItem(
                            text = { Text(path, fontFamily = FontFamily.Monospace) },
                            modifier = Modifier.testTag("file_item_$path"),
                            onClick = {
                                fileMenu = false
                                loadFile(path)
                            },
                        )
                    }
                }
            }
            TextButton(onClick = {
                newFileName = ""
                showNewFile = true
            }) { Text("New") }
            TextButton(
                onClick = {
                    renameName = currentPath.substringAfterLast('/')
                    showRename = true
                },
                enabled = !manager.isProtected(currentPath),
            ) { Text("Rename") }
            TextButton(
                onClick = { confirmDelete = true },
                enabled = !manager.isProtected(currentPath),
            ) { Text("Delete") }
        }
        if (currentPath == "Cargo.toml") {
            Text(
                "Editing Cargo.toml — a bad manifest fails the build. Adding a dependency " +
                    "needs network on the next build.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (notice.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    notice,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.weight(1f),
                )
                if (canRestore) {
                    TextButton(onClick = {
                        val snap = snapshotText ?: return@TextButton
                        val (start, end) = EditorSync.clampSelection(
                            editor.selection.start,
                            editor.selection.end,
                            snap.length,
                        )
                        editor = TextFieldValue(snap, selection = TextRange(start, end))
                        notice = "restored your version (not saved)"
                        clearSnapshot()
                    }) { Text("Restore my version") }
                }
            }
        }

        if (showNewFile) {
            AlertDialog(
                onDismissRequest = { showNewFile = false },
                title = { Text("New source file") },
                text = {
                    OutlinedTextField(
                        value = newFileName,
                        onValueChange = { newFileName = it },
                        label = { Text("name  →  src/<name>.rs") },
                        singleLine = true,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (newFileName.isBlank()) {
                            notice = "enter a file name"
                            return@TextButton
                        }
                        val rel = asRsPath(newFileName)
                        runCatching { manager.createFile(project, rel) }
                            .onSuccess {
                                showNewFile = false
                                notice = "created $rel"
                                refreshFiles()
                                loadFile(rel)
                            }
                            .onFailure { notice = "create failed: ${it.message}" }
                    }) { Text("Create") }
                },
                dismissButton = { TextButton(onClick = { showNewFile = false }) { Text("Cancel") } },
            )
        }
        if (showRename) {
            AlertDialog(
                onDismissRequest = { showRename = false },
                title = { Text("Rename $currentPath") },
                text = {
                    OutlinedTextField(
                        value = renameName,
                        onValueChange = { renameName = it },
                        label = { Text("new name  →  src/<name>.rs") },
                        singleLine = true,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (renameName.isBlank()) {
                            notice = "enter a file name"
                            return@TextButton
                        }
                        val rel = asRsPath(renameName)
                        runCatching { manager.renameFile(project, currentPath, rel) }
                            .onSuccess { newPath ->
                                showRename = false
                                notice = "renamed to $newPath"
                                // Do not auto-save the old path here (it no longer exists).
                                currentPath = newPath
                                editor = TextFieldValue(manager.readFile(project, newPath))
                                refreshFiles()
                            }
                            .onFailure { notice = "rename failed: ${it.message}" }
                    }) { Text("Rename") }
                },
                dismissButton = { TextButton(onClick = { showRename = false }) { Text("Cancel") } },
            )
        }
        if (confirmDelete) {
            AlertDialog(
                onDismissRequest = { confirmDelete = false },
                title = { Text("Delete $currentPath?") },
                text = { Text("This cannot be undone.") },
                confirmButton = {
                    TextButton(onClick = {
                        runCatching { manager.deleteFile(project, currentPath) }
                            .onSuccess {
                                confirmDelete = false
                                notice = "deleted $currentPath"
                                currentPath = "src/main.rs"
                                editor = TextFieldValue(manager.readFile(project, "src/main.rs"))
                                refreshFiles()
                            }
                            .onFailure { notice = "delete failed: ${it.message}" }
                    }) { Text("Delete") }
                },
                dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
            )
        }

        Spacer(Modifier.height(8.dp))

        val codeStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
        val lineCount = EditorLogic.lineCount(editor.text)
        val gutterDigits = lineCount.toString().length
        val dividerColor = MaterialTheme.colorScheme.outlineVariant

        // Outer Box is the vertical viewport (its height is the scroll window).
        Box(
            Modifier.fillMaxWidth().weight(1.2f)
                .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small)
                .onGloballyPositioned { viewportHeight = it.size.height },
        ) {
            // One shared vertical scroll: the gutter and the code scroll together, so
            // alignment is structural rather than synchronised.
            Column(Modifier.verticalScroll(vScroll)) {
                Row {
                    // Line-number gutter. The divider is drawn behind the column because a
                    // fillMaxHeight divider collapses under this unbounded-height constraint.
                    Column(
                        Modifier
                            .drawBehind {
                                val x = size.width - 1.dp.toPx()
                                drawLine(dividerColor, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                            }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                    ) {
                        for (n in 1..lineCount) {
                            Text(
                                text = n.toString().padStart(gutterDigits),
                                style = codeStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.End,
                            )
                        }
                    }
                    // Code field: unbounded width via horizontalScroll, so it never soft-wraps
                    // and one logical line is always exactly one row.
                    Box(
                        Modifier
                            .onGloballyPositioned { viewportWidth = it.size.width }
                            .horizontalScroll(hScroll),
                    ) {
                        BasicTextField(
                            value = editor,
                            onValueChange = { newValue ->
                                val adjusted = EditorLogic.autoIndent(editor.text, newValue.text)
                                editor = if (adjusted == newValue.text) {
                                    newValue
                                } else {
                                    val delta = adjusted.length - newValue.text.length
                                    TextFieldValue(adjusted, selection = TextRange(newValue.selection.end + delta))
                                }
                            },
                            textStyle = codeStyle,
                            visualTransformation = highlight,
                            onTextLayout = { textLayout = it },
                            modifier = Modifier.padding(8.dp).testTag("editor_field"),
                        )
                    }
                }
            }
        }

        // Keep the cursor visible on both axes while typing. Keyed on selection/layout, not
        // on the scroll states, so the user can scroll to read without the effect snapping back.
        LaunchedEffect(editor.selection, textLayout, viewportWidth, viewportHeight) {
            val layout = textLayout ?: return@LaunchedEffect
            if (editor.text.isEmpty() || viewportWidth == 0 || viewportHeight == 0) return@LaunchedEffect
            val offset = editor.selection.start.coerceIn(0, editor.text.length)

            val caret = layout.getCursorRect(offset)
            EditorLogic.followScroll(
                start = (caret.left + padPx).toInt(),
                end = (caret.right + padPx).toInt(),
                viewport = viewportWidth,
                scroll = hScroll.value,
            )?.let { hScroll.animateScrollTo(it) }

            val line = layout.getLineForOffset(offset)
            EditorLogic.followScroll(
                start = (layout.getLineTop(line) + padPx).toInt(),
                end = (layout.getLineBottom(line) + padPx).toInt(),
                viewport = viewportHeight,
                scroll = vScroll.value,
            )?.let { vScroll.animateScrollTo(it) }
        }

        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val (line, column) = EditorLogic.position(editor.text, editor.selection.start)
            Text("Ln $line, Col $column", style = MaterialTheme.typography.labelSmall)
        }

        Spacer(Modifier.height(4.dp))
        val (wordStart, wordPrefix) = EditorLogic.wordAt(editor.text, editor.selection.start)
        val completions = if (wordPrefix.isEmpty()) {
            emptyList()
        } else {
            EditorLogic.suggestions(editor.text, editor.selection.start, RustSyntaxHighlight.WORDS)
        }
        if (completions.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                completions.forEach { word ->
                    OutlinedButton(
                        onClick = {
                            val (text, cursor) = EditorLogic.insert(
                                editor.text,
                                wordStart,
                                editor.selection.start,
                                word,
                            )
                            editor = TextFieldValue(text, selection = TextRange(cursor))
                        },
                    ) { Text(word, fontFamily = FontFamily.Monospace) }
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            EditorLogic.SNIPPETS.forEach { snippet ->
                OutlinedButton(
                    onClick = {
                        val (text, cursor) = EditorLogic.insert(
                            editor.text,
                            editor.selection.start,
                            editor.selection.end,
                            snippet,
                        )
                        editor = TextFieldValue(text, selection = TextRange(cursor))
                    },
                    modifier = if (snippet == "fn ") Modifier.testTag("snippet_fn") else Modifier,
                ) { Text(snippet, fontFamily = FontFamily.Monospace) }
            }
        }

        if (dirty) {
            Spacer(Modifier.height(4.dp))
            Text(
                "● unsaved changes — not included in Run",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { saveCurrent() },
                enabled = !fileMissing,
                modifier = Modifier.testTag("save_button"),
            ) { Text("Save") }
            Button(
                onClick = { runFromDisk() },
                modifier = Modifier.testTag("run_button"),
            ) {
                Text(if (isGraphics) "Run (graphics)" else "Run")
            }
            OutlinedButton(onClick = { runner.stop() }) { Text("Stop") }
        }

        if (status == "Running") {
            Spacer(Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("stdin") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { runner.sendInput(input); input = "" }) { Text("Send") }
            }
        }

        Spacer(Modifier.height(8.dp))
        Text("Status: $status", style = MaterialTheme.typography.bodyMedium)

        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { showRawLog = !showRawLog }) {
                Text(if (showRawLog) "Diagnostics" else "Raw log")
            }
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(output)) }) {
                Text("Copy log")
            }
            OutlinedButton(onClick = {
                val send = Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, output)
                context.startActivity(Intent.createChooser(send, "Share log"))
            }) {
                Text("Share log")
            }
        }

        Spacer(Modifier.height(8.dp))
        Surface(
            Modifier.fillMaxWidth().weight(0.8f),
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            if (showRawLog) {
                // Full log: every line, cargo JSON included.
                RawLog(output)
            } else {
                // Normal view: the cache/phase header first (above compiler output), then parsed
                // diagnostics (tappable), then the human-readable output. Machine-readable
                // JSON is hidden here.
                val parts = remember(output) { EditorLogic.logParts(output) }
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    parts.header.forEach { line ->
                        Text(
                            line,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                    diagnostics.forEach { diag ->
                        val isError = diag.level == "error" || diag.level == "failure"
                        Text(
                            text = diag.render(),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = if (isError) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = diag.line != null) {
                                    openDiagnostic(diag)
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    val human = parts.body
                    if (human.isNotEmpty()) {
                        SelectionContainer {
                            Text(
                                human,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.fillMaxWidth().padding(8.dp),
                            )
                        }
                    } else if (diagnostics.isEmpty() && parts.header.isEmpty()) {
                        Text(
                            "Program / compiler output appears here.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }
            }
        }
    }
}

/** The full, selectable raw build log (JSON and all). */
@Composable
private fun RawLog(output: String) {
    SelectionContainer {
        Text(
            output.ifEmpty { "Program / compiler output appears here." },
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(8.dp),
        )
    }
}
