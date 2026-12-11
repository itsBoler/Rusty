package org.rusty.app.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import org.rusty.app.projects.ProjectManager

@Composable
fun ProjectsScreen(
    manager: ProjectManager,
    onOpen: (ProjectManager.Project) -> Unit,
    onBack: () -> Unit,
    graphicsSdkDir: File? = null,
) {
    var projects by remember { mutableStateOf(manager.list()) }
    var showNew by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var graphics by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Back") }
            Text("Projects", style = MaterialTheme.typography.titleLarge)
        }

        Spacer(Modifier.height(8.dp))
        Button(onClick = { showNew = true }) { Text("New project") }

        if (showNew) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Project name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(0.6f),
                )
                Button(onClick = {
                    try {
                        manager.create(newName, graphics = graphics, sdkDir = graphicsSdkDir)
                        projects = manager.list()
                        newName = ""
                        showNew = false
                        error = null
                    } catch (e: Exception) {
                        error = e.message
                    }
                }) { Text("Create") }
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { graphics = !graphics }) {
                    Text(if (graphics) "Graphics (wgpu): ON" else "Graphics (wgpu): off")
                }
            }
        }

        error?.let {
            Spacer(Modifier.height(4.dp))
            Text("Error: $it", color = MaterialTheme.colorScheme.error)
        }

        Spacer(Modifier.height(8.dp))
        if (projects.isEmpty()) {
            Text("No projects yet. Create one to start writing Rust.")
        } else {
            LazyColumn(Modifier.fillMaxWidth()) {
                items(projects) { project ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (project.kind == ProjectManager.Kind.Graphics) {
                                "${project.name}  (graphics)"
                            } else {
                                project.name
                            },
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { onOpen(project) }) { Text("Open") }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}