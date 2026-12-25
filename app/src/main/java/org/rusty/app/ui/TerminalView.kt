package org.rusty.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/** A read-only, auto-scrolling terminal view for program output. */
@Composable
fun TerminalView(output: String, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    LaunchedEffect(output) { scroll.scrollTo(scroll.maxValue) }
    Surface(
        modifier = modifier,
        color = RustyPalette.EditorBackground,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.medium,
    ) {
        Box(
            Modifier.fillMaxSize().background(RustyPalette.EditorBackground)
                .verticalScroll(scroll).padding(8.dp),
        ) {
            Text(
                text = output.ifEmpty { "Program output will appear here." },
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                color = if (output.isEmpty()) RustyPalette.CodeMuted else RustyPalette.CodeText,
            )
        }
    }
}
