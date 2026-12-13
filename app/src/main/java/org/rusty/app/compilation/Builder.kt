package org.rusty.app.compilation

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.rusty.app.toolchain.ToolchainManager

/** Everything needed to invoke cargo for one target ABI. */
data class BuildEnvironment(
    val toolchain: ToolchainManager.Installed,
    val nativeLibDir: File,
    /** clang target incl. API level, e.g. `aarch64-linux-android31`. */
    val clangTarget: String,
    /** Rust target triple, e.g. `aarch64-linux-android`. */
    val triple: String,
    val targetDir: File,
    val cargoHome: File,
)

/** Result of a compile attempt. */
data class BuildResult(
    val success: Boolean,
    val sharedLibrary: File?,
    val diagnostics: List<Diagnostic>,
    val output: String,
    val exitCode: Int?,
)

/** Result of running an external process. */
data class ProcessResult(val exitCode: Int, val stdout: String, val stderr: String)

/** Runs an external process; injectable for tests. */
fun interface ProcessRunner {
    fun run(argv: List<String>, env: Map<String, String>, workingDir: File): ProcessResult
}

/** Builds the exact `cargo` invocation and environment used on-device. */
object CargoCommand {
    /** `cargo` runs via the system linker because it lives in `filesDir`. */
    fun argv(env: BuildEnvironment): List<String> = listOf(
        "/system/bin/linker64",
        File(env.toolchain.prefix, "bin/cargo").absolutePath,
        "build",
        "--message-format=json",
        "--target",
        env.triple,
    ) + jobArgs()

    /** Fetch dependencies only, so the build log can separate fetch from compile time. */
    fun fetchArgv(env: BuildEnvironment): List<String> = listOf(
        "/system/bin/linker64",
        File(env.toolchain.prefix, "bin/cargo").absolutePath,
        "fetch",
        "--target",
        env.triple,
    ) + jobArgs()

    private fun jobArgs(): List<String> =
        if (BuildOptions.jobs > 0) listOf("-j", BuildOptions.jobs.toString()) else emptyList()

    fun targetLinkerVar(triple: String): String =
        "CARGO_TARGET_${triple.uppercase().replace('-', '_')}_LINKER"

    fun environment(env: BuildEnvironment): Map<String, String> {
        val clangRes = File(env.toolchain.prefix, "lib/clang")
            .listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }
        // The toolchain ships a CA bundle (Termux ca-certificates); tell cargo/openssl
        // to trust it so crates.io downloads verify (Android has no system CA for this).
        val caBundle = File(env.toolchain.prefix, "etc/tls/cert.pem")
        return buildMap {
            putAll(
                mapOf(
                    // Read by the nativeLibraryDir wrapper launchers.
                    "RUSTY_TOOLCHAIN_PREFIX" to env.toolchain.prefix.absolutePath,
                    "RUSTY_CLANG_TARGET" to env.clangTarget,
                    "RUSTY_TARGET_TRIPLE" to env.triple,
                    "RUSTY_NDK_SYSROOT" to env.toolchain.ndkSysroot.absolutePath,
                    "RUSTY_LLD_PATH" to File(env.nativeLibDir, "librusty_lld.so").absolutePath,
                    "RUSTY_CLANG_RESOURCE_DIR" to (clangRes?.absolutePath ?: ""),
                    // Cargo -> rustc and rustc -> linker both go through our wrappers.
                    "RUSTC" to File(env.nativeLibDir, "librusty_rustc.so").absolutePath,
                    targetLinkerVar(env.triple) to File(env.nativeLibDir, "librusty_linker.so").absolutePath,
                    "LD_LIBRARY_PATH" to File(env.toolchain.prefix, "lib").absolutePath,
                    "CARGO_HOME" to env.cargoHome.absolutePath,
                    "CARGO_TARGET_DIR" to env.targetDir.absolutePath,
                ),
            )
            if (caBundle.isFile) {
                put("SSL_CERT_FILE", caBundle.absolutePath)
                put("CARGO_HTTP_CAINFO", caBundle.absolutePath)
                put("GIT_SSL_CAINFO", caBundle.absolutePath)
            }
        }
    }
}

/** Compiles a Cargo project on-device and returns diagnostics and the produced `.so`. */
class Builder(
    private val env: BuildEnvironment,
    private val runner: ProcessRunner = SystemProcessRunner,
) {
    fun compile(
        crateDir: File,
        crateName: String? = null,
        onCompiling: ((Int) -> Unit)? = null,
    ): BuildResult {
        val hasLock = File(crateDir, "Cargo.lock").isFile

        // 1. Prefer an offline build when a lockfile exists and the crates are already
        //    in the registry cache. No network is touched.
        if (hasLock) {
            val offlineStart = System.currentTimeMillis()
            val offline = runner.run(
                CargoCommand.argv(env) + "--offline",
                CargoCommand.environment(env),
                crateDir,
            )
            val offlineMs = System.currentTimeMillis() - offlineStart
            val offlineDiags = DiagnosticParser.parseAll(offline.stdout)
            val offlineSo = findProducedLibrary(crateName)
            val offlineFailed = offline.exitCode != 0 ||
                offline.stdout.lineSequence().any { DiagnosticParser.isBuildFailure(it) }
            if (!offlineFailed && offlineSo != null) {
                return BuildResult(
                    success = true,
                    sharedLibrary = offlineSo,
                    diagnostics = offlineDiags,
                    output = phaseLine("offline compile ${offlineMs} ms", offline.stdout),
                    exitCode = offline.exitCode,
                )
            }
            // A rustc compile error is real: report it and do NOT fall back to a network
            // build (that would just rebuild the same error online).
            if (offlineDiags.isNotEmpty()) {
                return BuildResult(
                    success = false,
                    sharedLibrary = offlineSo,
                    diagnostics = offlineDiags,
                    output = phaseLine("offline compile ${offlineMs} ms (compile error)", offline.stdout),
                    exitCode = offline.exitCode,
                )
            }
            // Otherwise the offline attempt failed for a resolution/download reason (a crate
            // is missing from the cache) — fall through to a network build.
        }

        // 2. Online build (needs the network).
        val fetchStart = System.currentTimeMillis()
        runner.run(CargoCommand.fetchArgv(env), CargoCommand.environment(env), crateDir)
        val fetchMs = System.currentTimeMillis() - fetchStart

        val buildStart = System.currentTimeMillis()
        val result = if (onCompiling != null) {
            var count = 0
            SystemProcessRunner.runStreaming(
                CargoCommand.argv(env),
                CargoCommand.environment(env),
                crateDir,
            ) { line ->
                if (line.contains("Compiling ")) {
                    count++
                    onCompiling(count)
                }
            }
        } else {
            runner.run(CargoCommand.argv(env), CargoCommand.environment(env), crateDir)
        }
        val buildMs = System.currentTimeMillis() - buildStart

        val diagnostics = DiagnosticParser.parseAll(result.stdout)
        val buildFailed = result.exitCode != 0 ||
            result.stdout.lineSequence().any { DiagnosticParser.isBuildFailure(it) }
        val so = findProducedLibrary(crateName)
        val note = if (hasLock) " (offline needs network)" else " (first build downloads crates)"
        return BuildResult(
            success = !buildFailed && so != null,
            sharedLibrary = so,
            diagnostics = diagnostics,
            output = phaseLine("fetch ${fetchMs} ms, compile ${buildMs} ms$note", result.stdout, result.stderr),
            exitCode = result.exitCode,
        )
    }

    /** `phase timing: …` line (kept at the top of the log) followed by the raw output. */
    private fun phaseLine(desc: String, stdout: String, stderr: String = ""): String {
        val compiled = stdout.lineSequence().count {
            it.contains("\"reason\":\"compiler-artifact\"") && it.contains("\"fresh\":false")
        }
        val fresh = stdout.lineSequence().count {
            it.contains("\"reason\":\"compiler-artifact\"") && it.contains("\"fresh\":true")
        }
        return buildString {
            append("phase timing: $desc (crates compiled=$compiled, fresh=$fresh)\n\n")
            append(stdout)
            if (stderr.isNotEmpty()) {
                if (isNotEmpty()) append('\n')
                append(stderr)
            }
        }
    }

    /**
     * The produced `cdylib`. With a shared target dir, several projects' libraries
     * coexist, so match the expected crate name when known (falling back to the newest).
     */
    private fun findProducedLibrary(crateName: String?): File? {
        val libDir = File(env.targetDir, "${env.triple}/debug")
        val libs = libDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("lib") && it.name.endsWith(".so") }
            ?: return null
        if (crateName != null) {
            libs.firstOrNull { it.name == "lib$crateName.so" }?.let { return it }
        }
        return libs.maxByOrNull { it.lastModified() }
    }
}

/** Production [ProcessRunner] using [ProcessBuilder]. */
object SystemProcessRunner : ProcessRunner {
    override fun run(argv: List<String>, env: Map<String, String>, workingDir: File): ProcessResult {
        val pb = ProcessBuilder(argv).directory(workingDir).redirectErrorStream(false)
        pb.environment().putAll(env)
        val process = pb.start()

        val pool = Executors.newFixedThreadPool(2)
        val stdoutFuture = pool.submit<String> { process.inputStream.reader().readText() }
        val stderrFuture = pool.submit<String> { process.errorStream.reader().readText() }
        val exit = process.waitFor()
        val stdout = stdoutFuture.get(60, TimeUnit.SECONDS)
        val stderr = stderrFuture.get(60, TimeUnit.SECONDS)
        pool.shutdown()
        return ProcessResult(exit, stdout, stderr)
    }

    /** Like [run], but streams each stderr line (cargo's "Compiling X" progress) to [onStderrLine]. */
    fun runStreaming(
        argv: List<String>,
        env: Map<String, String>,
        workingDir: File,
        onStderrLine: (String) -> Unit,
    ): ProcessResult {
        val pb = ProcessBuilder(argv).directory(workingDir).redirectErrorStream(false)
        pb.environment().putAll(env)
        val process = pb.start()

        val stdout = StringBuilder()
        val stderr = StringBuilder()
        val outThread = Thread {
            process.inputStream.bufferedReader().forEachLine { stdout.append(it).append('\n') }
        }
        val errThread = Thread {
            process.errorStream.bufferedReader().forEachLine {
                stderr.append(it).append('\n')
                onStderrLine(it)
            }
        }
        outThread.start()
        errThread.start()
        val exit = process.waitFor()
        outThread.join()
        errThread.join()
        return ProcessResult(exit, stdout.toString(), stderr.toString())
    }
}