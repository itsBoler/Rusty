package org.rusty.app.projects

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import java.io.File
import org.rusty.app.StandardGraphicsActivity
import org.rusty.app.compilation.BuildEnvironment
import org.rusty.app.compilation.Builder
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.WrapperBin

/**
 * Developer proof-of-concept for the standard `winit` path (Phase 0).
 *
 * Copies the standard template from APK assets into an app-private scratch project
 * (without rewriting existing template files), builds it with Rusty's toolchain via
 * `cargo build --lib --release --target <triple>`, and launches
 * [StandardGraphicsActivity] with the produced library.
 */
object StandardPoc {
    private const val TAG = "RustyStandardPoc"
    private const val PROJECT_DIR = "rusty/standard-poc"
    private const val TEMPLATE_ASSET = "standard-template"
    private val TEMPLATE_FILES = listOf("Cargo.toml", "src/main.rs", "src/lib.rs")

    fun buildAndRun(context: Context, onProgress: (String) -> Unit = {}): String {
        val abi = ToolchainManager.abiFor(Build.SUPPORTED_ABIS.firstOrNull() ?: "")
            ?: return "ERROR: unsupported device ABI"
        val toolchain = ToolchainManager(context.filesDir, abi).installedOrNull()
            ?: ToolchainManager(File(context.filesDir, "validation"), abi).installedOrNull()
            ?: return "ERROR: Rust toolchain is not installed"
        val project = File(context.filesDir, PROJECT_DIR)
        try {
            copyTemplateIfMissing(context, project)
        } catch (e: Exception) {
            Log.e(TAG, "template copy failed", e)
            return "ERROR: could not prepare template: ${e.message}"
        }
        // A winit event loop can only be created once per process; drop any old session.
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            am?.killBackgroundProcesses("${context.packageName}:gfxna")
        }
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val env = BuildEnvironment(
            toolchain = toolchain,
            nativeLibDir = nativeDir,
            wrapperDir = WrapperBin.ensure(context),
            clangTarget = "${toolchain.triple}31",
            triple = toolchain.triple,
            targetDir = ProjectBuilder.projectTargetDir(context.filesDir, project),
            cargoHome = File(context.filesDir, "rusty/cargo"),
        )
        onProgress("Building standard winit template…")
        val result = Builder(env).compile(
            crateDir = project,
            crateName = "app",
            libOnly = true,
            release = true,
            onLine = { _, line ->
                if (line.contains("Compiling") || line.startsWith("Finished") ||
                    line.startsWith("error") || line.startsWith("warning:")
                ) {
                    Log.i(TAG, line)
                    onProgress(line.take(200))
                }
            },
        )
        if (!result.success || result.sharedLibrary == null) {
            val tail = result.output.trim().lines().takeLast(20).joinToString("\n")
            Log.e(TAG, "standard POC build failed:\n$tail")
            return "ERROR: standard POC build failed\n${result.output.trim().lines().takeLast(6).joinToString("\n")}"
        }
        val library = result.sharedLibrary
        Log.i(TAG, "built standard winit library: ${library.absolutePath}")
        val intent = Intent(context, StandardGraphicsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(StandardGraphicsActivity.EXTRA_PROGRAM, library.absolutePath)
            .putExtra(StandardGraphicsActivity.EXTRA_PROJECT_DIR, project.absolutePath)
        context.startActivity(intent)
        return "Launched standard winit app (${library.name}, compiled ${result.compiled} crates)"
    }

    private fun copyTemplateIfMissing(context: Context, project: File) {
        project.mkdirs()
        for (rel in TEMPLATE_FILES) {
            val dest = File(project, rel)
            if (dest.isFile) continue // never rewrite the standard project's own files
            dest.parentFile?.mkdirs()
            context.assets.open("$TEMPLATE_ASSET/$rel").use { input ->
                dest.outputStream().use { input.copyTo(it) }
            }
        }
    }
}
