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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.io.File
import org.rusty.app.GraphicsActivity
import org.rusty.app.GraphicsExit
import org.rusty.app.projects.EditorLogic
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
        val outcome = fromActivity
            ?: fromFile
            ?: GraphicsExit.describe(context, graphicsStartedAt)
            ?: "graphics program crashed (no result)"
        runner.reportGraphicsOutcome(outcome)
    }
    LaunchedEffect(graphicsLaunch) {
        val so = graphicsLaunch ?: return@LaunchedEffect
        val intent = Intent(context, GraphicsActivity::class.java)
            .putExtra(GraphicsActivity.EXTRA_PROGRAM, so.absolutePath)
            .putExtra(GraphicsActivity.EXTRA_RESULT_PATH, File(project.dir, RESULT_FILE).absolutePath)
        graphicsStartedAt = System.currentTimeMillis()
        graphicsLauncher.launch(intent)
        runner.consumeGraphicsLaunch()
    }
    val highlight = remember { RustSyntaxHighlight() }
    var editor by remember(project) {
        mutableStateOf(TextFieldValue(manager.readMain(project)))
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
            TextButton(onClick = onBack) { Text("← Back") }
            Text(project.name, style = MaterialTheme.typography.titleLarge)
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
                            modifier = Modifier.padding(8.dp),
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
                ) { Text(snippet, fontFamily = FontFamily.Monospace) }
            }
        }

        Spacer(Modifier.height(8.dp))
        val isGraphics = project.kind == ProjectManager.Kind.Graphics
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                if (isGraphics) {
                    runner.runGraphics(project, editor.text)
                } else {
                    runner.save(project, editor.text)
                    runner.run(project, editor.text)
                }
            }) {
                Text(if (isGraphics) "Save & Run (graphics)" else "Save & Run")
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
                                    if (diag.line != null) {
                                        val start = EditorLogic.offsetOf(
                                            editor.text,
                                            diag.line,
                                            diag.column ?: 1,
                                        )
                                        val end = if (diag.endLine != null) {
                                            EditorLogic.offsetOf(
                                                editor.text,
                                                diag.endLine,
                                                diag.endColumn ?: 1,
                                            )
                                        } else {
                                            start
                                        }
                                        editor = editor.copy(selection = TextRange(start, maxOf(start, end)))
                                    }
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
