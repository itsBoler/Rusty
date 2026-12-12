package org.rusty.app

import android.content.Intent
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
import org.rusty.app.exec.ExecutionController
import org.rusty.app.graphics.GraphicsHost
import org.rusty.app.projects.ProjectManager
import org.rusty.app.projects.ProjectRunnerController
import org.rusty.app.ui.EditorScreen
import org.rusty.app.ui.GraphicsDemosScreen
import org.rusty.app.ui.HomeScreen
import org.rusty.app.ui.ProjectsScreen
import org.rusty.app.ui.ValidationScreen
import org.rusty.app.validation.ValidationController

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val controller = ExecutionController.forContext(applicationContext)
        val validation = ValidationController(applicationContext)
        val projectManager = ProjectManager(File(applicationContext.filesDir, "projects"))
        val runner = ProjectRunnerController(applicationContext)

        setContent {
            MaterialTheme {
                Surface {
                    var screen by remember { mutableStateOf("home") }
                    var editing by remember { mutableStateOf<ProjectManager.Project?>(null) }

                    when (screen) {
                        "validation" -> ValidationScreen(validation, onBack = { screen = "home" })
                        "projects" -> ProjectsScreen(
                            manager = projectManager,
                            onOpen = { project ->
                                editing = project
                                screen = "editor"
                            },
                            onBack = { screen = "home" },
                            graphicsSdkDir = runner.graphicsSdkDir(),
                        )
                        "graphicsDemos" -> GraphicsDemosScreen(
                            onRun = { demo ->
                                startActivity(
                                    Intent(this, GraphicsActivity::class.java).putExtra(
                                        GraphicsActivity.EXTRA_PROGRAM,
                                        GraphicsHost.bundledProgram(applicationContext, demo.file),
                                    ),
                                )
                            },
                            onBack = { screen = "home" },
                        )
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
                        else -> HomeScreen(
                            controller = controller,
                            onOpenValidation = { screen = "validation" },
                            onOpenProjects = { screen = "projects" },
                            onOpenGraphics = { screen = "graphicsDemos" },
                        )
                    }
                }
            }
        }
    }
}