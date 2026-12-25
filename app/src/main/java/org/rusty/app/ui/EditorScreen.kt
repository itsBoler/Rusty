package org.rusty.app.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.rusty.app.GraphicsActivity
import org.rusty.app.GraphicsExit
import org.rusty.app.UiProbe
import org.rusty.app.projects.EditorBufferStore
import org.rusty.app.projects.EditorDiskWatcher
import org.rusty.app.projects.EditorLogic
import org.rusty.app.projects.EditorSync
import org.rusty.app.projects.ProjectManager
import org.rusty.app.projects.ProjectRunnerController

/** Result file the `:gfx` process writes its outcome to, next to the project. */
private const val RESULT_FILE = ".rusty-graphics-result"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorScreen(
    manager: ProjectManager,
    runner: ProjectRunnerController,
    project: ProjectManager.Project,
    onBack: () -> Unit,
) {
    val status by runner.status.collectAsState()
    if (org.rusty.app.BuildConfig.DEBUG) {
        LaunchedEffect(runner) {
            runner.status.collect { android.util.Log.d("RustyStatus", "collected $it") }
        }
    }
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
    var showRawLog by remember { mutableStateOf(false) }
    var showLogOverlay by remember { mutableStateOf(false) }
    var followCaret by remember(project) { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var viewportWidth by remember { mutableIntStateOf(0) }
    var viewportHeight by remember { mutableIntStateOf(0) }
    val padPx = with(LocalDensity.current) { 8.dp.roundToPx() }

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
        followCaret = true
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
        notice = ""
        followCaret = true
    }

    /** M2b: Run never saves; it builds from the saved bytes on disk. */
    fun runFromDisk() {
        if (isGraphics) runner.runGraphics(project) else runner.run(project)
    }

    val onEditorValueChange: (TextFieldValue) -> Unit = remember(project) {
        { newValue ->
            val adjusted = EditorLogic.autoIndent(editor.text, newValue.text)
            editor = if (adjusted == newValue.text) {
                newValue
            } else {
                val delta = adjusted.length - newValue.text.length
                TextFieldValue(adjusted, selection = TextRange(newValue.selection.end + delta))
            }
            followCaret = true
        }
    }
    val onEditorLayout: (TextLayoutResult) -> Unit = remember {
        { result -> textLayout = result }
    }

    // M2b watcher: stamps + single IO poll; only reads/changes state on real disk changes.
    // External reloads never request caret-follow scrolling, so cursor/scroll stay put.
    val watcher = remember(project, currentPath) {
        EditorDiskWatcher(
            projectDir = project.dir,
            listFiles = { manager.listFiles(project) },
            resolve = { rel -> manager.safeResolve(project, rel) },
        )
    }
    val resumedState = rememberUpdatedState(isResumed)
    LaunchedEffect(project, currentPath, watcher) {
        while (true) {
            if (resumedState.value) {
            val update = withContext(Dispatchers.IO) { watcher.poll(currentPath) }
            if (update != null) {
                update.files?.let { listed ->
                    if (listed != files) files = listed
                }
                update.file?.let { fc ->
                    val diskText = if (fc.exists) fc.text else null
                    val result = EditorSync.observeDisk(
                        diskText = diskText,
                        editorText = editor.text,
                        savedText = savedText,
                        fileMissing = fileMissing,
                        snapshotText = snapshotText,
                        snapshotDiskText = snapshotDiskText,
                    )
                    if (result != null) {
                        val textChanged = result.editorText != editor.text
                        if (textChanged) {
                            val (start, end) = EditorSync.clampSelection(
                                editor.selection.start,
                                editor.selection.end,
                                result.editorText.length,
                            )
                            editor = TextFieldValue(result.editorText, selection = TextRange(start, end))
                        }
                        savedText = result.savedText
                        notice = result.notice
                        snapshotText = result.snapshotText
                        snapshotDiskText = result.snapshotDiskText
                        snapshotPath = if (result.snapshotText != null) currentPath else null
                        fileMissing = result.fileMissing
                        followCaret = false
                    }
                }
            }
            }
            kotlinx.coroutines.delay(400)
        }
    }

    // Transient user-action notices auto-dismiss so the overlay never lingers over code.
    LaunchedEffect(notice) {
        val shown = notice
        val transient = shown.startsWith("saved ") || shown.startsWith("created ") ||
            shown.startsWith("renamed ") || shown.startsWith("deleted ")
        if (transient) {
            delay(2500)
            if (notice == shown) notice = ""
        }
    }

    val dirty = editor.text != savedText
    val canRestore = snapshotPath == currentPath &&
        EditorSync.canRestore(snapshotText, snapshotDiskText, savedText, fileMissing)
    val filesSnapshot = files
    // Read runner flows in the outer composition scope so the probe SideEffect reruns when
    // they change (they are also passed into the inner BoxWithConstraints content scope).
    val probeStatus = status
    val probeOutput = output
    SideEffect {
        if (org.rusty.app.BuildConfig.DEBUG) {
            android.util.Log.d("RustyEditor", "status=$status probe")
        }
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
            runStatus = probeStatus,
            runOutput = probeOutput,
        )
    }
    DisposableEffect(Unit) {
        onDispose { UiProbe.clearEditor() }
    }

    fun asRsPath(name: String): String {
        val trimmed = name.trim()
        return "src/" + if (trimmed.endsWith(".rs")) trimmed else "$trimmed.rs"
    }

    // Cursor follow only when the user edited/selected; never on external AI reloads.
    LaunchedEffect(editor.selection, textLayout, viewportWidth, viewportHeight, followCaret) {
        if (!followCaret) return@LaunchedEffect
        val layout = textLayout ?: return@LaunchedEffect
        if (layout.layoutInput.text.text != editor.text) return@LaunchedEffect
        if (editor.text.isEmpty() || viewportWidth == 0 || viewportHeight == 0) {
            followCaret = false
            return@LaunchedEffect
        }
        val offset = editor.selection.start.coerceIn(0, editor.text.length)
        val caret = layout.getCursorRect(offset)
        EditorLogic.followScroll(
            start = (caret.left + padPx).toInt(),
            end = (caret.right + padPx).toInt(),
            viewport = viewportWidth,
            scroll = hScroll.value,
        )?.let { hScroll.scrollTo(it) }
        val line = layout.getLineForOffset(offset)
        EditorLogic.followScroll(
            start = (layout.getLineTop(line) + padPx).toInt(),
            end = (layout.getLineBottom(line) + padPx).toInt(),
            viewport = viewportHeight,
            scroll = vScroll.value,
        )?.let { vScroll.scrollTo(it) }
        followCaret = false
    }

    val (line, column) = EditorLogic.position(editor.text, editor.selection.start)

    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val density = LocalDensity.current
        val imeOpen = WindowInsets.ime.getBottom(density) > 0
        val wide = maxWidth > maxHeight && maxWidth >= 600.dp
        val compact = !wide && (keyboardHeight(maxHeight, imeOpen) || maxHeight < 500.dp)

        Column(Modifier.fillMaxSize()) {
            RustyTopBar(
                title = project.name,
                subtitle = currentPath + if (isGraphics) "  ·  wgpu" else "  ·  terminal",
                onBack = {
                    EditorBufferStore.clear()
                    onBack()
                },
                showAi = true,
            )

            if (wide) {
                Row(
                    Modifier.fillMaxSize().weight(1f).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(0.58f).fillMaxHeight()) {
                        FileToolbar(
                            files = files,
                            currentPath = currentPath,
                            menuOpen = fileMenu,
                            onMenuOpen = { fileMenu = true },
                            onMenuDismiss = { fileMenu = false },
                            onPick = { path ->
                                fileMenu = false
                                loadFile(path)
                            },
                            onNew = { newFileName = ""; showNewFile = true },
                            onRename = { renameName = currentPath.substringAfterLast('/'); showRename = true },
                            onDelete = { confirmDelete = true },
                            isProtected = manager.isProtected(currentPath),
                        )
                        EditorStatusRow(dirty, status, line, column)
                        EditorViewport(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            editor = editor,
                            onValueChange = onEditorValueChange,
                            highlight = highlight,
                            onLayout = onEditorLayout,
                            vScroll = vScroll,
                            hScroll = hScroll,
                            onViewportWidth = { viewportWidth = it },
                            onViewportHeight = { viewportHeight = it },
                            notice = notice,
                            canRestore = canRestore,
                            onRestore = {
                                val snap = snapshotText
                                if (snap != null) {
                                    val (start, end) = EditorSync.clampSelection(
                                        editor.selection.start,
                                        editor.selection.end,
                                        snap.length,
                                    )
                                    editor = TextFieldValue(snap, selection = TextRange(start, end))
                                    notice = "restored your version (not saved)"
                                    clearSnapshot()
                                    followCaret = true
                                }
                            },
                        )
                        if (currentPath == "Cargo.toml") {
                            Text(
                                "Editing Cargo.toml — a bad manifest fails the build. Adding a dependency needs network on the next build.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                        AssistantBars(
                            editor = editor,
                            onInsert = { text, cursor ->
                                editor = TextFieldValue(text, selection = TextRange(cursor))
                                followCaret = true
                            },
                        )
                        EditorActionRow(
                            isGraphics = isGraphics,
                            fileMissing = fileMissing,
                            compact = false,
                            onSave = { saveCurrent() },
                            onRun = { runFromDisk() },
                            onStop = { runner.stop() },
                            onLogs = { showLogOverlay = true },
                        )
                    }
                    OutputPanel(
                        modifier = Modifier.weight(0.42f).fillMaxHeight(),
                        output = output,
                        diagnostics = diagnostics,
                        status = status,
                        showRawLog = showRawLog,
                        onToggleRaw = { showRawLog = !showRawLog },
                        onCopy = { clipboard.setText(AnnotatedString(output)) },
                        onShare = {
                            val send = Intent(Intent.ACTION_SEND)
                                .setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, output)
                            context.startActivity(Intent.createChooser(send, "Share log"))
                        },
                        onOpenDiagnostic = { openDiagnostic(it) },
                        input = input,
                        onInputChange = { input = it },
                        onSend = { runner.sendInput(input); input = "" },
                    )
                }
            } else {
                Column(
                    Modifier.fillMaxSize().weight(1f).padding(horizontal = 12.dp),
                ) {
                    FileToolbar(
                        files = files,
                        currentPath = currentPath,
                        menuOpen = fileMenu,
                        onMenuOpen = { fileMenu = true },
                        onMenuDismiss = { fileMenu = false },
                        onPick = { path ->
                            fileMenu = false
                            loadFile(path)
                        },
                        onNew = { newFileName = ""; showNewFile = true },
                        onRename = { renameName = currentPath.substringAfterLast('/'); showRename = true },
                        onDelete = { confirmDelete = true },
                        isProtected = manager.isProtected(currentPath),
                    )
                    EditorStatusRow(dirty, status, line, column)
                    EditorViewport(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        editor = editor,
                        onValueChange = onEditorValueChange,
                        highlight = highlight,
                        onLayout = onEditorLayout,
                        vScroll = vScroll,
                        hScroll = hScroll,
                        onViewportWidth = { viewportWidth = it },
                        onViewportHeight = { viewportHeight = it },
                        notice = notice,
                        canRestore = canRestore,
                        onRestore = {
                            val snap = snapshotText
                            if (snap != null) {
                                val (start, end) = EditorSync.clampSelection(
                                    editor.selection.start,
                                    editor.selection.end,
                                    snap.length,
                                )
                                editor = TextFieldValue(snap, selection = TextRange(start, end))
                                notice = "restored your version (not saved)"
                                clearSnapshot()
                                followCaret = true
                            }
                        },
                    )
                    if (currentPath == "Cargo.toml") {
                        Text(
                            "Editing Cargo.toml — a bad manifest fails the build. Adding a dependency needs network on the next build.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.padding(vertical = 2.dp),
                        )
                    }
                    if (!compact) {
                        AssistantBars(
                            editor = editor,
                            onInsert = { text, cursor ->
                                editor = TextFieldValue(text, selection = TextRange(cursor))
                                followCaret = true
                            },
                        )
                    }
                    EditorActionRow(
                        isGraphics = isGraphics,
                        fileMissing = fileMissing,
                        compact = compact,
                        onSave = { saveCurrent() },
                        onRun = { runFromDisk() },
                        onStop = { runner.stop() },
                        onLogs = { showLogOverlay = true },
                    )
                    if (!compact) {
                        OutputPanel(
                            modifier = Modifier.fillMaxWidth().weight(0.55f).padding(bottom = 8.dp),
                            output = output,
                            diagnostics = diagnostics,
                            status = status,
                            showRawLog = showRawLog,
                            onToggleRaw = { showRawLog = !showRawLog },
                            onCopy = { clipboard.setText(AnnotatedString(output)) },
                            onShare = {
                                val send = Intent(Intent.ACTION_SEND)
                                    .setType("text/plain")
                                    .putExtra(Intent.EXTRA_TEXT, output)
                                context.startActivity(Intent.createChooser(send, "Share log"))
                            },
                            onOpenDiagnostic = { openDiagnostic(it) },
                            input = input,
                            onInputChange = { input = it },
                            onSend = { runner.sendInput(input); input = "" },
                        )
                    } else {
                        Text(
                            "Status: $status",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                }
            }
        }

        if (showLogOverlay) {
            Surface(
                Modifier.fillMaxSize().zIndex(6f),
                color = MaterialTheme.colorScheme.background,
            ) {
                Column(Modifier.fillMaxSize()) {
                    RustyTopBar(
                        title = "Output",
                        subtitle = "Status: $status",
                        onBack = { showLogOverlay = false },
                        showAi = false,
                    )
                    OutputPanel(
                        modifier = Modifier.fillMaxSize().weight(1f).padding(12.dp),
                        output = output,
                        diagnostics = diagnostics,
                        status = status,
                        showRawLog = showRawLog,
                        onToggleRaw = { showRawLog = !showRawLog },
                        onCopy = { clipboard.setText(AnnotatedString(output)) },
                        onShare = {
                            val send = Intent(Intent.ACTION_SEND)
                                .setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, output)
                            context.startActivity(Intent.createChooser(send, "Share log"))
                        },
                        onOpenDiagnostic = { openDiagnostic(it) },
                        input = input,
                        onInputChange = { input = it },
                        onSend = { runner.sendInput(input); input = "" },
                    )
                }
            }
        }
    }

    // --- Dialogs ------------------------------------------------------------------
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
                            val text = runCatching { manager.readFile(project, newPath) }.getOrElse { "" }
                            currentPath = newPath
                            editor = TextFieldValue(text)
                            savedText = text
                            fileMissing = false
                            clearSnapshot()
                            followCaret = true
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
                            val mainPath = "src/main.rs"
                            val text = runCatching { manager.readFile(project, mainPath) }.getOrElse { "" }
                            currentPath = mainPath
                            editor = TextFieldValue(text)
                            savedText = text
                            fileMissing = false
                            clearSnapshot()
                            followCaret = true
                            refreshFiles()
                        }
                        .onFailure { notice = "delete failed: ${it.message}" }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

private fun keyboardHeight(maxHeight: androidx.compose.ui.unit.Dp, ime: Boolean): Boolean = ime && maxHeight < 700.dp

@Composable
private fun FileToolbar(
    files: List<String>,
    currentPath: String,
    menuOpen: Boolean,
    onMenuOpen: () -> Unit,
    onMenuDismiss: () -> Unit,
    onPick: (String) -> Unit,
    onNew: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    isProtected: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box {
            OutlinedButton(
                onClick = onMenuOpen,
                modifier = Modifier.testTag("file_dropdown").heightIn(min = 36.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
            ) {
                Text(
                    currentPath,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = onMenuDismiss) {
                files.forEach { path ->
                    DropdownMenuItem(
                        text = { Text(path, fontFamily = FontFamily.Monospace) },
                        modifier = Modifier.testTag("file_item_$path"),
                        onClick = { onPick(path) },
                    )
                }
            }
        }
        TextButton(onClick = onNew, modifier = Modifier.heightIn(min = 36.dp), contentPadding = PaddingValues(horizontal = 8.dp)) {
            Text("New", maxLines = 1)
        }
        TextButton(
            onClick = onRename,
            enabled = !isProtected,
            modifier = Modifier.heightIn(min = 36.dp),
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) { Text("Rename", maxLines = 1) }
        TextButton(
            onClick = onDelete,
            enabled = !isProtected,
            modifier = Modifier.heightIn(min = 36.dp),
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) { Text("Delete", maxLines = 1) }
    }
}

@Composable
private fun EditorStatusRow(dirty: Boolean, status: String, line: Int, column: Int) {
    val fontScale = LocalDensity.current.fontScale
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height((24f * fontScale).dp)
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (dirty) {
            Text(
                "● unsaved changes — not included in Run",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        } else {
            Text(
                "Status: $status",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            "Ln $line, Col $column",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun EditorViewport(
    modifier: Modifier,
    editor: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    highlight: RustSyntaxHighlight,
    onLayout: (TextLayoutResult) -> Unit,
    vScroll: androidx.compose.foundation.ScrollState,
    hScroll: androidx.compose.foundation.ScrollState,
    onViewportWidth: (Int) -> Unit,
    onViewportHeight: (Int) -> Unit,
    notice: String,
    canRestore: Boolean,
    onRestore: () -> Unit,
) {
    val codeStyle = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        color = RustyPalette.CodeText,
    )
    val lineCount = EditorLogic.lineCount(editor.text)
    val gutterDigits = lineCount.toString().length
    val dividerColor = MaterialTheme.colorScheme.outlineVariant

    Box(
        modifier = modifier
            .testTag("editor_viewport")
            .clip(MaterialTheme.shapes.medium)
            .background(RustyPalette.EditorBackground)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
            .onGloballyPositioned { onViewportHeight(it.size.height) },
    ) {
        Column(Modifier.fillMaxSize().verticalScroll(vScroll)) {
            Row {
                Column(
                    Modifier
                        .background(RustyPalette.GutterBackground)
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
                            color = RustyPalette.CodeMuted,
                            textAlign = TextAlign.End,
                        )
                    }
                }
                Box(
                    Modifier
                        .onGloballyPositioned { onViewportWidth(it.size.width) }
                        .horizontalScroll(hScroll),
                ) {
                    BasicTextField(
                        value = editor,
                        onValueChange = onValueChange,
                        textStyle = codeStyle,
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(RustyPalette.Rust),
                        visualTransformation = highlight,
                        onTextLayout = onLayout,
                        modifier = Modifier.padding(8.dp).testTag("editor_field"),
                    )
                }
            }
        }
        if (notice.isNotEmpty()) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(8.dp)
                    .fillMaxWidth()
                    .zIndex(3f),
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                shape = MaterialTheme.shapes.medium,
                tonalElevation = 3.dp,
                shadowElevation = 4.dp,
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        notice,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f),
                    )
                    if (canRestore) {
                        TextButton(onClick = onRestore) { Text("Restore my version") }
                    }
                }
            }
        }
    }
}

@Composable
private fun AssistantBars(
    editor: TextFieldValue,
    onInsert: (String, Int) -> Unit,
) {
    val (wordStart, wordPrefix) = EditorLogic.wordAt(editor.text, editor.selection.start)
    val completions = if (wordPrefix.isEmpty()) {
        emptyList()
    } else {
        EditorLogic.suggestions(editor.text, editor.selection.start, RustSyntaxHighlight.WORDS)
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 32.dp).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (completions.isEmpty()) {
                Text(
                    "Completions appear as you type",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp),
                )
            } else {
                completions.forEach { word ->
                    OutlinedButton(
                        onClick = {
                            val (text, cursor) = EditorLogic.insert(
                                editor.text,
                                wordStart,
                                editor.selection.start,
                                word,
                            )
                            onInsert(text, cursor)
                        },
                        modifier = Modifier.heightIn(min = 30.dp),
                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 0.dp),
                    ) { Text(word, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelMedium) }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 38.dp).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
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
                        onInsert(text, cursor)
                    },
                    modifier = (if (snippet == "fn ") Modifier.testTag("snippet_fn") else Modifier).heightIn(min = 32.dp),
                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 0.dp),
                ) {
                    Text(snippet, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun EditorActionRow(
    isGraphics: Boolean,
    fileMissing: Boolean,
    compact: Boolean,
    onSave: () -> Unit,
    onRun: () -> Unit,
    onStop: () -> Unit,
    onLogs: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            onClick = onSave,
            enabled = !fileMissing,
            modifier = Modifier.testTag("save_button").heightIn(min = 40.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
        ) { Text("Save", maxLines = 1) }
        Button(
            onClick = onRun,
            modifier = Modifier.testTag("run_button").heightIn(min = 40.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
        ) { Text(if (isGraphics) "Run (graphics)" else "Run", maxLines = 1) }
        OutlinedButton(
            onClick = onStop,
            modifier = Modifier.heightIn(min = 40.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
        ) { Text("Stop", maxLines = 1) }
        if (compact) {
            OutlinedButton(
                onClick = onLogs,
                modifier = Modifier.heightIn(min = 40.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
            ) { Text("Logs", maxLines = 1) }
        }
    }
}

@Composable
private fun OutputPanel(
    modifier: Modifier,
    output: String,
    diagnostics: List<org.rusty.app.compilation.Diagnostic>,
    status: String,
    showRawLog: Boolean,
    onToggleRaw: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onOpenDiagnostic: (org.rusty.app.compilation.Diagnostic) -> Unit,
    input: String,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
) {
    RustyCard(modifier) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Output", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Status: $status",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(
                    onClick = onToggleRaw,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.heightIn(min = 34.dp),
                ) { Text(if (showRawLog) "Diagnostics" else "Raw log", maxLines = 1) }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TextButton(
                    onClick = onCopy,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.heightIn(min = 32.dp),
                ) { Text("Copy log", maxLines = 1) }
                TextButton(
                    onClick = onShare,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.heightIn(min = 32.dp),
                ) { Text("Share log", maxLines = 1) }
            }
            if (status == "Running") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = onInputChange,
                        label = { Text("stdin") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = onSend) { Text("Send", maxLines = 1) }
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(8.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(RustyPalette.EditorBackground)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small),
            ) {
                if (showRawLog) {
                    RawLog(output)
                } else {
                    val parts = remember(output) { EditorLogic.logParts(output) }
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        parts.header.forEach { line ->
                            Text(
                                line,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = RustyPalette.CodeMuted,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                        diagnostics.forEach { diag ->
                            val isError = diag.level == "error" || diag.level == "failure"
                            Text(
                                text = diag.render(),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = if (isError) MaterialTheme.colorScheme.error else RustyPalette.CodeMuted,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = diag.line != null) { onOpenDiagnostic(diag) }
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
                                    color = RustyPalette.CodeText,
                                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                                )
                            }
                        } else if (diagnostics.isEmpty() && parts.header.isEmpty()) {
                            Text(
                                "Program / compiler output appears here.",
                                style = MaterialTheme.typography.bodySmall,
                                color = RustyPalette.CodeMuted,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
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
            color = RustyPalette.CodeText,
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp),
        )
    }
}
