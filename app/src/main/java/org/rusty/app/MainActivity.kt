package org.rusty.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.io.File
import org.rusty.app.projects.ProjectManager
import org.rusty.app.projects.ProjectRunnerController
import org.rusty.app.toolchain.ToolchainProvisioner
import org.rusty.app.ui.EditorScreen
import org.rusty.app.ui.ProjectsScreen
import org.rusty.app.ui.ValidationScreen
import org.rusty.app.validation.ValidationController

/**
 * Single-activity Compose app. Home is the project list; opening a project shows the
 * editor, and the project's type decides whether Run builds a terminal program or a
 * wgpu graphics program. Developer tooling is shown only in debug builds.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val validation = ValidationController(applicationContext)
        val projectManager = ProjectManager(File(applicationContext.filesDir, "projects"))
        val runner = ProjectRunnerController(applicationContext)
        val provisioner = ToolchainProvisioner(applicationContext)

        setContent {
            MaterialTheme {
                Surface {
                    var screen by remember { mutableStateOf("projects") }
                    var editing by remember { mutableStateOf<ProjectManager.Project?>(null) }

                    when (screen) {
                        "validation" -> ValidationScreen(validation, onBack = { screen = "projects" })
                        "editor" -> {
                            val project = editing
                            if (project == null) {
                                screen = "projects"
                            } else {
                                EditorScreen(
                                    manager = projectManager,
                                    runner = runner,
                                    project = project,
                                    onBack = { screen = "projects" },
                                )
                            }
                        }
                        else -> ProjectsScreen(
                            manager = projectManager,
                            provisioner = provisioner,
                            onOpen = { project ->
                                editing = project
                                screen = "editor"
                            },
                            graphicsSdkDir = { runner.graphicsSdkDir() },
                            showDeveloperTools = BuildConfig.DEBUG,
                            onOpenValidation = { screen = "validation" },
                        )
                    }
                }
            }
        }
    }
}