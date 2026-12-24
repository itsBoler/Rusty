package org.rusty.app

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.io.File
import org.rusty.app.benchmark.UserActivity
import org.rusty.app.mcp.McpRuntime
import org.rusty.app.projects.ProjectManager
import org.rusty.app.projects.ProjectRunnerController
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.ToolchainProvisioner
import org.rusty.app.toolchain.WarmUp
import org.rusty.app.ui.EditorScreen
import org.rusty.app.ui.DiagnosticsScreen
import org.rusty.app.ui.McpStatusScreen
import org.rusty.app.ui.ProjectsScreen
import org.rusty.app.ui.SettingsScreen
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
        // Persist uncaught exceptions and the previous exit reasons (main + :gfx) so a
        // phone-only user can inspect crashes via Diagnostics without adb.
        org.rusty.app.diagnostics.CrashStore.installUncaughtHandler(applicationContext)
        org.rusty.app.diagnostics.CrashStore.capturePreviousExits(applicationContext)
        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    UiProbe.setAppResumed(true)
                    UserActivity.onResume()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    UiProbe.setAppResumed(false)
                    UserActivity.onPause()
                }
                Lifecycle.Event.ON_STOP -> UiProbe.setAppResumed(false)
                else -> Unit
            }
        })
        McpRuntime.ensureStartedIfEnabled(applicationContext)
        val validation = ValidationController(applicationContext)
        val domain = (application as RustyApp).domain
        val projectManager = domain.projects
        val runner = ProjectRunnerController(applicationContext, domain.busy)
        domain.uiRunner = runner
        val provisioner = ToolchainProvisioner(applicationContext)

        setContent {
            val testMode by McpRuntime.testMode.collectAsState()
            val banner by UiProbe.banner.collectAsState()
            val aiNotice by domain.aiNotice.collectAsState()
            SideEffect { UiProbe.setAiNotice(aiNotice) }
            MaterialTheme {
                Surface {
                    Column(Modifier.fillMaxSize()) {
                        if (testMode) {
                            Surface(
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    "TEST MODE — " +
                                        banner.ifBlank { "MCP test mode ON (test-only routes active)" },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                        if (aiNotice != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        "AI: $aiNotice",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(onClick = { domain.clearAiNotice() }) { Text("Dismiss") }
                                }
                            }
                        }
                        Box(Modifier.fillMaxWidth().weight(1f)) {
                    // On startup, sync the SDK and record (and act on) the cache-key decision. If this
                    // app update changed the SDK or the cache is otherwise stale, a warm-up
                    // runs in the background with "Preparing graphics…" progress.
                    LaunchedEffect(Unit) {
                        val abi = ToolchainManager.abiFor(Build.SUPPORTED_ABIS.firstOrNull() ?: "")
                        val installed = abi?.let {
                            ToolchainManager(applicationContext.filesDir, it).installedOrNull()
                                ?: ToolchainManager(File(applicationContext.filesDir, "validation"), it).installedOrNull()
                        }
                        if (installed != null) {
                            org.rusty.app.diagnostics.DiagnosticsStore.readWarmUp(applicationContext)?.let {
                                org.rusty.app.toolchain.WarmUpState.setExpected(it.compiled + it.fresh)
                            }
                            WarmUp.run(applicationContext, installed)
                        }
                    }

                    var screen by rememberSaveable { mutableStateOf("projects") }
                    var editingName by rememberSaveable { mutableStateOf<String?>(null) }
                    val editing = editingName?.let { name ->
                        projectManager.list().firstOrNull { it.name == name }
                    }

                    when (screen) {
                        "validation" -> ValidationScreen(validation, onBack = { screen = "projects" })
                        "diagnostics" -> DiagnosticsScreen(onBack = { screen = "projects" })
                        "mcp" -> McpStatusScreen(onBack = { screen = "settings" })
                        "settings" -> SettingsScreen(
                            onBack = { screen = "projects" },
                            onOpenMcp = { screen = "mcp" },
                        )
                        "editor" -> {
                            val project = editing
                            if (project == null) {
                                editingName = null
                                screen = "projects"
                            } else {
                                EditorScreen(
                                    manager = projectManager,
                                    runner = runner,
                                    project = project,
                                    onBack = {
                                        runner.onEditorClosed()
                                        editingName = null
                                        screen = "projects"
                                    },
                                )
                            }
                        }
                        else -> ProjectsScreen(
                            manager = projectManager,
                            provisioner = provisioner,
                            onOpen = { project ->
                                editingName = project.name
                                screen = "editor"
                            },
                            graphicsSdkDir = { runner.graphicsSdkDir() },
                            showDeveloperTools = true,
                            onOpenValidation = { screen = "validation" },
                            onOpenDiagnostics = { screen = "diagnostics" },
                            onOpenSettings = { screen = "settings" },
                        )
                    }
                        }
                    }
                }
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) UserActivity.onInput()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) UserActivity.onInput()
        return super.dispatchKeyEvent(event)
    }
}