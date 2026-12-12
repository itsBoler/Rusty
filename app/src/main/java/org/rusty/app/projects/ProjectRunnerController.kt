package org.rusty.app.projects

import android.content.Context
import android.content.Intent
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.rusty.app.GraphicsActivity
import org.rusty.app.compilation.BuildEnvironment
import org.rusty.app.compilation.Builder
import org.rusty.app.compilation.Diagnostic
import org.rusty.app.exec.ExecutionController
import org.rusty.app.exec.ExecutionState
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.WarmUpState

/**
 * Compiles the user's project on-device with the installed toolchain and runs the
 * produced `cdylib` through the Rusty runtime, streaming status and output.
 * Reuses the toolchain installed by the Phase-2.5 validation if the production
 * location is empty, so a user who already installed it does not re-download.
 */
class ProjectRunnerController(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow("Idle")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _output = MutableStateFlow("")
    val output: StateFlow<String> = _output.asStateFlow()

    @Volatile
    private var run: ExecutionController? = null

    private fun abi(): String? =
        ToolchainManager.abiFor(android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "")

    private fun toolchain(): ToolchainManager.Installed? {
        val abi = abi() ?: return null
        ToolchainManager(context.filesDir, abi).installedOrNull()?.let { return it }
        // Reuse the Phase-2.5 install so no second 400 MB download is required.
        val validationBase = File(context.filesDir, "validation")
        return ToolchainManager(validationBase, abi).installedOrNull()
    }

    /**
     * One `CARGO_TARGET_DIR` shared by every project, so compiled dependencies (e.g.
     * wgpu) are built once and reused across projects. Cargo locks it for the duration
     * of a build, so concurrent builds serialize safely.
     */
    private fun sharedTargetDir(): File = File(context.filesDir, "rusty/target")

    /**
     * Stamp the shared cache with rustc version + template profile + cache format. On a
     * mismatch (app update changed any of these) the cache is cleared so stale artifacts
     * are never reused.
     */
    private fun ensureCacheKey(toolchain: ToolchainManager.Installed) {
        val dir = sharedTargetDir()
        val keyFile = File(dir, ".rusty-cache-key")
        val key = "format=${ProjectManager.CACHE_FORMAT};rustc=${toolchain.rustVersion};" +
            "profile=${ProjectManager.CACHE_PROFILE_KEY}"
        if (keyFile.isFile && keyFile.readText().trim() == key) return
        dir.deleteRecursively()
        dir.mkdirs()
        keyFile.writeText(key)
    }

    fun save(project: ProjectManager.Project, source: String) {
        project.mainRs.parentFile?.mkdirs()
        project.mainRs.writeText(source)
    }

    fun run(project: ProjectManager.Project, source: String) {
        val toolchain = toolchain()
        if (toolchain == null) {
            _status.value = "Toolchain not installed (open Developer: Phase 2.5 validation to install it)"
            return
        }
        save(project, source)
        _output.value = ""
        scope.launch {
            try {
                _status.value = "Compiling"
                val startedAt = System.currentTimeMillis()
                ensureCacheKey(toolchain)
                val nativeDir = File(context.applicationInfo.nativeLibraryDir)
                val env = BuildEnvironment(
                    toolchain = toolchain,
                    nativeLibDir = nativeDir,
                    clangTarget = "${toolchain.triple}31",
                    triple = toolchain.triple,
                    targetDir = sharedTargetDir(),
                    cargoHome = File(context.filesDir, "rusty/cargo"),
                )
                val result = Builder(env).compile(project.dir, project.name.replace('-', '_'))
                val compileMs = System.currentTimeMillis() - startedAt
                if (!result.success) {
                    _status.value = "Compile failed (${compileMs}ms)"
                    _output.value = buildFailureLog(result.diagnostics, result.output)
                    return@launch
                }
                val so = result.sharedLibrary
                if (so == null) {
                    _status.value = "No library produced"
                    return@launch
                }

                _status.value = "Running"
                _output.value = result.output
                val controller = ExecutionController(File(nativeDir, "librusty_runtime.so"), so)
                run = controller
                controller.runSample()
                val state = withTimeout(120_000) {
                    controller.state.first { it is ExecutionState.Finished || it is ExecutionState.Failed }
                }
                _output.value = buildString {
                    append(result.output)
                    val program = controller.output.value
                    if (program.isNotEmpty()) {
                        append('\n')
                        append(program)
                    }
                }
                val runMs = System.currentTimeMillis() - startedAt - compileMs
                val outcome = when {
                    state is ExecutionState.Finished && state.isSuccess -> "Finished"
                    state is ExecutionState.Finished -> "Exited with code ${state.exitCode}"
                    else -> "Failed"
                }
                _status.value = "$outcome (compile ${compileMs}ms, run ${runMs}ms)"
            } catch (t: Throwable) {
                _status.value = "Error: ${t.message}"
            }
        }
    }

    /** Terminate the running program. */
    fun stop() {
        run?.stop()
    }

    /** Full compile log: rendered diagnostics (if any) followed by the untruncated raw output. */
    private fun buildFailureLog(diagnostics: List<Diagnostic>, rawOutput: String): String {
        val diags = diagnostics.joinToString("\n") { it.render() }
        return if (diags.isEmpty()) rawOutput else diags + "\n\n" + rawOutput
    }

    /** Forward a line of user input to the running program's stdin. */
    fun sendInput(line: String) {
        run?.sendInput(line)
    }

    /** The vendored SDK dir for the installed toolchain, or null if it isn't installed. */
    fun graphicsSdkDir(): File? = toolchain()?.let { File(it.prefix, "sdk") }

    /**
     * Compile a graphics project on-device (cargo, since targetSdk 28 permits running crate
     * build scripts) and open the produced `cdylib` in the graphics viewport.
     */
    fun runGraphics(project: ProjectManager.Project, source: String) {
        val toolchain = toolchain()
        if (toolchain == null) {
            _status.value = "Toolchain not installed (open Developer: Phase 2.5 validation to install it)"
            return
        }
        save(project, source)
        _output.value = ""
        scope.launch {
            try {
                _status.value = "Compiling…"
                val startedAt = System.currentTimeMillis()
                // Live elapsed feedback: the first wgpu build compiles the dependency tree.
                val ticker = launch {
                    while (true) {
                        val s = (System.currentTimeMillis() - startedAt) / 1000
                        val lead = if (WarmUpState.running.value) "Waiting for warm-up…" else "Compiling…"
                        _status.value = "$lead ${s}s — the first wgpu build can take a few minutes"
                        delay(1_000)
                    }
                }
                ensureCacheKey(toolchain)
                val nativeDir = File(context.applicationInfo.nativeLibraryDir)
                val env = BuildEnvironment(
                    toolchain = toolchain,
                    nativeLibDir = nativeDir,
                    clangTarget = "${toolchain.triple}31",
                    triple = toolchain.triple,
                    targetDir = sharedTargetDir(),
                    cargoHome = File(context.filesDir, "rusty/cargo"),
                )
                val result = try {
                    Builder(env).compile(project.dir, project.name.replace('-', '_'))
                } finally {
                    ticker.cancel()
                }
                val compileMs = System.currentTimeMillis() - startedAt
                if (!result.success) {
                    _status.value = "Compile failed (${compileMs}ms)"
                    _output.value = buildFailureLog(result.diagnostics, result.output)
                    return@launch
                }
                val so = result.sharedLibrary
                if (so == null) {
                    _status.value = "No library produced (${compileMs}ms)"
                    return@launch
                }
                _status.value = "Launching (compile ${compileMs}ms)"
                _output.value = result.output
                val intent = Intent(context, GraphicsActivity::class.java)
                    .putExtra(GraphicsActivity.EXTRA_PROGRAM, so.absolutePath)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            } catch (t: Throwable) {
                _status.value = "Error: ${t.message}"
            }
        }
    }
}