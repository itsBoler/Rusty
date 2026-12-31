package org.rusty.app.ui

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.rusty.app.R
import org.rusty.app.GraphicsExit
import org.rusty.app.RustyApp
import org.rusty.app.UiPolicy
import org.rusty.app.UiProbe
import org.json.JSONObject
import org.rusty.app.compilation.Diagnostic
import org.rusty.app.graphics.GraphicsScreenshot
import org.rusty.app.graphics.GraphicsSessionClient
import org.rusty.app.projects.EditorBufferStore
import org.rusty.app.projects.EditorDiskWatcher
import org.rusty.app.projects.EditorLogic
import org.rusty.app.projects.EditorSearchLogic
import org.rusty.app.projects.EditorSync
import org.rusty.app.projects.ProjectManager
import org.rusty.app.projects.ProjectRunnerController
import org.rusty.app.projects.TabState
import org.rusty.app.projects.WorkspaceState
import org.rusty.app.terminal.RustyTerminalSession

/** Result file the `:gfx` process writes its outcome to, next to the project. */
private const val RESULT_FILE = ".rusty-graphics-result"
private const val DEFAULT_FONT_SP = 13f
private const val MIN_FONT_SP = 9f
private const val MAX_FONT_SP = 24f
private const val ACCESSORY_DP = 48
private const val DEFAULT_TERMINAL_FRACTION = 0.42f
private const val MIN_TERMINAL_FRACTION = 0.22f
private const val MAX_TERMINAL_FRACTION = 0.85f

private val ACCESSORY_TOKENS = listOf(
    "{", "}", "(", ")", "[", "]", ";", ":", "\"", "&", "|", "->", "::",
)

private data class TabDraft(
    val editor: TextFieldValue,
    val savedText: String,
    val fileMissing: Boolean,
    val snapshotText: String?,
    val snapshotDiskText: String?,
    val snapshotPath: String?,
    val notice: String,
)

private data class FindHit(
    val path: String,
    val start: Int,
    val end: Int,
    val line: Int,
    val column: Int,
    val lineText: String,
)

private data class FindReplaceResult(
    val total: Int,
    val files: Int,
    val currentText: String?,
    val drafts: Map<String, TabDraft>,
)

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun EditorScreen(
    manager: ProjectManager,
    runner: ProjectRunnerController,
    project: ProjectManager.Project,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit = {},
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val domain = (appContext as RustyApp).domain
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val imeOpen = WindowInsets.ime.getBottom(density) > 0

    val status by runner.status.collectAsState()
    val output by runner.output.collectAsState()
    val diagnostics by runner.diagnostics.collectAsState()
    val graphicsLaunch by runner.graphicsLaunch.collectAsState()

    val workspace = remember(project.name) { domain.workspace.load(project.name) }
    val restored = remember(project) { EditorBufferStore.get(project.name) }
    val isResumed by rememberIsResumed()
    val highlight = remember { RustSyntaxHighlight() }
    val isGraphics = project.kind == ProjectManager.Kind.Graphics
    val initialFiles = remember(project.name) { runCatching { manager.listFiles(project) }.getOrDefault(emptyList()) }
    val initialTabs: List<String> = remember(project.name) {
        val entry = manager.entryPath(project)
        val defaults = buildList {
            add(entry)
            if (File(project.dir, "Cargo.toml").isFile) add("Cargo.toml")
        }
        val saved = workspace.tabs.map { it.path }.filter { it.isNotEmpty() }
        val base = (if (saved.isEmpty()) defaults else saved).toMutableList()
        val active = restored?.path ?: workspace.activeTab?.takeIf { it.isNotEmpty() } ?: base.firstOrNull() ?: manager.entryPath(project)
        if (active !in base) base.add(0, active)
        base.toList()
    }
    val initialPath = remember(project.name) {
        restored?.path ?: workspace.activeTab?.takeIf { it.isNotEmpty() } ?: initialTabs.firstOrNull() ?: manager.entryPath(project)
    }
    val initialText = remember(project) {
        restored?.editorText
            ?: runCatching { manager.readFile(project, initialPath) }.getOrElse { "" }
    }
    val initialTabState = remember(project.name) { workspace.tabs.firstOrNull { it.path == initialPath } }
    val initialCursorStart = initialTabState?.cursorStart?.coerceIn(0, initialText.length) ?: 0
    val initialCursorEnd = initialTabState?.cursorEnd?.coerceIn(0, initialText.length) ?: initialCursorStart

    var files by remember(project.name) { mutableStateOf(initialFiles) }
    var treeEntries by remember(project.name) { mutableStateOf(runCatching { manager.listTree(project) }.getOrDefault(emptyList())) }
    var currentPath by remember(project.name) { mutableStateOf(initialPath) }
    var editor by remember(project) {
        mutableStateOf(TextFieldValue(initialText, selection = TextRange(initialCursorStart, initialCursorEnd)))
    }
    var savedText by remember(project) { mutableStateOf(restored?.savedText ?: initialText) }
    var notice by remember(project) { mutableStateOf(restored?.notice ?: "") }
    var fileMissing by remember(project) { mutableStateOf(restored?.fileMissing ?: false) }
    var snapshotText by remember(project) { mutableStateOf(restored?.snapshotText) }
    var snapshotDiskText by remember(project) { mutableStateOf(restored?.snapshotDiskText) }
    var snapshotPath by remember(project) { mutableStateOf(restored?.snapshotPath) }
    var openTabs by remember(project.name) { mutableStateOf<List<String>>(initialTabs) }
    var tabStates by remember(project.name) { mutableStateOf(workspace.tabs.associateBy { it.path }) }
    var tabDrafts by remember(project.name) { mutableStateOf<Map<String, TabDraft>>(emptyMap()) }
    var expandedFolders by remember(project.name) { mutableStateOf(workspace.expandedFolders) }
    var drawerOpen by remember { mutableStateOf(false) }
    var fileMenu by remember { mutableStateOf(false) }
    var topMenu by remember { mutableStateOf(false) }
    var exporting by remember(project.name) { mutableStateOf(false) }
    var showNewFile by remember { mutableStateOf(false) }
    var newFileName by remember { mutableStateOf("") }
    var showRename by remember { mutableStateOf(false) }
    var renameName by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }
    var showGoToLine by remember { mutableStateOf(false) }
    var goToLineInput by remember { mutableStateOf("") }
    var goToLineError by remember { mutableStateOf("") }
    var findOpen by remember(project.name) { mutableStateOf(false) }
    var findQuery by remember(project.name) { mutableStateOf("") }
    var replaceQuery by remember(project.name) { mutableStateOf("") }
    var findCase by remember(project.name) { mutableStateOf(false) }
    var findWord by remember(project.name) { mutableStateOf(false) }
    var findProject by remember(project.name) { mutableStateOf(false) }
    var findIndex by remember(project.name) { mutableIntStateOf(0) }
    var projectFindHits by remember(project.name) { mutableStateOf<List<FindHit>>(emptyList()) }
    var followCaret by remember(project) { mutableStateOf(false) }
    var editorFocused by remember { mutableStateOf(false) }
    var terminalFocused by remember { mutableStateOf(false) }
    var terminalCtrl by remember { mutableStateOf(false) }
    var wordWrap by remember(project.name) { mutableStateOf(workspace.wordWrap) }
    var fontSize by remember(project.name) { mutableStateOf(workspace.fontSize) }
    var terminalOpen by remember(project.name) { mutableStateOf(workspace.terminalOpen) }
    var terminalCollapsed by remember(project.name) { mutableStateOf(workspace.terminalCollapsed) }
    var terminalFraction by remember(project.name) {
        mutableStateOf(workspace.terminalFraction.coerceIn(MIN_TERMINAL_FRACTION, MAX_TERMINAL_FRACTION))
    }
    var terminalMaximized by remember(project.name) { mutableStateOf(workspace.terminalMaximized) }
    var terminalTab by remember(project.name) { mutableStateOf(workspace.terminalTab) }
    var terminalSession by remember(project.name) { mutableStateOf(domain.terminalSessions.get(project.name)) }
    var aiSeenLen by remember(project.name) { mutableStateOf(workspace.aiLogSeenLen) }
    var aiLogSelection by remember(project.name) { mutableStateOf<String?>(null) }
    var runObserved by remember(project.name) { mutableStateOf(false) }
    var runStdinLine by remember(project.name) { mutableStateOf("") }
    var lastRunStatus by remember(project.name) { mutableStateOf("") }
    var lastRunOutputLen by remember(project.name) { mutableIntStateOf(0) }
    val editorFocusRequester = remember { FocusRequester() }
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    var pendingScroll by remember(project.name) {
        mutableStateOf(initialTabState?.let { it.scrollX to it.scrollY })
    }
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var viewportWidth by remember { mutableIntStateOf(0) }
    var viewportHeight by remember { mutableIntStateOf(0) }
    val undoStack = remember(project) { mutableStateListOf<TextFieldValue>() }
    val redoStack = remember(project) { mutableStateListOf<TextFieldValue>() }
    val padPx = with(LocalDensity.current) { 8.dp.roundToPx() }
    val bottomReservePx = with(LocalDensity.current) { 8.dp.roundToPx() }
    var graphicsVisible by remember(project.name) { mutableStateOf(false) }
    var graphicsPhase by remember(project.name) { mutableStateOf(GraphicsPhase.IDLE) }
    var graphicsError by remember(project.name) { mutableStateOf<String?>(null) }
    var graphicsOutcome by remember(project.name) { mutableStateOf<String?>(null) }
    var graphicsProgramPath by remember(project.name) { mutableStateOf<String?>(null) }
    var graphicsStats by remember(project.name) { mutableStateOf<JSONObject?>(null) }
    var graphicsNotice by remember(project.name) { mutableStateOf<String?>(null) }
    var graphicsMode by remember(project.name) { mutableStateOf(workspace.graphicsMode) }
    var graphicsWindowNorm by remember(project.name) {
        mutableStateOf(
            WindowNorm(
                x = workspace.graphicsWinX,
                y = workspace.graphicsWinY,
                w = workspace.graphicsWinW,
                h = workspace.graphicsWinH,
            ),
        )
    }
    var graphicsMaximized by remember(project.name) { mutableStateOf(workspace.graphicsWinMaximized) }
    var graphicsMinimized by remember(project.name) { mutableStateOf(false) }
    var graphicsButtonPortraitX by remember(project.name) { mutableStateOf(workspace.graphicsButtonPortraitX) }
    var graphicsButtonPortraitY by remember(project.name) { mutableStateOf(workspace.graphicsButtonPortraitY) }
    var graphicsButtonLandscapeX by remember(project.name) { mutableStateOf(workspace.graphicsButtonLandscapeX) }
    var graphicsButtonLandscapeY by remember(project.name) { mutableStateOf(workspace.graphicsButtonLandscapeY) }
    var graphicsFpsOverlay by remember(project.name) { mutableStateOf(workspace.graphicsFpsOverlay) }
    var graphicsOrientation by remember(project.name) {
        mutableStateOf(ViewportOrientation.fromStorage(workspace.graphicsOrientation))
    }
    var graphicsPendingRestart by remember(project.name) { mutableStateOf(false) }
    var graphicsWaitingForFrames by remember(project.name) { mutableStateOf(false) }
    var graphicsIgnoreNextLaunch by remember(project.name) { mutableStateOf(false) }
    var graphicsStartCount by remember(project.name) { mutableIntStateOf(0) }
    var graphicsTextureView by remember { mutableStateOf<TextureView?>(null) }
    var graphicsRootWidth by remember { mutableIntStateOf(0) }
    var graphicsRootHeight by remember { mutableIntStateOf(0) }
    val graphicsClient = remember(project.name) { GraphicsSessionClient(appContext, project.name) }
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val graphicsButtonX = if (isLandscape) graphicsButtonLandscapeX else graphicsButtonPortraitX
    val graphicsButtonY = if (isLandscape) graphicsButtonLandscapeY else graphicsButtonPortraitY
    val fileFindHits = remember(editor.text, findQuery, findCase, findWord, currentPath) {
        EditorSearchLogic.findMatches(editor.text, findQuery, findCase, findWord).map { m ->
            FindHit(currentPath, m.start, m.end, m.line, m.column, m.lineText)
        }
    }
    val findHits = if (findProject) projectFindHits else fileFindHits
    val selectedFindIndex = if (findHits.isEmpty()) -1 else findIndex.coerceIn(0, findHits.lastIndex)

    fun clearSnapshot() {
        snapshotText = null
        snapshotDiskText = null
        snapshotPath = null
    }

    fun refreshFiles() {
        files = runCatching { manager.listFiles(project) }.getOrDefault(files)
        treeEntries = runCatching { manager.listTree(project) }.getOrDefault(treeEntries)
    }

    fun refreshInBackground() {
        scope.launch {
            val snap = withContext(Dispatchers.IO) {
                runCatching { manager.listFiles(project) to manager.listTree(project) }.getOrNull()
            }
            if (snap != null) {
                files = snap.first
                treeEntries = snap.second
            }
        }
    }

    fun refreshTreeInBackground() {
        scope.launch {
            val tree = withContext(Dispatchers.IO) {
                runCatching { manager.listTree(project) }.getOrNull()
            }
            if (tree != null && tree != treeEntries) treeEntries = tree
        }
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
        if (token == "\"") insertReplacement(s, e, "\"\"", 1) else insertReplacement(s, e, token, token.length)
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
            tabDrafts = tabDrafts - currentPath
            notice = "saved $currentPath"
            true
        }.getOrElse {
            notice = "save failed: ${it.message}"
            false
        }
    }

    fun saveCurrentTabState() {
        tabStates = tabStates + (
            currentPath to TabState(
                path = currentPath,
                cursorStart = editor.selection.start,
                cursorEnd = editor.selection.end,
                scrollY = vScroll.value,
                scrollX = hScroll.value,
            )
        )
    }

    fun stashCurrentDraft() {
        saveCurrentTabState()
        if (editor.text != savedText || fileMissing || snapshotText != null) {
            tabDrafts = tabDrafts + (
                currentPath to TabDraft(
                    editor = editor,
                    savedText = savedText,
                    fileMissing = fileMissing,
                    snapshotText = snapshotText,
                    snapshotDiskText = snapshotDiskText,
                    snapshotPath = snapshotPath,
                    notice = notice,
                )
            )
        } else {
            tabDrafts = tabDrafts - currentPath
        }
    }

    /** Switch to [path], restoring an unsaved in-memory draft if present. Never writes disk. */
    fun loadFile(path: String, selection: TextRange? = null): Boolean {
        if (path == currentPath) return true
        stashCurrentDraft()
        val state = tabStates[path]
        val draft = tabDrafts[path]
        if (draft != null) {
            tabDrafts = tabDrafts - path
            val text = draft.editor.text
            val start = (selection?.start ?: draft.editor.selection.start).coerceIn(0, text.length)
            val end = (selection?.end ?: draft.editor.selection.end).coerceIn(start, text.length)
            currentPath = path
            editor = TextFieldValue(text, selection = TextRange(start, end))
            savedText = draft.savedText
            fileMissing = draft.fileMissing
            snapshotText = draft.snapshotText
            snapshotDiskText = draft.snapshotDiskText
            snapshotPath = draft.snapshotPath
            notice = draft.notice
        } else {
            val text = runCatching { manager.readFile(project, path) }.getOrElse { "" }
            val start = (selection?.start ?: state?.cursorStart ?: 0).coerceIn(0, text.length)
            val end = (selection?.end ?: state?.cursorEnd ?: start).coerceIn(0, text.length)
            currentPath = path
            editor = TextFieldValue(text, selection = TextRange(start, end))
            savedText = text
            fileMissing = false
            clearSnapshot()
            notice = ""
        }
        clearHistory()
        followCaret = false
        pendingScroll = state?.let { it.scrollX to it.scrollY }
        if (path !in openTabs) openTabs = openTabs + path
        return true
    }

    fun closeTab(path: String) {
        if (openTabs.size <= 1) return
        saveCurrentTabState()
        val remaining = openTabs.filter { it != path }
        openTabs = remaining
        tabStates = tabStates - path
        tabDrafts = tabDrafts - path
        if (currentPath == path) {
            val next = remaining.firstOrNull { it in files } ?: remaining.firstOrNull() ?: manager.entryPath(project)
            currentPath = next
            val draft = tabDrafts[next]
            if (draft != null) {
                tabDrafts = tabDrafts - next
                editor = draft.editor
                savedText = draft.savedText
                fileMissing = draft.fileMissing
                snapshotText = draft.snapshotText
                snapshotDiskText = draft.snapshotDiskText
                snapshotPath = draft.snapshotPath
                notice = draft.notice
            } else {
                val text = runCatching { manager.readFile(project, next) }.getOrElse { "" }
                val state = tabStates[next]
                val start = (state?.cursorStart ?: 0).coerceIn(0, text.length)
                val end = (state?.cursorEnd ?: start).coerceIn(0, text.length)
                editor = TextFieldValue(text, selection = TextRange(start, end))
                savedText = text
                fileMissing = false
                clearSnapshot()
                notice = ""
            }
            clearHistory()
            followCaret = false
            pendingScroll = tabStates[next]?.let { it.scrollX to it.scrollY }
        }
    }

    fun openFind() {
        topMenu = false
        if (!findOpen && findQuery.isBlank() && editor.selection.start != editor.selection.end) {
            val start = minOf(editor.selection.start, editor.selection.end).coerceIn(0, editor.text.length)
            val end = maxOf(editor.selection.start, editor.selection.end).coerceIn(start, editor.text.length)
            findQuery = editor.text.substring(start, end).takeIf { it.isNotEmpty() } ?: findQuery
        }
        findOpen = true
    }

    fun openGoToLine() {
        topMenu = false
        goToLineInput = EditorLogic.position(editor.text, editor.selection.start).first.toString()
        goToLineError = ""
        showGoToLine = true
    }

    fun applyGoToLine() {
        val target = EditorSearchLogic.parseLineTarget(goToLineInput)
        if (target == null) {
            goToLineError = "Use a line number or line:column, for example 42 or 42:7."
            return
        }
        val offset = EditorSearchLogic.offsetForLineColumn(editor.text, target.first, target.second)
        editor = editor.copy(selection = TextRange(offset))
        followCaret = true
        showGoToLine = false
        goToLineError = ""
    }

    fun jumpToFindHit(hit: FindHit) {
        if (hit.path != currentPath) {
            loadFile(hit.path, TextRange(hit.start, hit.end))
        } else {
            val s = hit.start.coerceIn(0, editor.text.length)
            val e = hit.end.coerceIn(s, editor.text.length)
            editor = editor.copy(selection = TextRange(s, e))
        }
        followCaret = true
        if (terminalMaximized) terminalMaximized = false
    }

    fun replaceOneFind() {
        if (findQuery.isEmpty()) return
        val hit = findHits.getOrNull(selectedFindIndex) ?: findHits.firstOrNull()
        if (hit == null) {
            notice = "no matches for $findQuery"
            return
        }
        if (hit.path != currentPath) {
            loadFile(hit.path, TextRange(hit.start, hit.end))
        }
        val source = editor.text
        val s = hit.start.coerceIn(0, source.length)
        val e = hit.end.coerceIn(s, source.length)
        val replacement = replaceQuery
        val updated = source.replaceRange(s, e, replacement)
        recordHistory(editor, updated)
        editor = TextFieldValue(updated, selection = TextRange((s + replacement.length).coerceIn(0, updated.length)))
        followCaret = true
        notice = "replaced 1 in ${hit.path}"
    }

    fun replaceAllCurrent() {
        if (findQuery.isEmpty()) return
        val count = EditorSearchLogic.findMatches(editor.text, findQuery, findCase, findWord).size
        if (count == 0) {
            notice = "no matches for $findQuery"
            return
        }
        val updated = EditorSearchLogic.replaceAll(editor.text, findQuery, replaceQuery, findCase, findWord)
        recordHistory(editor, updated)
        editor = TextFieldValue(updated, selection = TextRange(0))
        followCaret = false
        notice = "replaced $count in $currentPath"
    }

    fun replaceAllFind() {
        if (findQuery.isEmpty()) return
        if (!findProject) {
            replaceAllCurrent()
            return
        }
        val query = findQuery
        val replacement = replaceQuery
        val caseSensitive = findCase
        val wholeWord = findWord
        val paths = files
        val activePath = currentPath
        val activeEditor = editor
        val activeText = editor.text
        val draftsSnapshot = tabDrafts
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                var total = 0
                var changedFiles = 0
                var activeNew: String? = null
                val updatedDrafts = HashMap<String, TabDraft>()
                for (path in paths) {
                    val source = when {
                        path == activePath -> activeText
                        draftsSnapshot[path] != null -> draftsSnapshot.getValue(path).editor.text
                        else -> runCatching { manager.readFile(project, path) }.getOrDefault("")
                    }
                    val updated = EditorSearchLogic.replaceAll(source, query, replacement, caseSensitive, wholeWord)
                    if (updated == source) continue
                    val count = EditorSearchLogic.findMatches(source, query, caseSensitive, wholeWord).size
                    total += count
                    changedFiles++
                    when {
                        path == activePath -> activeNew = updated
                        draftsSnapshot[path] != null -> {
                            val draft = draftsSnapshot.getValue(path)
                            updatedDrafts[path] = draft.copy(
                                editor = draft.editor.copy(text = updated, selection = TextRange(0)),
                            )
                        }
                        else -> runCatching { manager.writeFile(project, path, updated) }
                    }
                }
                FindReplaceResult(total, changedFiles, activeNew, updatedDrafts)
            }
            if (result.currentText != null) {
                recordHistory(activeEditor, result.currentText)
                editor = TextFieldValue(result.currentText, selection = TextRange(0))
                followCaret = false
            }
            if (result.drafts.isNotEmpty()) tabDrafts = tabDrafts + result.drafts
            notice = if (result.total > 0) {
                "replaced ${result.total} in ${result.files} file" + if (result.files == 1) "" else "s"
            } else {
                "no matches for $query"
            }
        }
    }

    fun findStep(delta: Int) {
        if (findHits.isEmpty()) return
        val size = findHits.size
        val current = if (selectedFindIndex < 0) 0 else selectedFindIndex
        val next = ((current + delta) % size + size) % size
        findIndex = next
        jumpToFindHit(findHits[next])
    }

    fun openDiagnostic(diag: Diagnostic) {
        val path = manager.diagnosticPath(project, diag.file) ?: return
        if (path != currentPath) {
            stashCurrentDraft()
            val draft = tabDrafts[path]
            val text = if (draft != null) {
                tabDrafts = tabDrafts - path
                savedText = draft.savedText
                fileMissing = draft.fileMissing
                snapshotText = draft.snapshotText
                snapshotDiskText = draft.snapshotDiskText
                snapshotPath = draft.snapshotPath
                draft.editor.text
            } else {
                val disk = runCatching { manager.readFile(project, path) }.getOrElse { "" }
                savedText = disk
                fileMissing = false
                clearSnapshot()
                disk
            }
            currentPath = path
            if (path !in openTabs) openTabs = openTabs + path
            clearHistory()
            val start = EditorSearchLogic.offsetForLineColumn(text, diag.line ?: 1, diag.column ?: 1)
            val end = if (diag.endLine != null) {
                EditorSearchLogic.offsetForLineColumn(text, diag.endLine, diag.endColumn ?: 1)
            } else {
                start
            }
            editor = TextFieldValue(text, selection = TextRange(start, maxOf(start, end)))
        } else {
            val text = editor.text
            val start = EditorSearchLogic.offsetForLineColumn(text, diag.line ?: 1, diag.column ?: 1)
            val end = if (diag.endLine != null) {
                EditorSearchLogic.offsetForLineColumn(text, diag.endLine, diag.endColumn ?: 1)
            } else {
                start
            }
            editor = TextFieldValue(text, selection = TextRange(start, maxOf(start, end)))
        }
        notice = ""
        followCaret = true
        if (terminalMaximized) terminalMaximized = false
    }

    fun ensureTerminalSession(): RustyTerminalSession? {
        val existing = terminalSession
        if (existing != null && existing.projectDir.absolutePath == project.dir.absolutePath) return existing
        val created = runCatching { domain.terminalSessions.getOrCreate(project) }.getOrNull()
        terminalSession = created
        return created
    }

    fun startRun() {
        if (editor.text != savedText || fileMissing) return
        if (isGraphics) {
            if (graphicsVisible && (graphicsPhase == GraphicsPhase.BUILDING || graphicsPhase == GraphicsPhase.RUNNING)) {
                return
            }
            ensureTerminalSession()
            graphicsIgnoreNextLaunch = false
            graphicsVisible = true
            graphicsPhase = GraphicsPhase.BUILDING
            graphicsError = null
            graphicsOutcome = null
            graphicsStats = null
            graphicsNotice = null
            graphicsPendingRestart = false
            graphicsWaitingForFrames = false
            graphicsMinimized = false
            graphicsMaximized = false
            graphicsProgramPath = null
            val oldOutputLen = output.length
            runner.runGraphics(project)
            runObserved = true
            runStdinLine = ""
            lastRunStatus = ""
            lastRunOutputLen = if (runner.output.value.isEmpty()) 0 else runner.output.value.length
            if (runner.output.value.length != oldOutputLen) lastRunOutputLen = runner.output.value.length
            return
        }
        if (!terminalOpen) {
            terminalOpen = true
            terminalCollapsed = false
        }
        terminalTab = "terminal"
        ensureTerminalSession()
        val oldOutputLen = output.length
        runner.run(project)
        runObserved = true
        runStdinLine = ""
        lastRunStatus = ""
        lastRunOutputLen = if (runner.output.value.isEmpty()) 0 else runner.output.value.length
        if (runner.output.value.length != oldOutputLen) lastRunOutputLen = runner.output.value.length
    }

    fun exportApk() {
        if (exporting) return
        if (!saveCurrent()) return
        exporting = true
        notice = "Exporting APK…"
        scope.launch {
            val result = runner.exportApk(project) { message ->
                scope.launch { notice = "Export: $message" }
            }
            exporting = false
            notice = result.fold(
                onSuccess = { "Exported APK: ${it.absolutePath}" },
                onFailure = { "Export failed: ${it.message}" },
            )
        }
    }

    fun stopRun() {
        if (isGraphics) {
            if (graphicsVisible && graphicsPhase == GraphicsPhase.RUNNING) {
                graphicsPendingRestart = false
                graphicsWaitingForFrames = false
                graphicsClient.stop()
            }
            return
        }
        runner.stop()
    }

    fun graphicsConfig(programPath: String): GraphicsSessionClient.Config =
        GraphicsSessionClient.Config(
            programPath = programPath,
            resultPath = File(project.dir, RESULT_FILE).absolutePath,
            statsPath = File(appContext.filesDir, "mcp/gfx/visible-${project.name}.json").absolutePath,
            outputPath = File(appContext.filesDir, "mcp/gfx/visible-${project.name}.out").absolutePath,
            windowMs = 1000,
        )

    fun startGraphicsProgram(programPath: String) {
        graphicsProgramPath = programPath
        graphicsError = null
        graphicsOutcome = null
        graphicsStats = null
        graphicsNotice = null
        graphicsPhase = GraphicsPhase.BUILDING
        graphicsWaitingForFrames = true
        graphicsMinimized = false
        ensureTerminalSession()
        graphicsClient.start(graphicsConfig(programPath))
    }

    fun finishGraphicsOutcome(rawOutcome: String) {
        val human = GraphicsExit.humanize(rawOutcome)
        if (graphicsPendingRestart) {
            graphicsPendingRestart = false
            val path = graphicsProgramPath
            if (path != null) {
                graphicsError = null
                graphicsOutcome = null
                graphicsStats = null
                graphicsWaitingForFrames = true
                graphicsPhase = GraphicsPhase.RUNNING
                graphicsClient.restart(graphicsConfig(path))
            } else {
                graphicsWaitingForFrames = false
                graphicsPhase = GraphicsPhase.STOPPED
                graphicsOutcome = human
                runner.reportGraphicsOutcome(human)
            }
            return
        }
        val crashed = isGraphicsCrashOutcome(rawOutcome)
        graphicsWaitingForFrames = false
        graphicsOutcome = human
        graphicsError = if (crashed) human else null
        graphicsPhase = if (crashed) GraphicsPhase.CRASHED else GraphicsPhase.STOPPED
        if (crashed) graphicsMinimized = false
        runner.reportGraphicsOutcome(human)
    }

    fun restartGraphicsProgram() {
        val path = graphicsProgramPath ?: return
        if (graphicsPhase == GraphicsPhase.RUNNING) {
            graphicsPendingRestart = true
            graphicsClient.stop()
            return
        }
        if (graphicsPhase != GraphicsPhase.STOPPED && graphicsPhase != GraphicsPhase.CRASHED) return
        if (!runner.beginGraphicsReplay(project)) {
            graphicsNotice = "Project busy — stop it first"
            return
        }
        graphicsPendingRestart = false
        graphicsError = null
        graphicsOutcome = null
        graphicsStats = null
        graphicsNotice = null
        graphicsWaitingForFrames = true
        graphicsMinimized = false
        graphicsPhase = GraphicsPhase.RUNNING
        ensureTerminalSession()?.appendOutput("\r\n--- graphics restart ---\r\n")
        graphicsClient.restart(graphicsConfig(path))
    }

    fun takeGraphicsScreenshot() {
        val view = graphicsTextureView
        if (view == null || !view.isAvailable || !view.isAttachedToWindow) {
            graphicsNotice = "Screenshot unavailable"
            return
        }
        GraphicsScreenshot.capture(appContext, view, project.name) { saved ->
            graphicsNotice = if (saved != null) "Screenshot saved: $saved" else "Screenshot failed"
        }
    }

    fun openTerminalForGraphicsError() {
        if (graphicsMode == "fullscreen") graphicsMode = "floating"
        graphicsMinimized = false
        terminalOpen = true
        terminalCollapsed = false
        terminalMaximized = false
        terminalTab = "terminal"
        if (terminalFraction < 0.3f) terminalFraction = 0.42f
        ensureTerminalSession()
    }

    fun closeGraphicsViewport() {
        graphicsPendingRestart = false
        graphicsWaitingForFrames = false
        val wasActive = graphicsPhase == GraphicsPhase.RUNNING || graphicsPhase == GraphicsPhase.BUILDING
        graphicsClient.release()
        graphicsVisible = false
        graphicsIgnoreNextLaunch = true
        graphicsPhase = GraphicsPhase.IDLE
        graphicsProgramPath = null
        graphicsStats = null
        graphicsError = null
        graphicsOutcome = null
        graphicsNotice = null
        graphicsMinimized = false
        graphicsMaximized = false
        graphicsStartCount = 0
        if (wasActive) runner.reportGraphicsOutcome("stopped by user") else runner.onEditorClosed()
    }

    fun toggleGraphicsMode() {
        if (graphicsMode == "fullscreen") {
            graphicsMode = "floating"
        } else {
            topMenu = false
            fileMenu = false
            drawerOpen = false
            graphicsMode = "fullscreen"
        }
        graphicsNotice = null
    }

    fun workspaceSnapshot(): WorkspaceState {
        val states = tabStates + (
            currentPath to TabState(
                path = currentPath,
                cursorStart = editor.selection.start,
                cursorEnd = editor.selection.end,
                scrollY = vScroll.value,
                scrollX = hScroll.value,
            )
        )
        return WorkspaceState(
            tabs = openTabs.map { states[it] ?: TabState(it) },
            activeTab = currentPath,
            expandedFolders = expandedFolders,
            terminalOpen = terminalOpen,
            terminalCollapsed = terminalCollapsed,
            terminalFraction = terminalFraction,
            terminalMaximized = terminalMaximized,
            terminalTab = terminalTab,
            wordWrap = wordWrap,
            fontSize = fontSize,
            aiLogSeenLen = aiSeenLen,
            graphicsMode = graphicsMode,
            graphicsWinX = graphicsWindowNorm.x,
            graphicsWinY = graphicsWindowNorm.y,
            graphicsWinW = graphicsWindowNorm.w,
            graphicsWinH = graphicsWindowNorm.h,
            graphicsWinMaximized = graphicsMaximized,
            graphicsButtonPortraitX = graphicsButtonPortraitX,
            graphicsButtonPortraitY = graphicsButtonPortraitY,
            graphicsButtonLandscapeX = graphicsButtonLandscapeX,
            graphicsButtonLandscapeY = graphicsButtonLandscapeY,
            graphicsFpsOverlay = graphicsFpsOverlay,
            graphicsOrientation = graphicsOrientation.storageValue,
        )
    }

    fun persistWorkspace() {
        domain.workspace.save(project.name, workspaceSnapshot())
    }

    fun leaveProject() {
        saveCurrentTabState()
        if (graphicsVisible) {
            graphicsPendingRestart = false
            graphicsClient.release()
        }
        persistWorkspace()
        // Keep the unsaved-edit buffer in EditorBufferStore per project so reopening the
        // project restores the text and the unsaved marker; nothing is written to disk.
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
        onBack()
    }

    fun restoreSnapshot() {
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
    }

    DisposableEffect(graphicsClient) {
        graphicsClient.onStarted = {
            graphicsError = null
            graphicsPhase = GraphicsPhase.RUNNING
            graphicsStartCount += 1
            runner.markGraphicsRunning()
        }
        graphicsClient.onOutcome = { raw -> finishGraphicsOutcome(raw) }
        graphicsClient.onOutput = { text -> ensureTerminalSession()?.appendOutput(text) }
        graphicsClient.onStats = { stats ->
            graphicsStats = stats
            if (stats != null) graphicsWaitingForFrames = false
        }
        graphicsClient.onSurfaceRestored = {
            if (graphicsPhase == GraphicsPhase.RUNNING || graphicsPhase == GraphicsPhase.BUILDING) {
                graphicsPendingRestart = true
                graphicsWaitingForFrames = true
                graphicsClient.stop()
            }
        }
        onDispose {
            graphicsClient.onStarted = null
            graphicsClient.onOutcome = null
            graphicsClient.onOutput = null
            graphicsClient.onStats = null
            graphicsClient.onSurfaceRestored = null
            graphicsClient.release()
            runner.onEditorClosed()
        }
    }

    LaunchedEffect(graphicsLaunch, isGraphics) {
        val so = graphicsLaunch ?: return@LaunchedEffect
        runner.consumeGraphicsLaunch()
        if (!isGraphics) return@LaunchedEffect
        if (graphicsIgnoreNextLaunch) {
            graphicsIgnoreNextLaunch = false
            return@LaunchedEffect
        }
        graphicsVisible = true
        startGraphicsProgram(so.absolutePath)
    }

    // Surface build/startup failures for a graphics Run surface as Crashed instead of
    // leaving the viewport stuck in Building.
    LaunchedEffect(status, graphicsVisible, graphicsPhase, graphicsProgramPath, isGraphics) {
        if (!isGraphics || !graphicsVisible) return@LaunchedEffect
        if (graphicsPhase == GraphicsPhase.BUILDING && graphicsProgramPath == null) {
            delay(350)
            if (graphicsPhase == GraphicsPhase.BUILDING && graphicsProgramPath == null) {
                val s = runner.status.value
                if (s.startsWith("Compile failed") || s.startsWith("Error") ||
                    s.startsWith("Failed") || s.startsWith("Toolchain not installed") ||
                    s.startsWith("Project busy") || s.startsWith("No library")) {
                    graphicsWaitingForFrames = false
                    graphicsPhase = GraphicsPhase.CRASHED
                    graphicsError = s
                    graphicsOutcome = s
                }
            }
        }
    }

    // Keep the "Starting" veil only until the first stats sample arrives (or a short
    // fallback for programs that don't use the SDK stats loop).
    LaunchedEffect(graphicsWaitingForFrames, graphicsPhase) {
        if (graphicsWaitingForFrames && graphicsPhase == GraphicsPhase.RUNNING) {
            delay(1800)
            if (graphicsPhase == GraphicsPhase.RUNNING && graphicsWaitingForFrames) {
                graphicsWaitingForFrames = false
            }
        }
    }

    LaunchedEffect(graphicsNotice) {
        val shown = graphicsNotice ?: return@LaunchedEffect
        delay(3200)
        if (graphicsNotice == shown) graphicsNotice = null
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

    val watcher = remember(project, currentPath) {
        EditorDiskWatcher(
            projectDir = project.dir,
            listFiles = { manager.listFiles(project) },
            resolve = { rel -> manager.safeResolve(project, rel) },
        )
    }
    LaunchedEffect(project, currentPath, watcher, isResumed) {
        if (!isResumed) return@LaunchedEffect
        while (true) {
            val update = withContext(Dispatchers.IO) { watcher.poll(currentPath) }
            if (update != null) {
                update.files?.let { listed ->
                    if (listed != files) files = listed
                    refreshTreeInBackground()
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
            delay(400)
        }
    }

    // Keep non-active tabs from lingering after external renames/deletes; the active
    // file keeps its tab so the missing-file notice/restore flow stays visible.
    LaunchedEffect(files) {
        val stale = openTabs.filter { it != currentPath && it !in files }
        if (stale.isNotEmpty()) {
            openTabs = openTabs.filter { it == currentPath || it in files }
            stale.forEach { tabStates = tabStates - it }
        }
    }

    // Transient user-action notices auto-dismiss so the overlay never lingers over code.
    LaunchedEffect(notice) {
        val shown = notice
        val transient = shown.startsWith("saved ") || shown.startsWith("created ") ||
            shown.startsWith("renamed ") || shown.startsWith("moved ") ||
            shown.startsWith("duplicated ") || shown.startsWith("deleted ") ||
            shown.startsWith("restored ") || shown == "path copied" ||
            shown == "copied" || shown == "log copied"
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
    val errorFiles = remember(diagnostics, project.name) {
        diagnostics.mapNotNull { manager.diagnosticPath(project, it.file) }.toSet()
    }
    val firstJumpableDiagnostic = remember(diagnostics, project.name) {
        diagnostics.firstOrNull {
            (it.level == "error" || it.level == "failure") &&
                manager.diagnosticPath(project, it.file) != null
        }
    }
    val errorGuide = if (!isGraphics) {
        UiPolicy.errorGuide(
            status = status,
            hasDiagnostics = diagnostics.any { it.level == "error" || it.level == "failure" },
            hasJumpableDiagnostic = firstJumpableDiagnostic != null,
        )
    } else {
        null
    }

    // While a Run program is running, route terminal input to its stdin (Enter sends the
    // line, Ctrl+C stops it) and echo locally; otherwise input goes to the PTY shell.
    SideEffect {
        val s = terminalSession
        s?.inputInterceptor = { codePoint, ctrl ->
            val running = !isGraphics && (status == "Running" || status.startsWith("Running "))
            if (!running) {
                false
            } else {
                when {
                    ctrl && (codePoint == 'c'.code || codePoint == 'C'.code || codePoint == 3) -> {
                        runner.stop()
                        s.appendOutput("^C\r\n")
                        true
                    }
                    codePoint == 13 || codePoint == 10 -> {
                        runner.sendInput(runStdinLine)
                        s.appendOutput("\r\n")
                        runStdinLine = ""
                        true
                    }
                    codePoint == 127 || codePoint == 8 -> {
                        if (runStdinLine.isNotEmpty()) {
                            runStdinLine = runStdinLine.dropLast(1)
                            s.appendOutput("\b \b")
                        }
                        true
                    }
                    codePoint >= 32 -> {
                        runStdinLine += codePoint.toChar()
                        s.appendOutput(codePoint.toChar().toString())
                        true
                    }
                    else -> false
                }
            }
        }
    }

    val filesSnapshot = files
    val probeStatus = status
    val probeOutput = output
    // Read graphics states in the EditorScreen composition scope so UiProbe updates on
    // every viewport state change (including minimize, which only recomposes the overlay).
    val probeGfxVisible = graphicsVisible
    val probeGfxPhase = graphicsPhase.name.lowercase()
    val probeGfxMode = graphicsMode
    val probeGfxStarts = graphicsStartCount
    val probeGfxMinimized = graphicsMinimized
    val probeGfxMaximized = graphicsMaximized
    val probeGfxWaiting = graphicsWaitingForFrames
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
        UiProbe.setGraphics(
            visible = probeGfxVisible,
            phase = probeGfxPhase,
            mode = probeGfxMode,
            starts = probeGfxStarts,
            minimized = probeGfxMinimized,
            maximized = probeGfxMaximized,
            waiting = probeGfxWaiting,
        )
    }
    val latestWorkspace = rememberUpdatedState(workspaceSnapshot())
    DisposableEffect(project.name) {
        onDispose {
            domain.workspace.save(project.name, latestWorkspace.value)
        }
    }
    DisposableEffect(Unit) {
        onDispose { UiProbe.clearEditor() }
    }

    // Persist workspace state (debounced) whenever the user-visible state changes.
    LaunchedEffect(
        editor.selection, vScroll.value, hScroll.value, openTabs, currentPath, tabStates,
        expandedFolders, terminalOpen, terminalCollapsed, terminalFraction, terminalMaximized,
        terminalTab, wordWrap, fontSize, aiSeenLen,
        graphicsMode, graphicsWindowNorm, graphicsMaximized,
        graphicsButtonPortraitX, graphicsButtonPortraitY,
        graphicsButtonLandscapeX, graphicsButtonLandscapeY,
        graphicsFpsOverlay, graphicsOrientation,
    ) {
        delay(250)
        persistWorkspace()
    }

    LaunchedEffect(findQuery, findCase, findWord, findProject) {
        findIndex = 0
    }

    LaunchedEffect(findOpen, findProject, findQuery, findCase, findWord, currentPath, editor.text, files, tabDrafts) {
        if (!findOpen || !findProject || findQuery.isEmpty()) {
            projectFindHits = emptyList()
            return@LaunchedEffect
        }
        delay(150)
        val paths = files
        val activePath = currentPath
        val activeText = editor.text
        val drafts = tabDrafts.mapValues { it.value.editor.text }
        val searched = withContext(Dispatchers.IO) {
            val entries = paths.map { path ->
                val text = when {
                    path == activePath -> activeText
                    drafts.containsKey(path) -> drafts.getValue(path)
                    else -> runCatching { manager.readFile(project, path) }.getOrDefault("")
                }
                path to text
            }
            EditorSearchLogic.searchFiles(entries, findQuery, findCase, findWord)
        }
        projectFindHits = searched.map { (path, m) ->
            FindHit(path, m.start, m.end, m.line, m.column, m.lineText)
        }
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

    // Restore the saved scroll position once the editor layout can satisfy it.
    LaunchedEffect(project.name, textLayout, vScroll.maxValue, hScroll.maxValue) {
        val pending = pendingScroll ?: return@LaunchedEffect
        if (textLayout?.layoutInput?.text?.text != editor.text) return@LaunchedEffect
        delay(40)
        if (pendingScroll != pending) return@LaunchedEffect
        vScroll.scrollTo(pending.second.coerceIn(0, vScroll.maxValue))
        hScroll.scrollTo(pending.first.coerceIn(0, hScroll.maxValue))
        pendingScroll = null
    }

    // Terminal session is created lazily when the panel opens/Run runs, never on idle.
    LaunchedEffect(terminalOpen, project.name) {
        if (terminalOpen) ensureTerminalSession()
    }

    // Mirror the user's Run output/status into the terminal transcript (the real PTY
    // shell remains interactive; AI jobs never write here or switch tabs).
    LaunchedEffect(status, output, terminalSession, runObserved) {
        val session = terminalSession ?: return@LaunchedEffect
        if (!runObserved) return@LaunchedEffect
        if (status == "Compiling" && !lastRunStatus.startsWith("Compiling")) {
            val triple = if (isGraphics) "aarch64-linux-android" else "aarch64-linux-android"
            session.appendOutput("\r\n\u001b[32m${project.name} $\u001b[0m cargo build --target $triple\r\n")
            lastRunOutputLen = 0
        }
        if (output.length < lastRunOutputLen) lastRunOutputLen = 0
        if (output.length > lastRunOutputLen) {
            session.appendOutput(output.substring(lastRunOutputLen))
            lastRunOutputLen = output.length
        }
        if (status != lastRunStatus) {
            val final = status.startsWith("Finished") || status.startsWith("Exited") ||
                status.startsWith("Compile failed") || status.startsWith("Error") ||
                status.startsWith("Failed") || status.contains("panicked") ||
                status.startsWith("stopped") || status.startsWith("Toolchain not installed") ||
                status.startsWith("Project busy") || status.startsWith("No library") ||
                status.startsWith("Program panicked")
            if (final) {
                session.appendOutput("\r\n[${status}]\r\n\u001b[32m${project.name} $\u001b[0m ")
            }
            lastRunStatus = status
        }
    }

    val graphicsFullscreen = graphicsVisible && graphicsMode == "fullscreen"
    BackHandler(enabled = true) {
        when {
            graphicsFullscreen -> {
                graphicsMode = "floating"
                graphicsNotice = null
            }
            topMenu -> topMenu = false
            fileMenu -> fileMenu = false
            drawerOpen -> drawerOpen = false
            showNewFile -> showNewFile = false
            showRename -> showRename = false
            confirmDelete -> confirmDelete = false
            showGoToLine -> showGoToLine = false
            findOpen -> findOpen = false
            imeOpen -> {
                keyboardController?.hide()
                focusManager.clearFocus()
                editorFocused = false
                terminalFocused = false
                terminalSession?.setCtrl(false)
                terminalCtrl = false
            }
            terminalMaximized -> terminalMaximized = false
            else -> leaveProject()
        }
    }

    val (line, column) = EditorLogic.position(editor.text, editor.selection.start)
    var terminalRunning by remember(terminalSession) { mutableStateOf(terminalSession?.running?.value ?: true) }
    var terminalExit by remember(terminalSession) { mutableStateOf(terminalSession?.exitCode?.value) }
    LaunchedEffect(terminalSession) {
        val s = terminalSession ?: return@LaunchedEffect
        terminalRunning = s.running.value
        terminalExit = s.exitCode.value
        launch { s.running.collect { terminalRunning = it } }
        launch { s.exitCode.collect { terminalExit = it } }
    }
    val terminalStatusLabel = when {
        status.startsWith("Finished") -> "Finished (exit 0)"
        status == "Idle" || status.isEmpty() -> when {
            terminalSession == null -> "ready"
            terminalRunning -> "ready"
            else -> "exited (${terminalExit ?: 0})"
        }
        else -> status.substringBefore(" (")
    }
    val showTerminalAccessory = terminalOpen && !terminalCollapsed && terminalFocused && terminalTab == "terminal"
    val showEditorAccessory = !showTerminalAccessory && (imeOpen || editorFocused)

    // Fullscreen graphics hides system bars + fits content to the whole display; floating
    // mode restores the normal app chrome. The same TextureView stays mounted in both.
    val activity = context as? Activity
    LaunchedEffect(graphicsFullscreen, isResumed, configuration.orientation) {
        val act = activity ?: return@LaunchedEffect
        if (graphicsFullscreen) {
            if (!isResumed) return@LaunchedEffect
            WindowCompat.setDecorFitsSystemWindows(act.window, false)
            val controller = WindowInsetsControllerCompat(act.window, act.window.decorView)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            restoreSystemChrome(act)
        }
    }
    DisposableEffect(activity) {
        onDispose {
            activity?.let { restoreSystemChrome(it) }
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    var graphicsOrientationApplied by remember { mutableStateOf(false) }
    LaunchedEffect(graphicsVisible, graphicsFullscreen, graphicsOrientation, isResumed) {
        val act = activity ?: return@LaunchedEffect
        if (graphicsVisible && graphicsFullscreen) {
            act.requestedOrientation = when (graphicsOrientation) {
                ViewportOrientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                ViewportOrientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            graphicsOrientationApplied = true
        } else if (graphicsOrientationApplied) {
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            graphicsOrientationApplied = false
        }
    }

    // Any drawer/menu/dialog/maximized pane/viewport that covers the editor dismisses the
    // platform selection handles + text-action popups; the same focus is restored
    // when the covering layer closes so the caret/selection returns.
    val editorCovered = drawerOpen || topMenu || fileMenu || terminalMaximized ||
        showNewFile || showRename || confirmDelete || graphicsFullscreen
    var restoreEditorFocus by remember { mutableStateOf(false) }
    val editorSelectionColors = if (editorCovered) {
        TextSelectionColors(
            handleColor = Color.Transparent,
            backgroundColor = RustyPalette.Rust.copy(alpha = 0.16f),
        )
    } else {
        TextSelectionColors(
            handleColor = RustyPalette.Rust,
            backgroundColor = RustyPalette.Rust.copy(alpha = 0.35f),
        )
    }
    LaunchedEffect(editorCovered) {
        if (editorCovered) {
            if (editorFocused) {
                restoreEditorFocus = true
                keyboardController?.hide()
                focusManager.clearFocus(force = true)
                editorFocused = false
            }
        } else if (restoreEditorFocus) {
            restoreEditorFocus = false
            if (!terminalFocused) runCatching { editorFocusRequester.requestFocus() }
        }
    }

    CompositionLocalProvider(LocalTextSelectionColors provides editorSelectionColors) {
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .onGloballyPositioned { coords ->
                graphicsRootWidth = coords.size.width
                graphicsRootHeight = coords.size.height
            },
    ) {
        Column(Modifier.fillMaxSize()) {
            EditorTopBar(
                projectName = project.name,
                isGraphics = isGraphics,
                isRunning = status == "Running" || status.startsWith("Running "),
                topMenuOpen = topMenu,
                onMenuOpen = { topMenu = true },
                onMenuDismiss = { topMenu = false },
                onDrawerOpen = {
                    topMenu = false
                    fileMenu = false
                    drawerOpen = true
                },
                onSave = { saveCurrent() },
                onRun = { startRun() },
                onStop = { stopRun() },
                onFind = { openFind() },
                onGoToLine = { openGoToLine() },
                onExportApk = {
                    topMenu = false
                    exportApk()
                },
                exporting = exporting,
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
                saveEnabled = !fileMissing,
                runEnabled = !dirty && !fileMissing,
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
                terminalOpen = terminalOpen,
                terminalCollapsed = terminalCollapsed,
                onCollapseTerminal = {
                    topMenu = false
                    terminalMaximized = false
                    terminalCollapsed = true
                },
                onToggleTerminal = {
                    topMenu = false
                    if (terminalOpen) {
                        terminalOpen = false
                        terminalCollapsed = false
                        terminalMaximized = false
                        terminalFocused = false
                    } else {
                        terminalOpen = true
                        terminalCollapsed = false
                        ensureTerminalSession()
                    }
                },
                canCloseTab = openTabs.size > 1,
                onCloseTab = {
                    topMenu = false
                    closeTab(currentPath)
                },
            )
            FileTabs(
                tabs = openTabs,
                currentPath = currentPath,
                dirty = dirty,
                files = files,
                menuOpen = fileMenu,
                onMenuOpen = { fileMenu = true },
                onMenuDismiss = { fileMenu = false },
                onPick = { path ->
                    fileMenu = false
                    loadFile(path)
                },
                onSaveHint = { saveCurrent() },
            )
            if (findOpen) {
                FindReplacePanel(
                    query = findQuery,
                    onQueryChange = { findQuery = it },
                    replacement = replaceQuery,
                    onReplacementChange = { replaceQuery = it },
                    projectScope = findProject,
                    onScopeChange = { findProject = it },
                    caseSensitive = findCase,
                    onCaseChange = { findCase = it },
                    wholeWord = findWord,
                    onWholeChange = { findWord = it },
                    hits = findHits,
                    selectedIndex = selectedFindIndex,
                    onClose = { findOpen = false },
                    onPrev = { findStep(-1) },
                    onNext = { findStep(1) },
                    onResultClick = { hit -> jumpToFindHit(hit) },
                    onReplace = { replaceOneFind() },
                    onReplaceAll = { replaceAllFind() },
                )
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val density2 = LocalDensity.current
                val workspaceHeight = maxHeight
                val dragRange = with(density2) { workspaceHeight.toPx().coerceAtLeast(1f) }
                val currentDragRange = rememberUpdatedState(dragRange)
                val dragState = rememberDraggableState { delta ->
                    terminalFraction = (terminalFraction - delta / currentDragRange.value)
                        .coerceIn(MIN_TERMINAL_FRACTION, MAX_TERMINAL_FRACTION)
                }
                Column(Modifier.fillMaxSize()) {
                    if (!(terminalOpen && terminalMaximized)) {
                        Box(Modifier.fillMaxWidth().weight(1f)) {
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
                                onFocusChanged = { focused ->
                                    editorFocused = focused
                                    if (focused) terminalFocused = false
                                },
                                onViewportWidth = { viewportWidth = it },
                                onViewportHeight = { viewportHeight = it },
                                bottomInset = 0.dp,
                                focusRequester = editorFocusRequester,
                            )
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
                                            TextButton(onClick = { restoreSnapshot() }) { Text(stringResource(R.string.restore_my_version)) }
                                        }
                                    }
                                }
                            }
                            errorGuide?.let { guide ->
                                Surface(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(8.dp)
                                        .fillMaxWidth()
                                        .zIndex(4f)
                                        .testTag("status_action_card"),
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                    shape = MaterialTheme.shapes.medium,
                                    tonalElevation = 3.dp,
                                    shadowElevation = 4.dp,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            guide.sentence,
                                            style = MaterialTheme.typography.labelMedium,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Button(
                                            onClick = {
                                                when (guide.action) {
                                                    UiPolicy.ErrorAction.OPEN_SETTINGS -> onOpenSettings()
                                                    UiPolicy.ErrorAction.OPEN_FIRST_ERROR -> {
                                                        val diag = firstJumpableDiagnostic
                                                        if (diag != null) openDiagnostic(diag) else {
                                                            terminalOpen = true
                                                            terminalCollapsed = false
                                                            terminalMaximized = false
                                                            terminalTab = "terminal"
                                                            ensureTerminalSession()
                                                        }
                                                    }
                                                    UiPolicy.ErrorAction.OPEN_TERMINAL -> {
                                                        terminalOpen = true
                                                        terminalCollapsed = false
                                                        terminalMaximized = false
                                                        terminalTab = "terminal"
                                                        ensureTerminalSession()
                                                    }
                                                }
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp).testTag("status_action_button"),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                        ) { Text(guide.actionLabel, maxLines = 2) }
                                    }
                                }
                            }
                        }
                    }
                    if (terminalOpen) {
                        if (terminalCollapsed) {
                            TerminalCollapsedBar(
                                status = terminalStatusLabel,
                                line = line,
                                column = column,
                                error = hasError,
                                onExpand = {
                                    terminalCollapsed = false
                                    ensureTerminalSession()
                                },
                            )
                        } else {
                            val panelHeight = if (terminalMaximized) {
                                workspaceHeight
                            } else {
                                (workspaceHeight * terminalFraction).coerceAtLeast(120.dp)
                            }
                            TerminalExpandedPanel(
                                modifier = Modifier.height(panelHeight),
                                session = terminalSession,
                                activeTab = terminalTab,
                                onTabSelected = { tab ->
                                    terminalTab = tab
                                    if (tab != "ai") aiLogSelection = null
                                },
                                aiLogStore = domain.aiLog,
                                projectName = project.name,
                                aiSeenLen = aiSeenLen,
                                onAiSeen = { aiSeenLen = it },
                                dragState = dragState,
                                onDragStopped = {
                                    persistWorkspace()
                                },
                                maximized = terminalMaximized,
                                onCopy = {
                                    if (terminalTab == "ai") {
                                        val selected = aiLogSelection
                                        val text = if (!selected.isNullOrEmpty()) selected else domain.aiLog.textFor(project.name)
                                        clipboard.setText(AnnotatedString(text))
                                        notice = "copied"
                                    } else {
                                        terminalSession?.copyTranscript()
                                        notice = "copied"
                                    }
                                },
                                onAiSelectionChanged = { aiLogSelection = it },
                                onClear = {
                                    if (terminalTab == "ai") {
                                        domain.aiLog.clear(project.name)
                                        aiLogSelection = null
                                        aiSeenLen = 0
                                    } else {
                                        val s = terminalSession
                                        if (s != null && !s.running.value) {
                                            terminalSession = runCatching { domain.terminalSessions.restart(project) }.getOrNull()
                                            terminalCtrl = false
                                        } else {
                                            s?.clearScreen()
                                        }
                                    }
                                },
                                onMaximize = {
                                    if (terminalMaximized) {
                                        terminalMaximized = false
                                    } else {
                                        terminalCollapsed = false
                                        terminalMaximized = true
                                    }
                                },
                                diagnostics = diagnostics,
                                onDiagnosticClick = { diag -> openDiagnostic(diag) },
                                onTerminalFocus = { focused ->
                                    terminalFocused = focused
                                    if (focused) editorFocused = false
                                },
                                onTerminalLineTap = { text ->
                                    val loc = EditorSearchLogic.parseFileLocation(text)
                                    val path = loc?.let { manager.diagnosticPath(project, it.path) }
                                    if (loc != null && path != null) {
                                        openDiagnostic(
                                            Diagnostic(
                                                level = "error",
                                                message = text.trim(),
                                                file = path,
                                                line = loc.line,
                                                column = loc.column,
                                            ),
                                        )
                                        true
                                    } else {
                                        false
                                    }
                                },
                            )
                        }
                    }
                }
            }
            if (showTerminalAccessory) {
                val session = terminalSession
                TerminalAccessoryRow(
                    ctrlOn = terminalCtrl,
                    onEsc = { session?.sendEscape() },
                    onTab = { session?.sendTab() },
                    onCtrl = {
                        terminalCtrl = !terminalCtrl
                        session?.setCtrl(terminalCtrl)
                    },
                    onCtrlC = {
                        if (!isGraphics && (status == "Running" || status.startsWith("Running "))) stopRun()
                        else session?.sendCtrlC()
                    },
                    onLeft = { session?.sendArrow('D') },
                    onUp = { session?.sendArrow('A') },
                    onDown = { session?.sendArrow('B') },
                    onRight = { session?.sendArrow('C') },
                )
            } else if (showEditorAccessory) {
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
                        insertReplacement(s, e, snippet, snippet.length)
                    },
                    onCompletion = { word, wordStart, cursor ->
                        insertReplacement(wordStart, cursor, word, word.length)
                    },
                )
            }
        }

        if (drawerOpen) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(RustyPalette.Scrim.copy(alpha = 0.45f))
                    .clickable { drawerOpen = false }
                    .zIndex(4f),
            )
            ExplorerDrawer(
                manager = manager,
                project = project,
                entries = treeEntries,
                expandedFolders = expandedFolders,
                onToggleFolder = { path ->
                    expandedFolders = if (path in expandedFolders) expandedFolders - path else expandedFolders + path
                },
                currentPath = currentPath,
                dirty = dirty,
                errorFiles = errorFiles,
                onOpenFile = { path ->
                    drawerOpen = false
                    loadFile(path)
                },
                onPathRenamed = { oldPath, newPath, isDirectory ->
                    openTabs = openTabs.map { tab ->
                        when {
                            tab == oldPath -> newPath
                            isDirectory && tab.startsWith("$oldPath/") -> newPath + tab.removePrefix(oldPath)
                            else -> tab
                        }
                    }
                    tabStates = tabStates.mapKeys { (key, _) ->
                        when {
                            key == oldPath -> newPath
                            isDirectory && key.startsWith("$oldPath/") -> newPath + key.removePrefix(oldPath)
                            else -> key
                        }
                    }
                    tabDrafts = tabDrafts.mapKeys { (key, _) ->
                        when {
                            key == oldPath -> newPath
                            isDirectory && key.startsWith("$oldPath/") -> newPath + key.removePrefix(oldPath)
                            else -> key
                        }
                    }
                    if (currentPath == oldPath) {
                        currentPath = newPath
                    } else if (isDirectory && currentPath.startsWith("$oldPath/")) {
                        currentPath = newPath + currentPath.removePrefix(oldPath)
                    }
                    if (isDirectory) {
                        expandedFolders = expandedFolders.map { folder ->
                            when {
                                folder == oldPath -> newPath
                                folder.startsWith("$oldPath/") -> newPath + folder.removePrefix(oldPath)
                                else -> folder
                            }
                        }.toSet()
                    }
                    // Reveal the moved/renamed path by expanding its parent folders.
                    run {
                        val parts = newPath.split('/').dropLast(1)
                        var cur = ""
                        val expanded = expandedFolders.toMutableSet()
                        for (part in parts) {
                            cur = if (cur.isEmpty()) part else "$cur/$part"
                            expanded.add(cur)
                        }
                        expandedFolders = expanded
                    }
                    refreshInBackground()
                },
                onPathDeleted = { path, isDirectory ->
                    openTabs = openTabs.filter { tab ->
                        !(tab == path || (isDirectory && tab.startsWith("$path/")))
                    }
                    tabStates = tabStates.filterKeys { key ->
                        !(key == path || (isDirectory && key.startsWith("$path/")))
                    }
                    tabDrafts = tabDrafts.filterKeys { key ->
                        !(key == path || (isDirectory && key.startsWith("$path/")))
                    }
                    val fallback = manager.listFiles(project).firstOrNull { it != path } ?: manager.entryPath(project)
                    if (openTabs.isEmpty()) openTabs = listOf(fallback)
                    val affected = currentPath == path || (isDirectory && currentPath.startsWith("$path/"))
                    if (affected) {
                        currentPath = fallback
                        if (fallback !in openTabs) openTabs = openTabs + fallback
                        val text = runCatching { manager.readFile(project, fallback) }.getOrElse { "" }
                        editor = TextFieldValue(text)
                        savedText = text
                        fileMissing = false
                        clearSnapshot()
                        clearHistory()
                        notice = "deleted $path"
                        followCaret = false
                    }
                    refreshInBackground()
                },
                onPathRestored = { path ->
                    refreshInBackground()
                    if (manager.isEditable(path) && path !in openTabs) {
                        openTabs = openTabs + path
                    }
                },
                onRefresh = { refreshInBackground() },
                onAllProjects = {
                    drawerOpen = false
                    leaveProject()
                },
                onNotice = { notice = it },
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .fillMaxWidth(0.84f)
                    .widthIn(max = 360.dp)
                    .zIndex(5f),
            )
        }

        if (graphicsVisible) {
            GraphicsViewportOverlay(
                containerWidthPx = graphicsRootWidth,
                containerHeightPx = graphicsRootHeight,
                mode = graphicsMode,
                phase = graphicsPhase,
                statusDetail = when {
                    graphicsPhase != GraphicsPhase.BUILDING -> null
                    graphicsProgramPath == null -> status.ifBlank { "Preparing graphics…" }
                    else -> "Starting graphics…"
                },
                errorMessage = graphicsError,
                outcome = graphicsOutcome,
                stats = graphicsStats,
                fpsOverlay = graphicsFpsOverlay,
                notice = graphicsNotice,
                waitingForFrames = graphicsWaitingForFrames,
                windowNorm = graphicsWindowNorm,
                maximized = graphicsMaximized,
                minimized = graphicsMinimized,
                buttonXNorm = graphicsButtonX,
                buttonYNorm = graphicsButtonY,
                orientation = graphicsOrientation,
                canRestart = graphicsProgramPath != null,
                onWindowNormChanged = { norm ->
                    // While minimized, header dragging reports the tiny header height; keep
                    // the stored window size, but still accept an orientation re-fit (whose
                    // height is a normal fraction of the container).
                    graphicsWindowNorm = if (graphicsMinimized && norm.h < 0.12f) {
                        graphicsWindowNorm.copy(x = norm.x, y = norm.y)
                    } else {
                        norm
                    }
                },
                onMaximizedChanged = { maximized ->
                    graphicsMaximized = maximized
                    if (maximized) graphicsMinimized = false
                },
                onMinimizedChanged = { minimized ->
                    graphicsMinimized = minimized
                    if (minimized) graphicsMaximized = false
                },
                onClose = { closeGraphicsViewport() },
                onButtonMoved = { x, y ->
                    if (isLandscape) {
                        graphicsButtonLandscapeX = x
                        graphicsButtonLandscapeY = y
                    } else {
                        graphicsButtonPortraitX = x
                        graphicsButtonPortraitY = y
                    }
                },
                onStop = { stopRun() },
                onRestart = { restartGraphicsProgram() },
                onScreenshot = { takeGraphicsScreenshot() },
                onToggleFps = { graphicsFpsOverlay = !graphicsFpsOverlay },
                onToggleOrientation = { graphicsOrientation = graphicsOrientation.toggled() },
                onToggleMode = { toggleGraphicsMode() },
                onOpenTerminal = { openTerminalForGraphicsError() },
                onSurfaceAvailable = { surface, w, h -> graphicsClient.onSurfaceAvailable(surface, w, h) },
                onSurfaceChanged = { w, h -> graphicsClient.onSurfaceChanged(w, h) },
                onSurfaceDestroyed = { graphicsClient.onSurfaceDestroyed() },
                onTouch = { kind, pointerId, x, y -> graphicsClient.touch(kind, pointerId, x, y) },
                onTextureViewReady = { view -> graphicsTextureView = view },
            )
        }
    }
    }

    // --- Top-bar dialogs (explorer has the richer menu) -----------------------------
    if (showNewFile) {
        AlertDialog(
            onDismissRequest = { showNewFile = false },
            title = { Text(stringResource(R.string.new_source_file)) },
            text = {
                OutlinedTextField(
                    value = newFileName,
                    onValueChange = { newFileName = it },
                    label = { Text(stringResource(R.string.name_src_name_rs)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (newFileName.isBlank()) {
                        notice = "enter a file name"
                        return@TextButton
                    }
                    val trimmed = newFileName.trim()
                    val rel = "src/" + if (trimmed.endsWith(".rs")) trimmed else "$trimmed.rs"
                    runCatching { manager.createFile(project, rel) }
                        .onSuccess {
                            showNewFile = false
                            notice = "created $rel"
                            refreshFiles()
                            loadFile(rel)
                        }
                        .onFailure { notice = "create failed: ${it.message}" }
                }) { Text(stringResource(R.string.create)) }
            },
            dismissButton = { TextButton(onClick = { showNewFile = false }) { Text(stringResource(R.string.cancel)) } },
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
                    label = { Text(stringResource(R.string.new_name_src_name_rs)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (renameName.isBlank()) {
                        notice = "enter a file name"
                        return@TextButton
                    }
                    val trimmed = renameName.trim()
                    val rel = "src/" + if (trimmed.endsWith(".rs")) trimmed else "$trimmed.rs"
                    runCatching { manager.renameFile(project, currentPath, rel) }
                        .onSuccess { newPath ->
                            showRename = false
                            notice = "renamed to $newPath"
                            val oldPath = currentPath
                            openTabs = openTabs.map { if (it == oldPath) newPath else it }
                            tabStates = tabStates - oldPath
                            tabDrafts = tabDrafts.mapKeys { (k, _) -> if (k == oldPath) newPath else k }
                            currentPath = newPath
                            fileMissing = false
                            followCaret = true
                            refreshFiles()
                        }
                        .onFailure { notice = "rename failed: ${it.message}" }
                }) { Text(stringResource(R.string.rename)) }
            },
            dismissButton = { TextButton(onClick = { showRename = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (showGoToLine) {
        AlertDialog(
            onDismissRequest = { showGoToLine = false },
            title = { Text(stringResource(R.string.go_to_line)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = goToLineInput,
                        onValueChange = {
                            goToLineInput = it
                            goToLineError = ""
                        },
                        label = { Text(stringResource(R.string.line_or_line_column)) },
                        singleLine = true,
                        modifier = Modifier.testTag("go_to_line_input"),
                    )
                    if (goToLineError.isNotEmpty()) {
                        Text(
                            goToLineError,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { applyGoToLine() },
                    modifier = Modifier.testTag("go_to_line_confirm"),
                ) { Text(stringResource(R.string.go)) }
            },
            dismissButton = {
                TextButton(onClick = { showGoToLine = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete $currentPath?") },
            text = { Text(stringResource(R.string.this_cannot_be_undone_from_here_use_the_ex)) },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { manager.deleteFile(project, currentPath) }
                        .onSuccess {
                            confirmDelete = false
                            notice = "deleted $currentPath"
                            val deleted = currentPath
                            openTabs = openTabs.filter { it != deleted }
                            tabStates = tabStates - deleted
                            val fallback = manager.listFiles(project).firstOrNull { it != deleted } ?: manager.entryPath(project)
                            if (fallback !in openTabs) openTabs = openTabs + fallback
                            val text = runCatching { manager.readFile(project, fallback) }.getOrElse { "" }
                            currentPath = fallback
                            editor = TextFieldValue(text)
                            savedText = text
                            fileMissing = false
                            clearSnapshot()
                            clearHistory()
                            followCaret = true
                            refreshFiles()
                        }
                        .onFailure { notice = "delete failed: ${it.message}" }
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private fun isGraphicsCrashOutcome(raw: String): Boolean {
    val text = raw.trim()
    return text.startsWith("program panicked") ||
        text.startsWith("program crashed") ||
        text.startsWith("wgpu init failed") ||
        text.startsWith("failed") ||
        text.startsWith("program not responding") ||
        text.startsWith("no host window")
}

private fun restoreSystemChrome(activity: Activity) {
    runCatching {
        val controller = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
        controller.show(WindowInsetsCompat.Type.systemBars())
        WindowCompat.setDecorFitsSystemWindows(activity.window, true)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EditorTopBar(
    projectName: String,
    isGraphics: Boolean,
    isRunning: Boolean,
    topMenuOpen: Boolean,
    onMenuOpen: () -> Unit,
    onMenuDismiss: () -> Unit,
    onDrawerOpen: () -> Unit,
    onSave: () -> Unit,
    onRun: () -> Unit,
    onStop: () -> Unit,
    onFind: () -> Unit,
    onGoToLine: () -> Unit,
    onExportApk: () -> Unit,
    exporting: Boolean,
    onNewFile: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    saveEnabled: Boolean,
    runEnabled: Boolean,
    isProtected: Boolean,
    wordWrap: Boolean,
    onToggleWordWrap: () -> Unit,
    fontSize: Float,
    onResetZoom: () -> Unit,
    cargoHint: Boolean,
    terminalOpen: Boolean,
    terminalCollapsed: Boolean,
    onCollapseTerminal: () -> Unit,
    onToggleTerminal: () -> Unit,
    canCloseTab: Boolean,
    onCloseTab: () -> Unit,
) {
    val openExplorerDescription = stringResource(R.string.open_explorer)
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
                onClick = onDrawerOpen,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("open_explorer")
                    .semantics { contentDescription = openExplorerDescription },
            ) {
                Icon(RustyIcons.Menu, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
            }
            Text(
                projectName + if (isGraphics) " · wgpu" else "",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                modifier = Modifier.weight(1f).basicMarquee().testTag("editor_title"),
            )
            AiActiveIndicator(compact = true)
            IconButton(
                onClick = onSave,
                enabled = saveEnabled,
                modifier = Modifier.size(48.dp).testTag("save_button"),
            ) {
                Icon(RustyIcons.Save, contentDescription = stringResource(R.string.save), tint = MaterialTheme.colorScheme.onSurface)
            }
            IconButton(
                onClick = { if (isRunning) onStop() else onRun() },
                enabled = isRunning || runEnabled,
                modifier = Modifier.size(48.dp).testTag("run_button"),
            ) {
                Icon(
                    if (isRunning) RustyIcons.Stop else RustyIcons.Play,
                    contentDescription = if (isRunning) "Stop" else "Run",
                    tint = when {
                        isRunning -> MaterialTheme.colorScheme.error
                        runEnabled -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                    },
                )
            }
            Box {
                IconButton(
                    onClick = onMenuOpen,
                    modifier = Modifier.size(48.dp).testTag("editor_overflow"),
                ) {
                    Icon(
                        RustyIcons.More,
                        contentDescription = stringResource(R.string.more_options),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = topMenuOpen, onDismissRequest = onMenuDismiss) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.new_file)) }, onClick = onNewFile)
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.rename_file)) },
                        enabled = !isProtected,
                        onClick = onRename,
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.delete_file), color = MaterialTheme.colorScheme.error) },
                        enabled = !isProtected,
                        onClick = onDelete,
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.find)) },
                        onClick = onFind,
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.go_to_line)) },
                        onClick = onGoToLine,
                    )
                    HorizontalDivider()
                    if (terminalOpen && !terminalCollapsed) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.collapse_terminal)) },
                            onClick = onCollapseTerminal,
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (terminalOpen) "Close terminal" else "Open terminal") },
                        onClick = onToggleTerminal,
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.close_tab)) },
                        enabled = canCloseTab,
                        onClick = onCloseTab,
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(if (exporting) "Exporting APK…" else "Export APK") },
                        enabled = !exporting,
                        onClick = onExportApk,
                    )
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
                                Text(stringResource(R.string.cargo_toml_bad_manifest_fails_the_build),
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
    files: List<String>,
    menuOpen: Boolean,
    onMenuOpen: () -> Unit,
    onMenuDismiss: () -> Unit,
    onPick: (String) -> Unit,
    onSaveHint: () -> Unit,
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
                    Row(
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
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                        if (selected && dirty) {
                            Text(stringResource(R.string.text),
                                style = MaterialTheme.typography.labelSmall,
                                color = RustyPalette.Rust,
                            )
                        }
                    }
                }
            }
            if (dirty) {
                Text(stringResource(R.string.unsaved_save),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    modifier = Modifier
                        .testTag("unsaved_hint")
                        .clickable(onClick = onSaveHint)
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                )
            }
            Box {
                IconButton(
                    onClick = onMenuOpen,
                    modifier = Modifier.size(48.dp).testTag("file_dropdown"),
                ) {
                    Icon(
                        RustyIcons.Files,
                        contentDescription = stringResource(R.string.all_files),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = onMenuDismiss) {
                    files.forEach { path ->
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

@Composable
private fun FindReplacePanel(
    query: String,
    onQueryChange: (String) -> Unit,
    replacement: String,
    onReplacementChange: (String) -> Unit,
    projectScope: Boolean,
    onScopeChange: (Boolean) -> Unit,
    caseSensitive: Boolean,
    onCaseChange: (Boolean) -> Unit,
    wholeWord: Boolean,
    onWholeChange: (Boolean) -> Unit,
    hits: List<FindHit>,
    selectedIndex: Int,
    onClose: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onResultClick: (FindHit) -> Unit,
    onReplace: () -> Unit,
    onReplaceAll: () -> Unit,
) {
    val countLabel = when {
        hits.isEmpty() -> stringResource(R.string.no_matches)
        projectScope -> {
            val filesCount = hits.map { it.path }.distinct().size
            "${hits.size} result" + (if (hits.size == 1) "" else "s") +
                " in $filesCount file" + (if (filesCount == 1) "" else "s")
        }
        else -> "${hits.size} result" + (if (hits.size == 1) "" else "s")
    }
    Surface(
        color = RustyPalette.SurfaceHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().testTag("find_panel"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    label = { Text(stringResource(R.string.find)) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f).testTag("find_query"),
                )
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(48.dp).testTag("find_close"),
                ) {
                    Icon(RustyIcons.Close, contentDescription = stringResource(R.string.close_find), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TextButton(
                    onClick = { onScopeChange(false) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("find_scope_file"),
                ) {
                    Text(
                        stringResource(R.string.this_file),
                        color = if (!projectScope) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                TextButton(
                    onClick = { onScopeChange(true) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("find_scope_project"),
                ) {
                    Text(
                        stringResource(R.string.project),
                        color = if (projectScope) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                TextButton(
                    onClick = { onCaseChange(!caseSensitive) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("find_case"),
                ) {
                    Text(
                        "Aa",
                        color = if (caseSensitive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                TextButton(
                    onClick = { onWholeChange(!wholeWord) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("find_word"),
                ) {
                    Text(
                        stringResource(R.string.whole_word),
                        color = if (wholeWord) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Text(
                    countLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp).testTag("find_count"),
                )
                IconButton(
                    onClick = onPrev,
                    enabled = hits.isNotEmpty(),
                    modifier = Modifier.size(48.dp).testTag("find_prev"),
                ) {
                    Icon(RustyIcons.ChevronUp, contentDescription = stringResource(R.string.previous_match), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(
                    onClick = onNext,
                    enabled = hits.isNotEmpty(),
                    modifier = Modifier.size(48.dp).testTag("find_next"),
                ) {
                    Icon(RustyIcons.ChevronDown, contentDescription = stringResource(R.string.next_match), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedTextField(
                    value = replacement,
                    onValueChange = onReplacementChange,
                    label = { Text(stringResource(R.string.replace)) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f).testTag("find_replace_query"),
                )
                TextButton(
                    onClick = onReplace,
                    enabled = query.isNotEmpty() && hits.isNotEmpty(),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("find_replace"),
                ) { Text(stringResource(R.string.replace), maxLines = 1) }
                TextButton(
                    onClick = onReplaceAll,
                    enabled = query.isNotEmpty() && hits.isNotEmpty(),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("find_replace_all"),
                ) { Text(stringResource(R.string.replace_all), maxLines = 1) }
            }
            if (hits.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 150.dp)
                        .verticalScroll(rememberScrollState())
                        .testTag("find_results"),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    hits.take(100).forEachIndexed { index, hit ->
                        val selected = index == selectedIndex
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .background(
                                    if (selected) RustyPalette.RustDeep.copy(alpha = 0.7f)
                                    else MaterialTheme.colorScheme.surface,
                                )
                                .clickable { onResultClick(hit) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .testTag("find_result_$index"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (projectScope) "${hit.path}:${hit.line}  ${hit.lineText.trim()}" else "${hit.line}: ${hit.lineText.trim()}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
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
    bottomInset: Dp,
    focusRequester: FocusRequester,
) {
    val codeStyle = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        color = RustyPalette.CodeText,
        fontSize = fontSize.sp,
        lineHeight = (fontSize * 1.4f).sp,
    )
    val logicalCount = remember(editor.text) { EditorLogic.lineCount(editor.text) }
    val gutterDigits = remember(logicalCount) { logicalCount.toString().length }
    val divider = MaterialTheme.colorScheme.outlineVariant
    val cursorLine = remember(editor.text, editor.selection.start) {
        EditorLogic.position(editor.text, editor.selection.start).first
    }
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
                    // Without wrapping, numbering only depends on line count and cursor line, so
                    // typing inside a line does not rebuild all 2,000 gutter labels.
                    val gutterKeyText = if (wordWrap) editor.text else ""
                    val gutterLayout = if (wordWrap) layout else null
                    val gutterText = remember(
                        logicalCount, cursorLine, gutterDigits, gutterKeyText, gutterLayout,
                    ) {
                        val gutterLabels: List<Pair<String, Boolean>> =
                            if (!wordWrap || gutterLayout == null || gutterLayout.layoutInput.text.text != editor.text) {
                                (1..logicalCount).map { n ->
                                    n.toString().padStart(gutterDigits) to (n == cursorLine)
                                }
                            } else {
                                var lastLogical = -1
                                (0 until gutterLayout.lineCount).map { visual ->
                                    val offset = gutterLayout.getLineStart(visual).coerceIn(0, editor.text.length)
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
                        buildAnnotatedString {
                            gutterLabels.forEachIndexed { index, (label, current) ->
                                if (index > 0) append("\n")
                                val start = length
                                append(label)
                                if (current) {
                                    addStyle(SpanStyle(color = RustyPalette.Rust), start, length)
                                }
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
                            .focusRequester(focusRequester)
                            .testTag("editor_field")
                            .onFocusChanged { onFocusChanged(it.isFocused) },
                    )
                }
            }
            if (bottomInset > 0.dp) Spacer(Modifier.height(bottomInset))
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
        modifier = Modifier.fillMaxWidth().height((ACCESSORY_DP * 2).dp).testTag("editor_accessory"),
    ) {
        Column(Modifier.fillMaxWidth()) {
            // Reserve the completions row height so appearing/completing identifiers
            // never resizes the editor viewport (comfort: no layout jumps).
            if (completions.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(ACCESSORY_DP.dp)
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    completions.forEach { word ->
                        AccessoryKey(
                            label = word,
                            modifier = Modifier.testTag("completion_$word"),
                            onClick = { onCompletion(word, wordStart, cursor) },
                        )
                    }
                }
            } else {
                Box(Modifier.fillMaxWidth().height(ACCESSORY_DP.dp))
            }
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
                    modifier = Modifier.size(ACCESSORY_DP.dp).testTag("accessory_undo"),
                ) {
                    Icon(
                        RustyIcons.Undo,
                        contentDescription = stringResource(R.string.undo),
                        tint = if (canUndo) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                    )
                }
                IconButton(
                    onClick = onRedo,
                    enabled = canRedo,
                    modifier = Modifier.size(ACCESSORY_DP.dp).testTag("accessory_redo"),
                ) {
                    Icon(
                        RustyIcons.Redo,
                        contentDescription = stringResource(R.string.redo),
                        tint = if (canRedo) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                    )
                }
                AccessoryKey(
                    label = "fn ",
                    modifier = Modifier.testTag("snippet_fn"),
                    onClick = { onSnippet("fn ") },
                )
                ACCESSORY_TOKENS.forEach { token ->
                    AccessoryKey(label = token, onClick = { onToken(token) })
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
            .height(ACCESSORY_DP.dp)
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
