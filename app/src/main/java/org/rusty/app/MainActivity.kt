package org.rusty.app

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.zIndex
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
import org.rusty.app.ui.DiagnosticsScreen
import org.rusty.app.ui.EditorScreen
import org.rusty.app.ui.McpStatusScreen
import org.rusty.app.ui.ProjectsScreen
import org.rusty.app.ui.RustyPalette
import org.rusty.app.ui.RustyTheme
import org.rusty.app.ui.SettingsScreen
import org.rusty.app.ui.ValidationScreen
import org.rusty.app.validation.ValidationController

/**
 * Single-activity Compose app. Home is the project list; opening a project shows the
 * editor. Top-level test banners/AI notices are isolated composables (notice overlays
 * without reflowing the active screen).
 */
class MainActivity : ComponentActivity() {
    private var exportMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val exportMeta = org.rusty.app.export.StandaloneExport.readMeta(applicationContext)
        if (exportMeta != null) {
            exportMode = true
            if (exportMeta.kind == "graphics") {
                org.rusty.app.export.StandaloneExport.launchGraphics(this, exportMeta)
            } else {
                org.rusty.app.export.StandaloneExport.enableImmersive(this)
                setContent {
                    RustyTheme {
                        org.rusty.app.export.StandaloneTerminalScreen(applicationContext, exportMeta) {
                            finish()
                        }
                    }
                }
            }
            return
        }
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
            RustyTheme {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    Column(Modifier.fillMaxSize()) {
                        TestModeBanner()
                        Box(Modifier.fillMaxWidth().weight(1f)) {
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
                                    WarmUp.run(applicationContext, installed, ignoreBattery = true)
                                }
                            }

                            var screen by rememberSaveable { mutableStateOf("projects") }
                            var editingName by rememberSaveable { mutableStateOf<String?>(null) }
                            val editing = remember(screen, editingName) {
                                editingName?.let { name ->
                                    projectManager.list().firstOrNull { it.name == name }
                                }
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
                                            onOpenSettings = {
                                                runner.onEditorClosed()
                                                screen = "settings"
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
                                    showDeveloperTools = UiPolicy.developerToolsEnabled(BuildConfig.DEBUG),
                                    onOpenValidation = { screen = "validation" },
                                    onOpenDiagnostics = { screen = "diagnostics" },
                                    onOpenSettings = { screen = "settings" },
                                )
                            }
                        }
                    }
                    AiNoticeOverlay(Modifier.align(Alignment.TopCenter))
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (exportMode && hasFocus) {
            org.rusty.app.export.StandaloneExport.hideSystemBars(this)
        }
    }

    override fun onResume() {
        super.onResume()
        if (exportMode) {
            org.rusty.app.export.StandaloneExport.hideSystemBars(this)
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

@Composable
private fun TestModeBanner() {
    val testMode by McpRuntime.testMode.collectAsState()
    val banner by UiProbe.banner.collectAsState()
    if (!testMode) return
    Surface(
        color = RustyPalette.AmberDeep,
        contentColor = RustyPalette.Amber,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            "TEST MODE — " + banner.ifBlank { "MCP test mode ON (test-only routes active)" },
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun AiNoticeOverlay(modifier: Modifier = Modifier) {
    val domain = (androidx.compose.ui.platform.LocalContext.current.applicationContext as RustyApp).domain
    val aiNotice by domain.aiNotice.collectAsState()
    SideEffect { UiProbe.setAiNotice(aiNotice) }
    val notice = aiNotice ?: return
    Surface(
        modifier = modifier
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .fillMaxWidth()
            .zIndex(10f),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, RustyPalette.Mint.copy(alpha = 0.35f)),
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "AI: $notice",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { domain.clearAiNotice() }) { Text("Dismiss") }
        }
    }
}
