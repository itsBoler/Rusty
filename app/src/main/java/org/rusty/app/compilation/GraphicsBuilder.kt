package org.rusty.app.compilation

import java.io.File

/**
 * Compiles a user graphics project with `rustc` directly, against the prebuilt dependency
 * rlibs shipped in the toolchain bundle (`sdk/prebuilt/<triple>/deps`).
 *
 * This deliberately bypasses cargo: cargo would execute each crate's `build.rs` (and
 * `dlopen` proc-macro dylibs), which Android forbids from app storage. With prebuilt
 * rlibs the only on-device work is compiling the user's own crate, which needs neither.
 */
class GraphicsBuilder(
    private val env: BuildEnvironment,
    private val runner: ProcessRunner = SystemProcessRunner,
) {
    fun compile(projectDir: File, crateName: String): BuildResult {
        val deps = File(env.toolchain.prefix, "sdk/prebuilt/${env.triple}/deps")
        if (!deps.isDirectory) {
            return failure("Prebuilt graphics dependencies are missing from the toolchain. Reinstall the toolchain bundle, then retry.")
        }
        val rusty = newestRlib(deps, "librusty-")
        val wrapper = newestRlib(deps, "librusty_wrapper-")
        if (rusty == null || wrapper == null) {
            return failure("Prebuilt Rusty/wgpu libraries are missing. Reinstall the toolchain bundle, then retry.")
        }
        val wgpu = newestRlib(deps, "libwgpu-")

        val libRs = File(projectDir, "src/lib.rs")
        if (!libRs.isFile) return failure("Missing src/lib.rs in the project.")

        val outDir = File(env.targetDir, "${env.triple}/debug").apply { mkdirs() }
        val outSo = File(outDir, "lib$crateName.so")

        val argv = buildList {
            add(File(env.nativeLibDir, "librusty_rustc.so").absolutePath)
            addAll(listOf("--edition", "2021", "--crate-type", "cdylib", "--crate-name", crateName))
            addAll(listOf("--target", env.triple, libRs.absolutePath))
            addAll(listOf("-L", "dependency=${deps.absolutePath}"))
            addAll(listOf("--extern", "rusty=${rusty.absolutePath}"))
            addAll(listOf("--extern", "rusty_wrapper=${wrapper.absolutePath}"))
            if (wgpu != null) addAll(listOf("--extern", "wgpu=${wgpu.absolutePath}"))
            addAll(listOf("-C", "linker=${File(env.nativeLibDir, "librusty_linker.so").absolutePath}"))
            addAll(listOf("-o", outSo.absolutePath))
        }
        val result = runner.run(argv, CargoCommand.environment(env), projectDir)
        val output = buildString {
            append(result.stdout)
            if (result.stderr.isNotEmpty()) {
                if (isNotEmpty()) append('\n')
                append(result.stderr)
            }
        }
        val success = result.exitCode == 0 && outSo.isFile
        return BuildResult(success, outSo.takeIf { it.isFile }, emptyList(), output, result.exitCode)
    }

    private fun newestRlib(dir: File, prefix: String): File? =
        dir.listFiles { f -> f.isFile && f.name.startsWith(prefix) && f.name.endsWith(".rlib") }
            ?.maxByOrNull { it.lastModified() }

    private fun failure(message: String) = BuildResult(false, null, emptyList(), message, null)
}
