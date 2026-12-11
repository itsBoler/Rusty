package org.rusty.app.ui

import androidx.compose.foundation.border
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.rusty.app.projects.EditorLogic
import org.rusty.app.projects.ProjectManager
import org.rusty.app.projects.ProjectRunnerController

@Composable
fun EditorScreen(
    manager: ProjectManager,
    runner: ProjectRunnerController,
    project: ProjectManager.Project,
    onBack: () -> Unit,
) {
    val status by runner.status.collectAsState()
    val output by runner.output.collectAsState()
    val highlight = remember { RustSyntaxHighlight() }
    var editor by remember(project) {
        mutableStateOf(TextFieldValue(manager.readMain(project)))
    }
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var viewportWidth by remember { mutableStateOf(0) }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Back") }
            Text(project.name, style = MaterialTheme.typography.titleLarge)
        }

        Spacer(Modifier.height(8.dp))

        val codeStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
        val lineCount = EditorLogic.lineCount(editor.text)
        val gutterDigits = lineCount.toString().length

        Column(
            Modifier.fillMaxWidth().weight(1.2f)
                .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small)
                .verticalScroll(vScroll),
        ) {
            Row {
                // Line-number gutter. It shares the single vertical scroll with the code,
                // so alignment is structural rather than synchronised.
                Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                    for (n in 1..lineCount) {
                        Text(
                            text = n.toString().padStart(gutterDigits),
                            style = codeStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.End,
                        )
                    }
                }
                VerticalDivider()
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

        // Keep the cursor visible horizontally while typing near the right edge.
        LaunchedEffect(editor.selection, textLayout, viewportWidth) {
            val layout = textLayout ?: return@LaunchedEffect
            if (viewportWidth == 0 || editor.text.isEmpty()) return@LaunchedEffect
            val offset = editor.selection.start.coerceIn(0, editor.text.length)
            val rect = layout.getCursorRect(offset)
            val visibleLeft = hScroll.value
            val visibleRight = hScroll.value + viewportWidth
            when {
                rect.left < visibleLeft -> hScroll.animateScrollTo(rect.left.toInt())
                rect.right > visibleRight -> hScroll.animateScrollTo((rect.right - viewportWidth).toInt())
            }
        }

        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val (line, column) = EditorLogic.position(editor.text, editor.selection.start)
            Text("Ln $line, Col $column", style = MaterialTheme.typography.labelSmall)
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { runner.save(project, editor.text); runner.run(project, editor.text) }) {
                Text("Save & Run")
            }
            OutlinedButton(onClick = { runner.stop() }) { Text("Stop") }
        }

        Spacer(Modifier.height(8.dp))
        Text("Status: $status", style = MaterialTheme.typography.bodyMedium)

        Spacer(Modifier.height(8.dp))
        Surface(
            Modifier.fillMaxWidth().weight(0.8f),
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Text(
                output.ifEmpty { "Program / compiler output appears here." },
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(8.dp),
            )
        }
    }
}
