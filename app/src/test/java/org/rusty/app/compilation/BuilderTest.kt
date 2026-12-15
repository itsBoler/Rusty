package org.rusty.app.compilation

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.rusty.app.toolchain.ToolchainManager

class BuilderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun env(): BuildEnvironment {
        val prefix = File(tmp.root, "toolchain")
        File(prefix, "bin").mkdirs()
        File(prefix, "bin/rustc").writeText("x")
        File(prefix, "lib").mkdirs()
        val native = File(tmp.root, "native").apply { mkdirs() }
        return BuildEnvironment(
            toolchain = ToolchainManager.Installed(prefix, "x86_64", "1.100.1"),
            nativeLibDir = native,
            clangTarget = "x86_64-linux-android31",
            triple = "x86_64-linux-android",
            targetDir = File(tmp.root, "target"),
            cargoHome = File(tmp.root, "cargo"),
        )
    }

    @Test
    fun environmentWiresWrappersAndLinker() {
        val e = env()
        val vars = CargoCommand.environment(e)
        assertTrue(vars["RUSTC"]!!.endsWith("librusty_rustc.so"))
        assertTrue(vars["CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER"]!!.endsWith("librusty_linker.so"))
        assertTrue(vars["RUSTY_LLD_PATH"]!!.endsWith("librusty_lld.so"))
        assertEquals(e.toolchain.prefix.absolutePath, vars["RUSTY_TOOLCHAIN_PREFIX"])
        assertTrue(vars["LD_LIBRARY_PATH"]!!.endsWith("/lib"))
    }

    @Test
    fun argvRunsCargoThroughSystemLinker() {
        val argv = CargoCommand.argv(env())
        assertEquals("/system/bin/linker64", argv[0])
        assertTrue(argv[1].endsWith("/bin/cargo"))
        assertTrue(argv.contains("--message-format=json"))
        assertEquals("x86_64-linux-android", argv[argv.indexOf("--target") + 1])
    }

    @Test
    fun successfulBuildFindsSharedLibrary() {
        val e = env()
        val libDir = File(e.targetDir, "x86_64-linux-android/debug").apply { mkdirs() }
        File(libDir, "libhello.so").writeText("ELF")

        val runner = ProcessRunner { _, _, _ ->
            ProcessResult(0, """{"reason":"build-finished","success":true}""", "")
        }
        val result = Builder(e, runner).compile(tmp.root)

        assertTrue(result.success)
        assertNotNull(result.sharedLibrary)
        assertEquals("libhello.so", result.sharedLibrary!!.name)
    }

    @Test
    fun failedBuildSurfacesDiagnosticAndNoLibrary() {
        val e = env()
        val stdout = listOf(
            """{"reason":"compiler-message","message":{"level":"error","message":"mismatched types","code":{"code":"E0308"},"spans":[{"file_name":"src/main.rs","line_start":4,"column_start":9,"is_primary":true}]}}""",
            """{"reason":"build-finished","success":false}""",
        ).joinToString("\n")
        val runner = ProcessRunner { _, _, _ -> ProcessResult(101, stdout, "error: could not compile") }

        val result = Builder(e, runner).compile(tmp.root)

        assertFalse(result.success)
        assertEquals(1, result.diagnostics.size)
        assertEquals("E0308", result.diagnostics[0].code)
        assertEquals(4, result.diagnostics[0].line)
    }

    @Test
    fun offlineCompileErrorDoesNotFallBackOnline() {
        val e = env()
        File(tmp.root, "Cargo.lock").writeText("# lock\n")
        var calls = 0
        val json = """{"reason":"compiler-message","message":{"level":"error","message":"mismatched types","code":{"code":"E0308"},"spans":[{"file_name":"src/main.rs","line_start":2,"column_start":3,"is_primary":true}]}}"""
        val runner = ProcessRunner { _, _, _ ->
            calls++
            ProcessResult(101, json, "error: could not compile")
        }

        val result = Builder(e, runner).compile(tmp.root)

        assertFalse(result.success)
        assertEquals(1, calls) // only the offline attempt; a compile error must not refetch
        assertEquals("E0308", result.diagnostics[0].code)
    }

    @Test
    fun environmentUsesBundledCaForCargoHttps() {
        val e = env()
        val cert = File(e.toolchain.prefix, "etc/tls/cert.pem")
        cert.parentFile?.mkdirs()
        cert.writeText("ca\n")

        val vars = CargoCommand.environment(e)

        assertEquals(cert.absolutePath, vars["SSL_CERT_FILE"])
        assertEquals(cert.absolutePath, vars["CARGO_HTTP_CAINFO"])
    }

    @Test
    fun environmentOmitsCaWhenAbsent() {
        val vars = CargoCommand.environment(env())
        assertFalse(vars.containsKey("SSL_CERT_FILE"))
    }

    @Test
    fun countsCompiledAndFreshArtifactsAcrossInvocations() {
        val e = env()
        val libDir = File(e.targetDir, "x86_64-linux-android/debug").apply { mkdirs() }
        File(libDir, "libhello.so").writeText("ELF")
        val stdout = listOf(
            """{"reason":"compiler-artifact","target":{"name":"wgpu"},"fresh":false}""",
            """{"reason":"compiler-artifact","target":{"name":"pollster"},"fresh":true}""",
            """{"reason":"compiler-artifact","target":{"name":"hello"},"fresh":false}""",
            """{"reason":"build-finished","success":true}""",
        ).joinToString("\n")
        val runner = ProcessRunner { _, _, _ -> ProcessResult(0, stdout, "") }

        val result = Builder(e, runner).compile(tmp.root)

        assertTrue(result.success)
        assertEquals(2, result.compiled)
        assertEquals(1, result.fresh)
        assertEquals(listOf("wgpu", "hello"), result.compiledCrates)
    }

    @Test
    fun captureFingerprintEnablesCargoLog() {
        val e = env().copy(captureFingerprint = true)
        assertTrue(CargoCommand.environment(e)["CARGO_LOG"]!!.contains("fingerprint"))
    }
}