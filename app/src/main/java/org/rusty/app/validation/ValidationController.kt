package org.rusty.app.validation

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.StatFs
import android.util.Log
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.rusty.app.compilation.BuildEnvironment
import org.rusty.app.compilation.Builder
import org.rusty.app.exec.ExecutionController
import org.rusty.app.exec.ExecutionState
import org.rusty.app.toolchain.ToolchainManager

/**
 * In-app Phase 2.5 validation for a phone-only setup: import the toolchain bundle
 * via the system file picker, install it, compile a program, link, load, execute,
 * and Stop — all on the device, no PC/ADB/host required.
 *
 * Everything is written under `filesDir/validation/`, never `filesDir/rusty/` or any
 * user project location, so it cannot overwrite existing Rusty user data.
 */
class ValidationController(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val root = File(context.filesDir, "validation")

    private val _phase = MutableStateFlow("Idle")
    val phase: StateFlow<String> = _phase.asStateFlow()

    private val _log = MutableStateFlow("")
    val log: StateFlow<String> = _log.asStateFlow()

    @Volatile private var run: ExecutionController? = null
    @Volatile private var installed: ToolchainManager.Installed? = null

    private fun say(message: String) {
        Log.i(TAG, message)
        _log.value += message + "\n"
    }

    fun reset() {
        _log.value = ""
        _phase.value = "Idle"
    }

    fun reportText(): String = _log.value

    private fun deviceAbi(): String =
        ToolchainManager.abiFor(Build.SUPPORTED_ABIS[0])
            ?: throw IllegalStateException("unsupported ABI ${Build.SUPPORTED_ABIS[0]}")

    /** Copy [uri] to cache, verify [expectedSha], and install into the isolated root. */
    fun importToolchain(uri: Uri, expectedSha: String) {
        scope.launch {
            try {
                reset()
                _phase.value = "Copying"
                if (expectedSha.isBlank()) {
                    say("ERROR: paste the expected SHA-256 from SHA256SUMS first.")
                    _phase.value = "Failed"
                    return@launch
                }
                val zip = File(File(context.cacheDir, "validation-import").apply { mkdirs() }, "toolchain.zip")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    zip.outputStream().use { output -> input.copyTo(output) }
                } ?: throw IllegalStateException("could not read the selected file")

                val computed = ToolchainManager.sha256(zip)
                say("device sdk=${Build.VERSION.SDK_INT} abi=${Build.SUPPORTED_ABIS[0]}")
                say("zip bytes=${zip.length()} sha256=$computed")
                if (!computed.equals(expectedSha.trim(), ignoreCase = true)) {
                    say("ERROR: sha256 mismatch (expected ${expectedSha.trim()})")
                    _phase.value = "Failed"
                    return@launch
                }

                val manager = ToolchainManager(root, deviceAbi())
                _phase.value = "Installing"
                val start = System.currentTimeMillis()
                manager.installFromZip(zip, expectedSha.trim())
                installed = manager.installedOrNull()
                val stat = StatFs(context.filesDir.path)
                say("installed bytes=${manager.installedSizeBytes()} in ${System.currentTimeMillis() - start} ms")
                say("free bytes=${stat.availableBytes} total bytes=${stat.totalBytes}")
                say("compatibility: bundle rustVersion/abi match app ${ToolchainManager.RUST_VERSION} / ${deviceAbi()}")
                zip.delete()
                _phase.value = "Installed"
            } catch (t: Throwable) {
                say("ERROR: ${t.message}")
                _phase.value = "Failed"
            }
        }
    }

    fun runHello() = runProgram(HELLO, "hello", awaitFinish = true)

    fun runSpin() = runProgram(SPIN, "spin", awaitFinish = false)

    fun stop() {
        run?.stop()
        say("stop requested")
    }

    private fun currentToolchain(): ToolchainManager.Installed? =
        installed ?: runCatching { ToolchainManager(root, deviceAbi()).installedOrNull() }.getOrNull()

    private fun runProgram(program: String, name: String, awaitFinish: Boolean) {
        val toolchain = currentToolchain()
        if (toolchain == null) {
            say(
                "No toolchain installed (app data may have been cleared). Tap " +
                    "“Pick + install toolchain bundle” and choose the aarch64 .zip you " +
                    "already downloaded — no need to download it again.",
            )
            return
        }
        scope.launch {
            try {
                _phase.value = "Compiling"
                val project = File(root, "projects/$name")
                writeProject(project, program)
                val nativeDir = File(context.applicationInfo.nativeLibraryDir)
                val env = BuildEnvironment(
                    toolchain = toolchain,
                    nativeLibDir = nativeDir,
                    clangTarget = "${toolchain.triple}31",
                    triple = toolchain.triple,
                    targetDir = File(root, "target/${toolchain.abi}"),
                    cargoHome = File(root, "cargo"),
                )
                val start = System.currentTimeMillis()
                val result = Builder(env).compile(project)
                say("compile ms=${System.currentTimeMillis() - start} success=${result.success} exit=${result.exitCode} so=${result.sharedLibrary?.name}")
                result.diagnostics.take(20).forEach { say("diag: ${it.render()}") }
                if (!result.success) {
                    say("ERROR: compile failed")
                    _phase.value = "Failed"
                    return@launch
                }
                val mem = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
                say("app PSS KB=${mem.totalPss}")

                _phase.value = "Running"
                val controller = ExecutionController(
                    File(nativeDir, "librusty_runtime.so"),
                    result.sharedLibrary!!,
                )
                run = controller
                controller.runSample()
                if (awaitFinish) {
                    val state = withTimeout(30_000) {
                        controller.state.first { it is ExecutionState.Finished || it is ExecutionState.Failed }
                    }
                    say("run state=$state")
                    say("run output: ${controller.output.value.trim()}")
                    _phase.value = if (state is ExecutionState.Finished && state.isSuccess) "Success" else "Failed"
                } else {
                    withTimeout(30_000) { controller.state.first { it == ExecutionState.Running } }
                    say("long program running — tap Stop")
                    _phase.value = "Running (tap Stop)"
                    val state = withTimeout(120_000) { controller.state.first { it is ExecutionState.Finished } }
                    say("stopped -> $state")
                    _phase.value = "Stopped"
                }
                saveReport()
            } catch (t: Throwable) {
                say("ERROR: ${t.message}")
                _phase.value = "Failed"
            }
        }
    }

    private fun writeProject(dir: File, program: String) {
        dir.deleteRecursively()
        File(dir, "src").mkdirs()
        File(dir, "Cargo.toml").writeText(
            "[package]\nname = \"ondevice\"\nversion = \"0.1.0\"\nedition = \"2021\"\n\n" +
                "[lib]\ncrate-type = [\"cdylib\"]\npath = \"src/lib.rs\"\n",
        )
        File(dir, "src/program.rs").writeText(program)
        File(dir, "src/lib.rs").writeText(
            "mod user {\n    include!(\"program.rs\");\n\n" +
                "    #[no_mangle]\n    pub extern \"C\" fn rusty_abi_version() -> u32 { 1 }\n\n" +
                "    #[no_mangle]\n    pub extern \"C\" fn rusty_entry() -> i32 { main(); 0 }\n}\n",
        )
    }

    private fun saveReport() {
        val file = File(root, "report.txt")
        file.parentFile?.mkdirs()
        file.writeText(_log.value)
    }

    private companion object {
        const val TAG = "RustyValidation"
        const val HELLO =
            "fn main() {\n    println!(\"Hello from on-device Rusty!\");\n    let a = 10;\n    let b = 20;\n    println!(\"Result: {}\", a + b);\n}\n"
        const val SPIN =
            "fn main() {\n    println!(\"compiled program running\");\n    loop { std::thread::sleep(std::time::Duration::from_millis(100)); }\n}\n"
    }
}