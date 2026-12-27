package org.rusty.app.export

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import org.rusty.app.GraphicsActivity
import org.rusty.app.exec.ExecutionController
import org.rusty.app.exec.ExecutionState
import org.rusty.app.ui.RustyPalette

/**
 * Runtime support for APKs produced by [ProjectExporter].
 *
 * An exported APK contains the marker asset `assets/rusty-export.json`. MainActivity checks
 * for it before showing the editor: graphics projects are handed to the existing
 * [GraphicsActivity] viewport, terminal projects run through [ExecutionController] in a
 * minimal standalone screen. Project assets are extracted into app-private storage so the
 * SDK save-folder/asset APIs work without the editor.
 */
object StandaloneExport {
    private const val PROJECT_DIR_NAME = "rusty-export"

    fun readMeta(context: Context): ExportMeta? {
        return runCatching {
            context.assets.open(ExportMeta.ASSET_NAME).use { input ->
                ExportMeta.fromJson(input.readBytes().toString(Charsets.UTF_8))
            }
        }.getOrNull()
    }

    /** Extract bundled `assets/rusty-project/` files into `<filesDir>/rusty-export/`. */
    fun extractProjectAssets(context: Context): File {
        val root = File(context.filesDir, PROJECT_DIR_NAME)
        File(root, "assets").mkdirs()
        File(context.filesDir, "mcp/gfx").mkdirs()
        copyAssets(context, ExportMeta.ASSET_PREFIX.trimEnd('/'), root)
        return root
    }

    private fun copyAssets(context: Context, assetPath: String, destRoot: File) {
        val children = runCatching { context.assets.list(assetPath) }.getOrNull()
        if (children.isNullOrEmpty()) {
            val name = assetPath.substringAfterLast('/')
            if (name.isEmpty()) return
            val rel = assetPath.removePrefix(ExportMeta.ASSET_PREFIX.trimEnd('/') + "/")
            if (rel.isEmpty() || rel == assetPath) return
            val dest = File(destRoot, rel)
            dest.parentFile?.mkdirs()
            runCatching {
                context.assets.open(assetPath).use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                }
            }
            return
        }
        for (child in children) {
            val childPath = "$assetPath/$child"
            if (context.assets.list(childPath).isNullOrEmpty()) {
                val rel = childPath.removePrefix(ExportMeta.ASSET_PREFIX.trimEnd('/') + "/")
                if (rel.isEmpty() || rel == childPath) continue
                val dest = File(destRoot, rel)
                dest.parentFile?.mkdirs()
                runCatching {
                    context.assets.open(childPath).use { input ->
                        dest.outputStream().use { input.copyTo(it) }
                    }
                }
            } else {
                copyAssets(context, childPath, destRoot)
            }
        }
    }

    fun launchGraphics(activity: android.app.Activity, meta: ExportMeta) {
        val projectDir = extractProjectAssets(activity.applicationContext)
        File(activity.filesDir, "mcp/gfx").mkdirs()
        val library = File(activity.applicationInfo.nativeLibraryDir, meta.library)
        val intent = Intent(activity, GraphicsActivity::class.java)
            .putExtra(GraphicsActivity.EXTRA_PROGRAM, library.absolutePath)
            .putExtra(GraphicsActivity.EXTRA_PROJECT, meta.name)
            .putExtra(
                GraphicsActivity.EXTRA_RESULT_PATH,
                File(projectDir, ".rusty-export-result").absolutePath,
            )
        activity.startActivity(intent)
        activity.finish()
    }
}

@Composable
fun StandaloneTerminalScreen(context: Context, meta: ExportMeta) {
    val appContext = context.applicationContext
    val projectDir = remember { StandaloneExport.extractProjectAssets(appContext) }
    val nativeDir = File(appContext.applicationInfo.nativeLibraryDir)
    val controller = remember {
        ExecutionController(
            runtimeLib = File(nativeDir, "librusty_runtime.so"),
            sampleLib = File(nativeDir, meta.library),
            projectDir = projectDir,
        )
    }
    val output by controller.output.collectAsState()
    val state by controller.state.collectAsState()
    var input by remember { mutableStateOf("") }
    val running = state == ExecutionState.Running
    val status = when (val s = state) {
        ExecutionState.Idle -> "Idle"
        ExecutionState.Running -> "Running"
        is ExecutionState.Finished -> if (s.isSuccess) "Finished" else "Exited with code ${s.exitCode ?: "?"}"
        is ExecutionState.Failed -> s.message
    }
    val scroll = rememberScrollState()

    LaunchedEffect(Unit) { controller.runSample() }
    LaunchedEffect(output) { runCatching { scroll.scrollTo(scroll.maxValue) } }
    DisposableEffect(Unit) { onDispose { controller.stop() } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RustyPalette.EditorBackground)
            .systemBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    meta.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = RustyPalette.CodeText,
                    maxLines = 1,
                )
                Text(
                    status,
                    style = MaterialTheme.typography.labelSmall,
                    color = RustyPalette.CodeMuted,
                    maxLines = 2,
                )
            }
            Button(onClick = { controller.runSample() }, enabled = !running) { Text("Restart") }
            Button(onClick = { controller.stop() }, enabled = running) { Text("Stop") }
        }
        SelectionContainer(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text(
                output.ifEmpty { if (running) "Starting…" else "" },
                color = RustyPalette.CodeText,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("stdin") },
            )
            Button(
                onClick = {
                    controller.sendInput(input)
                    input = ""
                },
                enabled = running,
            ) { Text("Send") }
        }
    }
}
