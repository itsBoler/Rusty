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

    /** A fake runner that emits the given lines and returns [exit]. */
    private fun fakeRunner(
        exit: Int = 0,
        stdout: List<String> = emptyList(),
        stderr: List<String> = emptyList(),
        onCall: () -> Unit = {},
    ): ProcessRunner = ProcessRunner { _, _, _, sink ->
        onCall()
        stdout.forEach(sink::stdout)
        stderr.forEach(sink::stderr)
        exit
    }

    private fun writeProducedLibrary(e: BuildEnvironment, name: String = "libhello.so") {
        val libDir = File(e.targetDir, "x86_64-linux-android/debug").apply { mkdirs() }
        File(libDir, name).writeText("ELF")
    }

    @Test
    fun environmentWiresWrappersAndLinker() {
        val vars = CargoCommand.environment(env())
        assertTrue(vars["RUSTC"]!!.endsWith("librusty_rustc.so"))
        assertTrue(vars["CARGO"]!!.endsWith("/cargo"))
        assertTrue(vars["CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER"]!!.endsWith("librusty_linker.so"))
        assertTrue(vars["RUSTY_LLD_PATH"]!!.endsWith("librusty_lld.so"))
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
    fun argvSupportsLibOnlyAndReleaseOverride() {
        val argv = CargoCommand.argv(env(), libOnly = true, release = true)
        assertTrue(argv.contains("--lib"))
        assertTrue(argv.contains("--release"))
        val normal = CargoCommand.argv(env(), libOnly = false, release = false)
        assertFalse(normal.contains("--lib"))
        assertFalse(normal.contains("--release"))
    }

    @Test
    fun libOnlyReleaseBuildFindsReleaseLibrary() {
        val e = env()
        val libDir = File(e.targetDir, "x86_64-linux-android/release").apply { mkdirs() }
        File(libDir, "libapp.so").writeText("ELF")
        var calledArgs: List<String>? = null
        val runner = ProcessRunner { argv, _, _, sink ->
            calledArgs = argv
            sink.stdout("""{"reason":"build-finished","success":true}""")
            0
        }
        val result = Builder(e, runner).compile(
            tmp.root,
            crateName = "app",
            libOnly = true,
            release = true,
        )
        assertTrue(result.success)
        assertTrue(calledArgs!!.contains("--lib"))
        assertTrue(calledArgs!!.contains("--release"))
        assertEquals("libapp.so", result.sharedLibrary!!.name)
    }

    @Test
    fun usesArtifactFilenameFromCargoJsonOutput() {
        val e = env()
        val crateDir = tmp.newFolder("json-crate")
        File(crateDir, "Cargo.lock").writeText("# lock\n")
        val reported = File(tmp.root, "reported/libfromjson.so").apply {
            parentFile?.mkdirs()
            writeText("ELF")
        }
        val staleDir = File(e.targetDir, "x86_64-linux-android/debug").apply { mkdirs() }
        File(staleDir, "libother.so").writeText("ELF")
        var calledArgs: List<String>? = null
        val runner = ProcessRunner { argv, _, _, sink ->
            calledArgs = argv
            sink.stdout(
                """{"reason":"compiler-artifact","target":{"name":"app","kind":["cdylib"]},"filenames":["${reported.absolutePath}"],"fresh":false}""",
            )
            sink.stdout("""{"reason":"build-finished","success":true}""")
            0
        }

        val result = Builder(e, runner).compile(crateDir, crateName = "app", libOnly = true)

        assertTrue(result.success)
        assertTrue(calledArgs!!.contains("--lib"))
        assertEquals(
            "x86_64-linux-android",
            calledArgs!![calledArgs!!.indexOf("--target") + 1],
        )
        assertEquals("the JSON artifact filename must win over directory scanning", "libfromjson.so", result.sharedLibrary!!.name)
    }

    @Test
    fun successfulBuildFindsSharedLibrary() {
        val e = env()
        writeProducedLibrary(e)
        val runner = fakeRunner(stdout = listOf("""{"reason":"build-finished","success":true}"""))

        val result = Builder(e, runner).compile(tmp.root)

        assertTrue(result.success)
        assertNotNull(result.sharedLibrary)
        assertEquals("libhello.so", result.sharedLibrary!!.name)
    }

    @Test
    fun failedBuildSurfacesDiagnosticAndNoLibrary() {
        val e = env()
        val err =
            """{"reason":"compiler-message","message":{"level":"error","message":"mismatched types","code":{"code":"E0308"},"spans":[{"file_name":"src/main.rs","line_start":4,"column_start":9,"is_primary":true}]}}"""
        val runner = fakeRunner(
            exit = 101,
            stdout = listOf(err, """{"reason":"build-finished","success":false}"""),
            stderr = listOf("error: could not compile"),
        )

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
        val runner = fakeRunner(exit = 101, stdout = listOf(json)) { calls++ }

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
        assertFalse(CargoCommand.environment(env()).containsKey("SSL_CERT_FILE"))
    }

    @Test
    fun countsCompiledAndFreshArtifactsAcrossInvocations() {
        val e = env()
        writeProducedLibrary(e)
        val stdout = listOf(
            """{"reason":"compiler-artifact","target":{"name":"wgpu"},"fresh":false}""",
            """{"reason":"compiler-artifact","target":{"name":"pollster"},"fresh":true}""",
            """{"reason":"compiler-artifact","target":{"name":"hello"},"fresh":false}""",
            """{"reason":"build-finished","success":true}""",
        )
        val runner = fakeRunner(stdout = stdout)

        val result = Builder(e, runner).compile(tmp.root)

        assertTrue(result.success)
        assertEquals(2, result.compiled)
        assertEquals(1, result.fresh)
        assertEquals(listOf("wgpu", "hello"), result.compiledCrates)
    }

    @Test
    fun outputContainsHumanCargoLinesOnlyAndKeepsPhaseTimingSeparate() {
        val e = env()
        writeProducedLibrary(e)
        val rendered = "warning: unused variable: `x`\\n --> src/main.rs:2:9\\n"
        val stdout = listOf(
            """{"reason":"compiler-artifact","target":{"name":"hello"},"fresh":false}""",
            """{"reason":"build-finished","success":true}""",
            """{"reason":"compiler-message","message":{"level":"warning","message":"unused variable: `x`","rendered":"$rendered"}}""",
            "plain cargo stdout",
        )
        val stderr = listOf("   Compiling hello v0.1.0")
        val runner = fakeRunner(stdout = stdout, stderr = stderr)
        val seen = mutableListOf<Pair<String, String>>()

        val result = Builder(e, runner).compile(tmp.root, onLine = { stream, line -> seen += stream to line })

        assertTrue(result.success)
        assertTrue(result.output.contains("warning: unused variable: `x`"))
        assertTrue(result.output.contains("plain cargo stdout"))
        assertTrue(result.output.contains("Compiling hello v0.1.0"))
        assertFalse("raw cargo JSON must not reach the visible log: ${result.output}", result.output.contains("\"reason\""))
        assertFalse(result.output.contains("compiler-artifact"))
        assertFalse(result.output.contains("build-finished"))
        assertFalse("phase timing must not be mixed into the log", result.output.contains("phase timing"))
        assertTrue(result.phaseTiming.startsWith("phase timing:"))
        assertTrue(result.phaseTiming.contains("compiled=1"))
        assertEquals(1, result.compiled)
        assertEquals(1, result.diagnostics.size)
        assertEquals("warning", result.diagnostics[0].level)

        assertTrue("onLine must receive cleaned lines, got $seen", seen.any { it.second.contains("Compiling hello") })
        assertTrue("onLine must receive rendered compiler message", seen.any { it.second.contains("unused variable") })
        assertTrue("onLine must pass non-JSON through", seen.any { it.second.contains("plain cargo stdout") })
        assertTrue("onLine must not receive raw JSON: $seen", seen.none { it.second.contains("\"reason\"") })
    }

    @Test
    fun releaseProfileAddsFlagAndFindsReleaseLibrary() {
        val e = env()
        val libDir = File(e.targetDir, "x86_64-linux-android/release").apply { mkdirs() }
        File(libDir, "libhello.so").writeText("ELF")
        var sawRelease = false
        val runner = ProcessRunner { argv, _, _, sink ->
            if (argv.contains("build")) {
                sawRelease = argv.contains("--release")
                sink.stdout("""{"reason":"build-finished","success":true}""")
            }
            0
        }
        val previous = BuildOptions.releaseBuild
        BuildOptions.releaseBuild = true
        try {
            val result = Builder(e, runner).compile(tmp.root)
            assertTrue(result.success)
            assertTrue("cargo build must receive --release", sawRelease)
            assertTrue(result.sharedLibrary!!.path.endsWith("release/libhello.so"))
        } finally {
            BuildOptions.releaseBuild = previous
        }
    }

    @Test
    fun captureFingerprintEnablesCargoLog() {
        val e = env().copy(captureFingerprint = true)
        assertTrue(CargoCommand.environment(e)["CARGO_LOG"]!!.contains("fingerprint"))
    }

    @Test
    fun crateNamesAreNormalizedForCounting() {
        val counter = ArtifactCounter()
        counter.addStderrLine("   Compiling cfg-if v1.0.0")
        counter.addStdoutLine("""{"reason":"compiler-artifact","target":{"name":"cfg_if"},"fresh":false}""")
        counter.addStdoutLine("""{"reason":"compiler-artifact","target":{"name":"build-script-build"},"fresh":false}""")
        counter.addStdoutLine("""{"reason":"compiler-artifact","target":{"name":"unicode_ident"},"fresh":true}""")

        // hyphen/underscore dedupe + build-script dropped -> one compiled unique crate.
        assertEquals(1, counter.compiledCount())
        assertEquals(listOf("cfg_if"), counter.compiledCrates())
        assertEquals(1, counter.freshCount())
    }

    @Test
    fun recompiledCratesCarryTheirVersions() {
        val counter = ArtifactCounter()
        counter.addStderrLine("   Compiling autocfg v1.1.0")
        counter.addStdoutLine(
            """{"reason":"compiler-artifact","package_id":"registry+https://github.com/rust-lang/crates.io-index#num-traits@0.2.19","target":{"name":"num_traits"},"fresh":false}""",
        )
        assertEquals(listOf("autocfg@1.1.0", "num_traits@0.2.19"), counter.compiledCrateIds())
    }

    /**
     * A build that logs ~200 MB of stderr (as cargo's fingerprint trace can) must not grow
     * memory without bound, and trace lines must never reach the build log.
     */
    @Test
    fun hugeStderrIsBoundedAndTraceIsDropped() {
        val e = env()
        writeProducedLibrary(e)
        val logLine = "x".repeat(4096)
        val traceLine = "1234 TRACE cargo::core::compiler::fingerprint: dirty: " + "y".repeat(200)
        val runner = ProcessRunner { argv, _, _, sink ->
            if (!argv.contains("build")) return@ProcessRunner 0
            repeat(50_000) { sink.stderr(logLine) } // ~200 MB
            repeat(1_000) { sink.stderr(traceLine) } // must be filtered, not retained
            sink.stdout("""{"reason":"build-finished","success":true}""")
            0
        }

        val result = Builder(e, runner).compile(tmp.root)

        assertTrue(result.success)
        // stdout + stderr are each capped (trim happens at 1.5x), plus the short header.
        assertTrue(
            "output must stay bounded, was ${result.output.length}",
            result.output.length < 4 * MAX_LOG_BYTES,
        )
        assertFalse("fingerprint trace must not be retained", result.output.contains("fingerprint"))
        assertTrue("dirty reasons are still captured", result.fingerprintDirty.isNotEmpty())
        assertTrue(result.fingerprintDirty.size <= MAX_DIRTY_REASONS)
    }
}