package org.rusty.app.ui

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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

/**
 * Home: the project list plus "New project" with templates. The execution mode follows
 * the project type (graphics projects run in the viewport; terminal projects in the
 * terminal runner) — there is no global mode toggle.
 */
@Composable
fun ProjectsScreen(
    manager: ProjectManager,
    onOpen: (ProjectManager.Project) -> Unit,
    graphicsSdkDir: File? = null,
    showDeveloperTools: Boolean = false,
    onOpenValidation: () -> Unit = {},
) {
    var projects by remember { mutableStateOf(manager.list()) }
    var showNew by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var template by remember { mutableStateOf(ProjectManager.Template.TerminalHello) }
    var error by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Rusty", style = MaterialTheme.typography.headlineMedium)
        Text("Projects", style = MaterialTheme.typography.titleMedium)

        Spacer(Modifier.height(8.dp))
        Button(onClick = { showNew = true }) { Text("New project") }

        if (showNew) {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it },
                label = { Text("Project name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ProjectManager.Template.entries.forEach { option ->
                    FilterChip(
                        selected = template == option,
                        onClick = { template = option },
                        label = { Text(option.label) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    try {
                        manager.create(newName, template, graphicsSdkDir)
                        projects = manager.list()
                        newName = ""
                        showNew = false
                        error = null
                    } catch (e: Exception) {
                        error = e.message
                    }
                }) { Text("Create") }
                OutlinedButton(onClick = { showNew = false; error = null }) { Text("Cancel") }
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
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(projects) { project ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(project.name)
                            Text(
                                if (project.kind == ProjectManager.Kind.Graphics) "wgpu graphics" else "terminal",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { onOpen(project) }) { Text("Open") }
                    }
                    HorizontalDivider()
                }
            }
        }

        if (showDeveloperTools) {
            TextButton(onClick = onOpenValidation) { Text("Developer: Phase 2.5 validation") }
        }
    }
}