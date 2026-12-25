package org.rusty.app.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import kotlinx.coroutines.CoroutineScope

/** Result file the `:gfx` process writes its outcome to, next to the project. */
private const val RESULT_FILE = ".rusty-graphics-result"
private const val DEFAULT_FONT_SP = 13f
private const val MIN_FONT_SP = 9f
private const val MAX_FONT_SP = 24f
private const val SHEET_HEADER_DP = 48
private const val ACCESSORY_DP = 48

private val ACCESSORY_TOKENS = listOf(
    "{", "}", "(", ")", "[", "]", ";", ":", "\"", "&", "|", "->", "::",
)

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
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
    var topMenu by remember { mutableStateOf(false) }
    var outputMenu by remember { mutableStateOf(false) }
    var showNewFile by remember { mutableStateOf(false) }
    var newFileName by remember { mutableStateOf("") }
    var showRename by remember { mutableStateOf(false) }
    var renameName by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }
    var showRawLog by remember { mutableStateOf(false) }
    var followCaret by remember(project) { mutableStateOf(false) }
    var editorFocused by remember { mutableStateOf(false) }
    var wordWrap by rememberSaveable { mutableStateOf(false) }
    var fontSize by rememberSaveable { mutableStateOf(DEFAULT_FONT_SP) }
    var sheetFraction by rememberSaveable { mutableStateOf(0f) }
    var input by remember { mutableStateOf("") }
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var viewportWidth by remember { mutableIntStateOf(0) }
    var viewportHeight by remember { mutableIntStateOf(0) }
    val undoStack = remember(project) { mutableStateListOf<TextFieldValue>() }
    val redoStack = remember(project) { mutableStateListOf<TextFieldValue>() }
    val padPx = with(LocalDensity.current) { 8.dp.roundToPx() }
    val bottomReservePx = with(LocalDensity.current) { (SHEET_HEADER_DP + 8).dp.roundToPx() }

    fun clearSnapshot() {
        snapshotText = null
        snapshotDiskText = null
        snapshotPath = null
    }

    fun refreshFiles() {
        files = manager.listFiles(project)
    }

    fun clearHistory() {
        undoStack.clear()
        redoStack.clear()
    }

    fun recordHistory(previous: TextFieldValue, nextText: String) {
        if (previous.text == nextText) return
        undoStack.add(previous)
        if (undoStack.size > 80) undoStack.removeAt(0)
        redoStack.clear()
    }

    fun insertReplacement(start: Int, end: Int, replacement: String, cursorOffset: Int) {
        val source = editor.text
        val s = start.coerceIn(0, source.length)
        val e = end.coerceIn(s, source.length)
        val text = source.substring(0, s) + replacement + source.substring(e)
        recordHistory(editor, text)
        editor = TextFieldValue(
            text,
            selection = TextRange((s + cursorOffset).coerceIn(0, text.length)),
        )
        followCaret = true
    }

    fun insertToken(token: String) {
        val s = minOf(editor.selection.start, editor.selection.end)
        val e = maxOf(editor.selection.start, editor.selection.end)
        if (token == "\"") {
            insertReplacement(s, e, "\"\"", 1)
        } else {
            insertReplacement(s, e, token, token.length)
        }
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        val current = editor
        val previous = undoStack.removeAt(undoStack.lastIndex)
        redoStack.add(current)
        editor = previous
        followCaret = true
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        val current = editor
        val next = redoStack.removeAt(redoStack.lastIndex)
        undoStack.add(current)
        editor = next
        followCaret = true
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
        clearHistory()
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
        clearHistory()
        val start = EditorLogic.offsetOf(text, diag.line ?: 1, diag.column ?: 1)
        val end = if (diag.endLine != null) {
            EditorLogic.offsetOf(text, diag.endLine, diag.endColumn ?: 1)
        } else {
            start
        }
        editor = TextFieldValue(text, selection = TextRange(start, maxOf(start, end)))
        notice = ""
        followCaret = true
        sheetFraction = 0f
    }

    /** M2b: Run never saves; it builds from the saved bytes on disk. */
    fun runFromDisk() {
        if (isGraphics) runner.runGraphics(project) else runner.run(project)
    }

    val onEditorValueChange: (TextFieldValue) -> Unit = remember(project) {
        { newValue ->
            val previous = editor
            val adjusted = EditorLogic.autoIndent(previous.text, newValue.text)
            val next = if (adjusted == newValue.text) {
                newValue
            } else {
                val delta = adjusted.length - newValue.text.length
                TextFieldValue(adjusted, selection = TextRange(newValue.selection.end + delta))
            }
            recordHistory(previous, next.text)
            editor = next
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
                                clearHistory()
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
            delay(400)
        }
    }

    // Transient user-action notices auto-dismiss so the overlay never lingers over code.
    LaunchedEffect(notice) {
        val shown = notice
        val transient = shown.startsWith("saved ") || shown.startsWith("created ") ||
            shown.startsWith("renamed ") || shown.startsWith("deleted ") ||
            shown == "log copied"
        if (transient) {
            delay(2500)
            if (notice == shown) notice = ""
        }
    }

    val dirty = editor.text != savedText
    val canRestore = snapshotPath == currentPath &&
        EditorSync.canRestore(snapshotText, snapshotDiskText, savedText, fileMissing)
    val hasError = diagnostics.any { it.level == "error" || it.level == "failure" } ||
        status.startsWith("Compile failed") ||
        status.startsWith("Error") ||
        status.startsWith("Failed") ||
        status.contains("panicked") ||
        (status.startsWith("Exited with code") && !status.startsWith("Exited with code 0"))
    LaunchedEffect(hasError) {
        if (hasError) sheetFraction = 1f
    }
    LaunchedEffect(status) {
        if (status == "Compiling") sheetFraction = 0f
    }

    val filesSnapshot = files
    // Read runner flows in the outer composition scope so the probe SideEffect reruns when
    // they change (they are also passed into the inner BoxWithConstraints content scope).
    val probeStatus = status
    val probeOutput = output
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
    LaunchedEffect(editor.selection, textLayout, viewportWidth, viewportHeight, followCaret, wordWrap) {
        if (!followCaret) return@LaunchedEffect
        val layout = textLayout ?: return@LaunchedEffect
        if (layout.layoutInput.text.text != editor.text) return@LaunchedEffect
        if (editor.text.isEmpty() || viewportWidth == 0 || viewportHeight == 0) {
            followCaret = false
            return@LaunchedEffect
        }
        val offset = editor.selection.start.coerceIn(0, editor.text.length)
        if (!wordWrap) {
            val caret = layout.getCursorRect(offset)
            EditorLogic.followScroll(
                start = (caret.left + padPx).toInt(),
                end = (caret.right + padPx).toInt(),
                viewport = viewportWidth,
                scroll = hScroll.value,
            )?.let { hScroll.scrollTo(it) }
        }
        val line = layout.getLineForOffset(offset)
        EditorLogic.followScroll(
            start = (layout.getLineTop(line) + padPx).toInt(),
            end = (layout.getLineBottom(line) + padPx).toInt(),
            viewport = (viewportHeight - bottomReservePx).coerceAtLeast(1),
            scroll = vScroll.value,
        )?.let { vScroll.scrollTo(it) }
        followCaret = false
    }

    val (line, column) = EditorLogic.position(editor.text, editor.selection.start)

    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val density = LocalDensity.current
        val imeOpen = WindowInsets.ime.getBottom(density) > 0
        val accessoryVisible = imeOpen || editorFocused
        val collapsedHeight = SHEET_HEADER_DP.dp
        val expandedSheetHeight = minOf(maxHeight * 0.62f, 420.dp)
        val sheetHeight = collapsedHeight + (expandedSheetHeight - collapsedHeight) * sheetFraction
        val dragRange = with(density) {
            (expandedSheetHeight - collapsedHeight).toPx().coerceAtLeast(1f)
        }
        val currentDragRange = rememberUpdatedState(dragRange)
        val dragState = rememberDraggableState { delta ->
            sheetFraction = (sheetFraction - delta / currentDragRange.value).coerceIn(0f, 1f)
        }
        val running = status == "Running" || status.startsWith("Running ")
        val tabFiles = if (currentPath in files) files else listOf(currentPath) + files

        Column(Modifier.fillMaxSize()) {
            EditorTopBar(
                projectName = project.name,
                currentPath = currentPath,
                isGraphics = isGraphics,
                isRunning = running,
                fileMissing = fileMissing,
                topMenuOpen = topMenu,
                onMenuOpen = { topMenu = true },
                onMenuDismiss = { topMenu = false },
                onBack = {
                    EditorBufferStore.clear()
                    onBack()
                },
                onSave = { saveCurrent() },
                onRun = { runFromDisk() },
                onStop = { runner.stop() },
                onNewFile = {
                    topMenu = false
                    newFileName = ""
                    showNewFile = true
                },
                onRename = {
                    topMenu = false
                    renameName = currentPath.substringAfterLast('/')
                    showRename = true
                },
                onDelete = {
                    topMenu = false
                    confirmDelete = true
                },
                isProtected = manager.isProtected(currentPath),
                wordWrap = wordWrap,
                onToggleWordWrap = {
                    topMenu = false
                    wordWrap = !wordWrap
                },
                fontSize = fontSize,
                onResetZoom = {
                    topMenu = false
                    fontSize = DEFAULT_FONT_SP
                    followCaret = true
                },
                cargoHint = currentPath == "Cargo.toml",
            )
            FileTabs(
                tabs = tabFiles,
                currentPath = currentPath,
                dirty = dirty,
                menuOpen = fileMenu,
                onMenuOpen = { fileMenu = true },
                onMenuDismiss = { fileMenu = false },
                onPick = { path ->
                    fileMenu = false
                    loadFile(path)
                },
            )
            Box(Modifier.fillMaxSize().weight(1f)) {
                EditorViewport(
                    modifier = Modifier.fillMaxSize(),
                    editor = editor,
                    onValueChange = onEditorValueChange,
                    highlight = highlight,
                    onLayout = onEditorLayout,
                    textLayout = textLayout,
                    vScroll = vScroll,
                    hScroll = hScroll,
                    wordWrap = wordWrap,
                    fontSize = fontSize,
                    onZoom = { factor ->
                        fontSize = (fontSize * factor).coerceIn(MIN_FONT_SP, MAX_FONT_SP)
                        followCaret = true
                    },
                    onFocusChanged = { editorFocused = it },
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
                            clearHistory()
                            followCaret = true
                        }
                    },
                    bottomInset = SHEET_HEADER_DP.dp,
                )
                OutputSheet(
                    modifier = Modifier.align(Alignment.BottomCenter),
                    height = sheetHeight,
                    fraction = sheetFraction,
                    dragState = dragState,
                    onDragStopped = {
                        sheetFraction = if (sheetFraction > 0.32f) 1f else 0f
                    },
                    dirty = dirty,
                    status = status,
                    line = line,
                    column = column,
                    hasError = hasError,
                    output = output,
                    diagnostics = diagnostics,
                    showRawLog = showRawLog,
                    onToggleRaw = {
                        outputMenu = false
                        showRawLog = !showRawLog
                    },
                    onCopy = {
                        outputMenu = false
                        clipboard.setText(AnnotatedString(output))
                        notice = "log copied"
                    },
                    onShare = {
                        outputMenu = false
                        val send = Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, output)
                        context.startActivity(Intent.createChooser(send, "Share log"))
                    },
                    menuOpen = outputMenu,
                    onMenuOpen = { outputMenu = true },
                    onMenuDismiss = { outputMenu = false },
                    onToggleSheet = {
                        sheetFraction = if (sheetFraction > 0.5f) 0f else 1f
                    },
                    onOpenDiagnostic = { diag -> openDiagnostic(diag) },
                    input = input,
                    onInputChange = { input = it },
                    onSend = {
                        runner.sendInput(input)
                        input = ""
                    },
                )
            }
            if (accessoryVisible) {
                EditorAccessoryRow(
                    editor = editor,
                    canUndo = undoStack.isNotEmpty(),
                    canRedo = redoStack.isNotEmpty(),
                    onUndo = { undo() },
                    onRedo = { redo() },
                    onToken = { token -> insertToken(token) },
                    onSnippet = { snippet ->
                        val s = minOf(editor.selection.start, editor.selection.end)
                        val e = maxOf(editor.selection.start, editor.selection.end)
                        val (text, cursor) = EditorLogic.insert(editor.text, s, e, snippet)
                        insertReplacement(s, e, snippet, cursor - s)
                        // EditorLogic.insert result is equivalent; keystroke history stays.
                        if (editor.text != text) {
                            editor = TextFieldValue(text, selection = TextRange(cursor))
                        }
                    },
                    onCompletion = { word, wordStart, cursor ->
                        insertReplacement(wordStart, cursor, word, word.length)
                    },
                )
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
                            clearHistory()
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
                            clearHistory()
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EditorTopBar(
    projectName: String,
    currentPath: String,
    isGraphics: Boolean,
    isRunning: Boolean,
    fileMissing: Boolean,
    topMenuOpen: Boolean,
    onMenuOpen: () -> Unit,
    onMenuDismiss: () -> Unit,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onRun: () -> Unit,
    onStop: () -> Unit,
    onNewFile: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    isProtected: Boolean,
    wordWrap: Boolean,
    onToggleWordWrap: () -> Unit,
    fontSize: Float,
    onResetZoom: () -> Unit,
    cargoHint: Boolean,
) {
    Surface(
        color = RustyPalette.Surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("back_button")
                    .semantics { contentDescription = "← Back" },
            ) {
                Icon(RustyIcons.Back, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
            }
            Column(
                modifier = Modifier.weight(1f).padding(horizontal = 2.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    projectName + if (isGraphics) " · wgpu" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.basicMarquee(),
                )
                Text(
                    currentPath,
                    style = MaterialTheme.typography.titleSmall,
                    fontFamily = FontFamily.Monospace,
                    color = if (fileMissing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.basicMarquee(),
                )
            }
            AiActiveIndicator(compact = true)
            IconButton(
                onClick = onSave,
                enabled = !fileMissing,
                modifier = Modifier.size(48.dp).testTag("save_button"),
            ) {
                Icon(
                    RustyIcons.Save,
                    contentDescription = "Save",
                    tint = if (fileMissing) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                    else MaterialTheme.colorScheme.onSurface,
                )
            }
            IconButton(
                onClick = { if (isRunning) onStop() else onRun() },
                modifier = Modifier.size(48.dp).testTag("run_button"),
            ) {
                Icon(
                    if (isRunning) RustyIcons.Stop else RustyIcons.Play,
                    contentDescription = if (isRunning) "Stop" else "Run",
                    tint = if (isRunning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
            Box {
                IconButton(
                    onClick = onMenuOpen,
                    modifier = Modifier.size(48.dp).testTag("editor_overflow"),
                ) {
                    Icon(
                        RustyIcons.More,
                        contentDescription = "More options",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = topMenuOpen, onDismissRequest = onMenuDismiss) {
                    DropdownMenuItem(
                        text = { Text("New file") },
                        onClick = onNewFile,
                    )
                    DropdownMenuItem(
                        text = { Text("Rename file") },
                        enabled = !isProtected,
                        onClick = onRename,
                    )
                    DropdownMenuItem(
                        text = { Text("Delete file", color = MaterialTheme.colorScheme.error) },
                        enabled = !isProtected,
                        onClick = onDelete,
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Word wrap: ${if (wordWrap) "On" else "Off"}") },
                        onClick = onToggleWordWrap,
                    )
                    if (fontSize != DEFAULT_FONT_SP) {
                        DropdownMenuItem(
                            text = { Text("Reset zoom (${DEFAULT_FONT_SP.toInt()}sp)") },
                            onClick = onResetZoom,
                        )
                    }
                    if (cargoHint) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "Cargo.toml: bad manifest fails the build",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            enabled = false,
                            onClick = {},
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FileTabs(
    tabs: List<String>,
    currentPath: String,
    dirty: Boolean,
    menuOpen: Boolean,
    onMenuOpen: () -> Unit,
    onMenuDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    Surface(
        color = RustyPalette.Surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f).fillMaxHeight().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.forEach { path ->
                    val selected = path == currentPath
                    val label = if (path.contains('/')) path.substringAfterLast('/') else path
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .widthIn(min = 48.dp)
                            .testTag("file_tab_$path")
                            .drawBehind {
                                if (selected) {
                                    drawRect(
                                        color = RustyPalette.Rust,
                                        topLeft = Offset(0f, size.height - 2.dp.toPx()),
                                        size = Size(size.width, 2.dp.toPx()),
                                    )
                                }
                            }
                            .clickable { onPick(path) }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(
                                label,
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace,
                                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                            if (selected && dirty) {
                                Box(
                                    Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(RustyPalette.Rust),
                                )
                            }
                        }
                    }
                }
            }
            Box {
                IconButton(
                    onClick = onMenuOpen,
                    modifier = Modifier.size(48.dp).testTag("file_dropdown"),
                ) {
                    Icon(
                        RustyIcons.Files,
                        contentDescription = "All files",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = onMenuDismiss) {
                    tabs.forEach { path ->
                        DropdownMenuItem(
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(path, fontFamily = FontFamily.Monospace)
                                    if (path == currentPath && dirty) {
                                        Box(
                                            Modifier.size(6.dp).clip(CircleShape).background(RustyPalette.Rust),
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.testTag("file_item_$path"),
                            onClick = { onPick(path) },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EditorViewport(
    modifier: Modifier,
    editor: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    highlight: RustSyntaxHighlight,
    onLayout: (TextLayoutResult) -> Unit,
    textLayout: TextLayoutResult?,
    vScroll: androidx.compose.foundation.ScrollState,
    hScroll: androidx.compose.foundation.ScrollState,
    wordWrap: Boolean,
    fontSize: Float,
    onZoom: (Float) -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    onViewportWidth: (Int) -> Unit,
    onViewportHeight: (Int) -> Unit,
    notice: String,
    canRestore: Boolean,
    onRestore: () -> Unit,
    bottomInset: Dp,
) {
    val codeStyle = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        color = RustyPalette.CodeText,
        fontSize = fontSize.sp,
        lineHeight = (fontSize * 1.4f).sp,
    )
    val logicalCount = EditorLogic.lineCount(editor.text)
    val gutterDigits = logicalCount.toString().length
    val divider = MaterialTheme.colorScheme.outlineVariant
    val (cursorLine, _) = EditorLogic.position(editor.text, editor.selection.start)
    val currentOnZoom = rememberUpdatedState(onZoom)
    val padDp = 8.dp

    Box(
        modifier = modifier
            .testTag("editor_viewport")
            .background(RustyPalette.EditorBackground)
            .onGloballyPositioned { onViewportHeight(it.size.height) }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } >= 2) {
                            val zoom = event.calculateZoom()
                            if (zoom != 1f) currentOnZoom.value(zoom)
                            event.changes.forEach { if (it.pressed) it.consume() }
                        }
                        if (event.changes.none { it.pressed }) break
                    }
                }
            },
    ) {
        Column(Modifier.fillMaxSize().verticalScroll(vScroll)) {
            Row(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .background(RustyPalette.GutterBackground)
                        .drawBehind {
                            val x = size.width - 1.dp.toPx()
                            drawLine(divider, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                        }
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                ) {
                    val layout = textLayout
                    // One multi-line Text keeps the gutter's line height identical to BasicTextField.
                    val gutterLabels: List<Pair<String, Boolean>> =
                        if (!wordWrap || layout == null || layout.layoutInput.text.text != editor.text) {
                            (1..logicalCount).map { n ->
                                n.toString().padStart(gutterDigits) to (n == cursorLine)
                            }
                        } else {
                            var lastLogical = -1
                            (0 until layout.lineCount).map { visual ->
                                val offset = layout.getLineStart(visual).coerceIn(0, editor.text.length)
                                val logical = EditorLogic.position(editor.text, offset).first
                                val label = if (logical != lastLogical) {
                                    logical.toString().padStart(gutterDigits)
                                } else {
                                    ""
                                }
                                lastLogical = logical
                                label to (logical == cursorLine)
                            }
                        }
                    val gutterText = buildAnnotatedString {
                        gutterLabels.forEachIndexed { index, (label, current) ->
                            if (index > 0) append("\n")
                            val start = length
                            append(label)
                            if (current) {
                                addStyle(
                                    SpanStyle(color = RustyPalette.Rust),
                                    start,
                                    length,
                                )
                            }
                        }
                    }
                    Text(
                        text = gutterText,
                        style = codeStyle.copy(color = RustyPalette.CodeMuted),
                        textAlign = TextAlign.End,
                    )
                }
                val highlightColor = RustyPalette.Rust.copy(alpha = 0.10f)
                val codeModifier = Modifier
                    .weight(1f)
                    .then(if (wordWrap) Modifier else Modifier.horizontalScroll(hScroll))
                    .onGloballyPositioned { onViewportWidth(it.size.width) }
                    .drawBehind {
                        val layout = textLayout ?: return@drawBehind
                        if (layout.layoutInput.text.text != editor.text || editor.text.isEmpty()) return@drawBehind
                        val offset = editor.selection.start.coerceIn(0, editor.text.length)
                        val visual = layout.getLineForOffset(offset)
                        val pad = padDp.toPx()
                        val top = pad + layout.getLineTop(visual)
                        val bottom = pad + layout.getLineBottom(visual)
                        drawRect(
                            color = highlightColor,
                            topLeft = Offset(0f, top),
                            size = Size(size.width, (bottom - top).coerceAtLeast(1f)),
                        )
                    }
                Box(codeModifier) {
                    BasicTextField(
                        value = editor,
                        onValueChange = onValueChange,
                        textStyle = codeStyle,
                        cursorBrush = SolidColor(RustyPalette.Rust),
                        visualTransformation = highlight,
                        onTextLayout = onLayout,
                        modifier = Modifier
                            .then(if (wordWrap) Modifier.fillMaxWidth() else Modifier)
                            .padding(padDp)
                            .testTag("editor_field")
                            .onFocusChanged { onFocusChanged(it.isFocused) },
                    )
                }
            }
            Spacer(Modifier.height(bottomInset))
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
private fun EditorAccessoryRow(
    editor: TextFieldValue,
    canUndo: Boolean,
    canRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onToken: (String) -> Unit,
    onSnippet: (String) -> Unit,
    onCompletion: (String, Int, Int) -> Unit,
) {
    val cursor = editor.selection.start.coerceIn(0, editor.text.length)
    val (wordStart, wordPrefix) = EditorLogic.wordAt(editor.text, cursor)
    val completions = if (wordPrefix.isEmpty()) {
        emptyList()
    } else {
        EditorLogic.suggestions(editor.text, cursor, RustSyntaxHighlight.WORDS)
    }
    Surface(
        color = RustyPalette.Surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().testTag("editor_accessory"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(ACCESSORY_DP.dp)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            AccessoryKey("Tab", Modifier.testTag("accessory_tab")) { onToken("    ") }
            IconButton(
                onClick = onUndo,
                enabled = canUndo,
                modifier = Modifier.size(48.dp).testTag("accessory_undo"),
            ) {
                Icon(
                    RustyIcons.Undo,
                    contentDescription = "Undo",
                    tint = if (canUndo) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                )
            }
            IconButton(
                onClick = onRedo,
                enabled = canRedo,
                modifier = Modifier.size(48.dp).testTag("accessory_redo"),
            ) {
                Icon(
                    RustyIcons.Redo,
                    contentDescription = "Redo",
                    tint = if (canRedo) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                )
            }
            if (completions.isNotEmpty()) {
                completions.forEach { word ->
                    AccessoryKey(
                        label = word,
                        modifier = Modifier.testTag("completion_$word"),
                        onClick = { onCompletion(word, wordStart, cursor) },
                    )
                }
            } else {
                // Keep the old fn snippet shortcut available without the removed placeholder row.
                AccessoryKey(
                    label = "fn ",
                    modifier = Modifier.testTag("snippet_fn"),
                    onClick = { onSnippet("fn ") },
                )
                ACCESSORY_TOKENS.forEach { token ->
                    AccessoryKey(
                        label = token,
                        onClick = { onToken(token) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AccessoryKey(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .height(48.dp)
            .widthIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 3.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = RustyPalette.SurfaceHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxHeight(),
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun OutputSheet(
    modifier: Modifier,
    height: Dp,
    fraction: Float,
    dragState: androidx.compose.foundation.gestures.DraggableState,
    onDragStopped: suspend CoroutineScope.(Float) -> Unit,
    dirty: Boolean,
    status: String,
    line: Int,
    column: Int,
    hasError: Boolean,
    output: String,
    diagnostics: List<org.rusty.app.compilation.Diagnostic>,
    showRawLog: Boolean,
    onToggleRaw: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    menuOpen: Boolean,
    onMenuOpen: () -> Unit,
    onMenuDismiss: () -> Unit,
    onToggleSheet: () -> Unit,
    onOpenDiagnostic: (org.rusty.app.compilation.Diagnostic) -> Unit,
    input: String,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
) {
    val expanded = fraction > 0.5f
    val statusLabel = status.substringBefore(" (")
    val statusColor = when {
        hasError -> MaterialTheme.colorScheme.error
        status == "Running" || status == "Compiling" -> MaterialTheme.colorScheme.primary
        status == "Idle" -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .testTag("output_sheet"),
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        color = RustyPalette.Surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 4.dp,
        shadowElevation = 8.dp,
    ) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(SHEET_HEADER_DP.dp)
                        .draggable(
                            state = dragState,
                            orientation = Orientation.Vertical,
                            onDragStopped = onDragStopped,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(onClick = onToggleSheet)
                            .padding(start = 12.dp, end = 4.dp, top = 5.dp),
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
                                statusLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = statusColor,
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
                    if (expanded) {
                        Box {
                            IconButton(
                                onClick = onMenuOpen,
                                modifier = Modifier.size(48.dp).testTag("output_menu"),
                            ) {
                                Icon(
                                    RustyIcons.More,
                                    contentDescription = "Output menu",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = onMenuDismiss) {
                                DropdownMenuItem(
                                    text = { Text("Copy log") },
                                    onClick = onCopy,
                                )
                                DropdownMenuItem(
                                    text = { Text("Share log") },
                                    onClick = onShare,
                                )
                                DropdownMenuItem(
                                    text = { Text(if (showRawLog) "Diagnostics" else "Raw log") },
                                    onClick = onToggleRaw,
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = onToggleSheet,
                        modifier = Modifier.size(48.dp).testTag("output_sheet_toggle"),
                    ) {
                        Icon(
                            if (expanded) RustyIcons.ChevronDown else RustyIcons.ChevronUp,
                            contentDescription = if (expanded) "Collapse output" else "Expand output",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (fraction > 0.05f) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    if (status == "Running") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp),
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
                            Button(onClick = onSend, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Send", maxLines = 1)
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(8.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(RustyPalette.EditorBackground)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small),
                    ) {
                        if (showRawLog) {
                            SelectionContainer {
                                Text(
                                    output.ifEmpty { "Program / compiler output appears here." },
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = RustyPalette.CodeText,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState())
                                        .padding(8.dp),
                                )
                            }
                        } else {
                            val parts = remember(output) { EditorLogic.logParts(output) }
                            Column(
                                Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(4.dp),
                            ) {
                                diagnostics.forEachIndexed { index, diag ->
                                    val isError = diag.level == "error" || diag.level == "failure"
                                    Text(
                                        text = diag.render(),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = if (isError) MaterialTheme.colorScheme.error else RustyPalette.CodeMuted,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("diagnostic_$index")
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
                                } else if (diagnostics.isEmpty()) {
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
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 4.dp)
                    .width(32.dp)
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.outline),
            )
        }
    }
}
