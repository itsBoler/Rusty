package org.rusty.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.rusty.app.exec.ExecutionController
import org.rusty.app.exec.ExecutionState

/** Execution modes offered by Rusty. */
enum class ExecutionMode(val label: String) {
    Rust("Rust"),
    RustWgpu("Rust + wgpu"),
}

@Composable
fun HomeScreen(
    controller: ExecutionController,
    onOpenValidation: () -> Unit = {},
    onOpenGraphics: () -> Unit = {},
    onOpenProjects: () -> Unit = {},
) {
    val state by controller.state.collectAsState()
    val output by controller.output.collectAsState()
    var mode by remember { mutableStateOf(ExecutionMode.Rust) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
    ) {
        Text("Rusty", style = MaterialTheme.typography.headlineMedium)
        Text(
            "A local Rust runner for Android",
            style = MaterialTheme.typography.bodyMedium,
        )

        Spacer(Modifier.height(12.dp))

        Button(onClick = onOpenProjects) { Text("Projects") }
        Spacer(Modifier.height(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ExecutionMode.entries.forEach { option ->
                FilterChip(
                    selected = mode == option,
                    onClick = { mode = option },
                    label = { Text(option.label) },
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    if (mode == ExecutionMode.Rust) controller.runSample() else onOpenGraphics()
                },
                enabled = state != ExecutionState.Running,
            ) {
                Text("Run")
            }
            OutlinedButton(
                onClick = { controller.stop() },
                enabled = state == ExecutionState.Running,
            ) {
                Text("Stop")
            }
        }

        Spacer(Modifier.height(8.dp))

        Text(statusText(state), style = MaterialTheme.typography.bodyMedium)

        Spacer(Modifier.height(8.dp))

        TerminalView(output, Modifier.fillMaxWidth().weight(1f))

        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onOpenValidation) {
            Text("Developer: Phase 2.5 validation")
        }
        TextButton(onClick = onOpenGraphics) {
            Text("Developer: wgpu demo (triangle)")
        }
    }
}
private fun statusText(state: ExecutionState): String = when (state) {
    ExecutionState.Idle -> "Idle"
    ExecutionState.Running -> "Running…"
    is ExecutionState.Finished ->
        if (state.exitCode == 0) {
            "Process finished successfully."
        } else {
            "Process exited with code ${state.exitCode}."
        }
    is ExecutionState.Failed -> "Error: ${state.message}"
}
