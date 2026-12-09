package org.rusty.app

import android.os.Build
import android.os.Debug
import android.os.StatFs
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.compilation.BuildEnvironment
import org.rusty.app.compilation.Builder
import org.rusty.app.exec.ExecutionController
import org.rusty.app.exec.ExecutionState
import org.rusty.app.toolchain.ToolchainManager

/**
 * End-to-end on-device proof: install the toolchain from a URL, compile a
 * user-provided Rust program to a `cdylib` for the device ABI, then load and run it
 * through the existing Rusty runtime.
 *
 * The emulator is x86_64, so the compiled `.so` targets `x86_64-linux-android`
 * (an `aarch64` library cannot be loaded on an x86_64 emulator). This proves the
 * pipeline, not ARM64 device execution.
 *
 * Requires instrumentation args `toolchainUrl` and `toolchainSha` (see CI).
 */
@RunWith(AndroidJUnit4::class)
class OnDeviceCompileTest {

    private val results = StringBuilder()

    private fun record(line: String) {
        Log.i(TAG, "RUSTY_E2E $line")
        results.appendLine(line)
    }

    private fun context() = InstrumentationRegistry.getInstrumentation().targetContext

    /** Isolated root so the test never touches existing Rusty user data. */
    private fun validationRoot() = File(context().filesDir, "validation-it")

    private fun writeResults(name: String) {
        val out = File(validationRoot(), name)
        out.parentFile?.mkdirs()
        out.writeText(results.toString())
    }

    private fun abi(): String = ToolchainManager.abiFor(Build.SUPPORTED_ABIS[0]) ?: "x86_64"

    private fun triple(abi: String) = if (abi == "aarch64") "aarch64-linux-android" else "x86_64-linux-android"

    private fun argsOrSkip(): Pair<String, String> {
        val args = InstrumentationRegistry.getArguments()
        val url = args.getString("toolchainUrl")
        val sha = args.getString("toolchainSha")
        assumeTrue("toolchainUrl/toolchainSha not provided", url != null && sha != null)
        return url!! to sha!!
    }

    private fun download(url: String, dest: File) {
        var last: Exception? = null
        repeat(4) { attempt ->
            try {
                (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 180_000
                }.inputStream.use { input -> dest.outputStream().use { input.copyTo(it) } }
                return
            } catch (e: Exception) {
                last = e
                Thread.sleep(2_000L * (attempt + 1))
            }
        }
        throw last ?: IllegalStateException("download failed")
    }

    /** Install the toolchain on first use; returns the installed toolchain. */
    private fun ensureToolchain(): ToolchainManager.Installed {
        val (url, sha) = argsOrSkip()
        val abi = abi()
        val manager = ToolchainManager(validationRoot(), abi)
        if (!manager.isInstalled()) {
            val zip = File(context().cacheDir, "rusty-toolchain.zip")
            val t0 = System.currentTimeMillis()
            download(url, zip)
            val tDownload = System.currentTimeMillis() - t0
            record("download ms=$tDownload bytes=${zip.length()}")

            val t1 = System.currentTimeMillis()
            manager.installFromZip(zip, sha)
            record("install ms=${System.currentTimeMillis() - t1}")
            zip.delete()
        }
        val installed = manager.installedOrNull() ?: error("toolchain not installed")
        val stat = StatFs(context().filesDir.path)
        record("extracted bytes=${manager.installedSizeBytes()} prefix=${installed.prefix}")
        record("storage availableBytes=${stat.availableBytes} totalBytes=${stat.totalBytes}")
        return installed
    }

    private fun writeProject(dir: File, programSource: String) {
        dir.deleteRecursively()
        File(dir, "src").mkdirs()
        File(dir, "Cargo.toml").writeText(
            """
            [package]
            name = "ondevice"
            version = "0.1.0"
            edition = "2021"

            [lib]
            crate-type = ["cdylib"]
            path = "src/lib.rs"
            """.trimIndent() + "\n",
        )
        File(dir, "src/program.rs").writeText(programSource)
        File(dir, "src/lib.rs").writeText(
            """
            mod user {
                include!("program.rs");

                #[no_mangle]
                pub extern "C" fn rusty_abi_version() -> u32 { 1 }

                #[no_mangle]
                pub extern "C" fn rusty_entry() -> i32 { main(); 0 }
            }
            """.trimIndent() + "\n",
        )
    }

    private fun buildEnv(toolchain: ToolchainManager.Installed, abi: String): BuildEnvironment {
        val nativeDir = File(context().applicationInfo.nativeLibraryDir)
        return BuildEnvironment(
            toolchain = toolchain,
            nativeLibDir = nativeDir,
            clangTarget = "${triple(abi)}31",
            triple = triple(abi),
            targetDir = File(validationRoot(), "target/$abi"),
            cargoHome = File(validationRoot(), "cargo"),
        )
    }

    @Test
    fun compileLinkLoadExecuteOnDevice() = runBlocking {
        val toolchain = ensureToolchain()
        val abi = abi()
        val prefix = toolchain.prefix
        record("prefix ls: ${prefix.list()?.joinToString(",")}")
        record("sysroot ls: ${File(prefix, "sysroot").list()?.joinToString(",")}")
        record("sysroot/usr/lib ls: ${File(prefix, "sysroot/usr/lib").list()?.joinToString(",")}")
        record("sysroot/usr/lib/${triple(abi)} ls: ${File(prefix, "sysroot/usr/lib/${triple(abi)}").list()?.joinToString(",")}")
        record("lib/clang ls: ${File(prefix, "lib/clang").list()?.joinToString(",")}")
        record("bin/ld.lld exists=${File(prefix, "bin/ld.lld").isFile} bin/clang exists=${File(prefix, "bin/clang").isFile}")
        val project = File(validationRoot(), "projects/hello")

        writeProject(
            project,
            """
            fn main() {
                println!("Hello from on-device Rusty!");
                let a = 10;
                let b = 20;
                println!("Result: {}", a + b);
            }
            """.trimIndent() + "\n",
        )

        val t0 = System.currentTimeMillis()
        val result = Builder(buildEnv(toolchain, abi)).compile(project)
        val compileMs = System.currentTimeMillis() - t0
        record("compile ms=$compileMs success=${result.success} exit=${result.exitCode} so=${result.sharedLibrary?.name}")
        result.diagnostics.take(20).forEach { record("diag: ${it.render()}") }
        record("compiler output tail: ${result.output.takeLast(1500).replace("\n", " | ")}")

        val mem = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        record("peak/app memory PSS KB=${mem.totalPss}")
        record("runtime heap maxBytes=${Runtime.getRuntime().maxMemory()}")

        assertTrue("compile failed:\n${result.output.takeLast(2000)}", result.success)
        val so = result.sharedLibrary ?: error("no shared library produced")

        // Load and execute through the existing Rusty runtime host.
        val runtimeLib = File(context().applicationInfo.nativeLibraryDir, "librusty_runtime.so")
        val controller = ExecutionController(runtimeLib, so)
        controller.runSample()
        val state = withTimeout(30_000) {
            controller.state.first { it is ExecutionState.Finished || it is ExecutionState.Failed }
        }
        val output = controller.output.value
        record("run state=$state")
        record("run output: ${output.trim().replace("\n", " | ")}")

        assertTrue("expected success, got $state\n$output", state is ExecutionState.Finished && state.isSuccess)
        assertTrue("missing program output:\n$output", output.contains("Result: 30"))

        writeResults("e2e-success.txt")
    }

    @Test
    fun compileErrorProducesDiagnostic() = runBlocking {
        val toolchain = ensureToolchain()
        val project = File(validationRoot(), "projects/broken")
        writeProject(
            project,
            """
            fn main() {
                let x: i32 = "not a number";
                println!("{}", x);
            }
            """.trimIndent() + "\n",
        )

        val result = Builder(buildEnv(toolchain, abi())).compile(project)
        record("error-test success=${result.success} exit=${result.exitCode} diagnostics=${result.diagnostics.size}")
        result.diagnostics.forEach { record("diag: ${it.render()}") }

        assertFalse("expected a failed build", result.success)
        assertTrue("expected at least one compiler diagnostic", result.diagnostics.any { it.level == "error" })
        writeResults("e2e-error.txt")
    }

    @Test
    fun stopCompiledProgram() = runBlocking {
        val toolchain = ensureToolchain()
        val project = File(validationRoot(), "projects/spin")
        writeProject(
            project,
            """
            fn main() {
                println!("compiled program running");
                loop {
                    std::thread::sleep(std::time::Duration::from_millis(100));
                }
            }
            """.trimIndent() + "\n",
        )

        val result = Builder(buildEnv(toolchain, abi())).compile(project)
        record("stop-test compile success=${result.success}")
        assertTrue("spin compile failed:\n${result.output.takeLast(1500)}", result.success)

        val runtimeLib = File(context().applicationInfo.nativeLibraryDir, "librusty_runtime.so")
        val controller = ExecutionController(runtimeLib, result.sharedLibrary!!)
        controller.runSample()
        withTimeout(30_000) { controller.state.first { it == ExecutionState.Running } }
        controller.stop()
        val state = withTimeout(15_000) { controller.state.first { it is ExecutionState.Finished } }
        record("stop compiled program -> $state")
        assertTrue("expected Finished after Stop, got $state", state is ExecutionState.Finished)
        writeResults("e2e-stop.txt")
    }

    private companion object {
        const val TAG = "RustyE2E"
    }
}