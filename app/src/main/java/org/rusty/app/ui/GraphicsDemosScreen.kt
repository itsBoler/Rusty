package org.rusty.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** A prebuilt wgpu program bundled with the app. */
data class GraphicsDemo(val title: String, val file: String, val description: String)

/**
 * Lists the bundled wgpu sample programs. Each opens the graphics viewport. Building
 * user-authored wgpu crates on-device is blocked by Android's no-exec-from-app-data
 * policy (cargo can't run crate build scripts), so this offers ready-made demos instead.
 */
@Composable
fun GraphicsDemosScreen(onRun: (GraphicsDemo) -> Unit, onBack: () -> Unit) {
    val demos = remember {
        listOf(
            GraphicsDemo("Triangle", "libgfx_triangle.so", "Animated triangle rendered with wgpu."),
            GraphicsDemo("Clear color", "libgfx_clear.so", "Fills the viewport with a solid color."),
            GraphicsDemo("Adapter probe", "libgfx_probe.so", "Initializes wgpu and reports the chosen adapter."),
        )
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Back") }
            Text("Graphics demos", style = MaterialTheme.typography.titleLarge)
        }
        Text(
            "Prebuilt wgpu programs, rendered in the graphics viewport.",
            style = MaterialTheme.typography.bodySmall,
        )

        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.fillMaxWidth()) {
            items(demos) { demo ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(demo.title, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            demo.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(onClick = { onRun(demo) }) { Text("Run") }
                }
                HorizontalDivider()
            }
        }
    }
}