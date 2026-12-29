package org.rusty.app.projects

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.rusty.app.compilation.BuildEnvironment
import org.rusty.app.compilation.ProcessRunner
import org.rusty.app.toolchain.ToolchainManager

class ProjectBuilderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun installed(): ToolchainManager.Installed {
        val prefix = File(tmp.root, "tc")
        for (crate in listOf("rusty-abi", "rusty-wrapper", "rusty")) {
            File(prefix, "sdk/$crate/src").mkdirs()
            File(prefix, "sdk/$crate/Cargo.toml").writeText("[package]\nname = \"$crate\"\n")
            File(prefix, "sdk/$crate/src/lib.rs").writeText("// $crate\n")
        }
        return ToolchainManager.Installed(prefix, "x86_64", "1.100.1")
    }

    private fun standardEnv(): BuildEnvironment {
        val toolchain = installed()
        val native = File(tmp.root, "native").apply { mkdirs() }
        return BuildEnvironment(
            toolchain = toolchain,
            nativeLibDir = native,
            clangTarget = "x86_64-linux-android31",
            triple = "x86_64-linux-android",
            targetDir = File(tmp.root, "target"),
            cargoHome = File(tmp.root, "cargo"),
        )
    }

    private fun standardProject(
        name: String,
        manifest: String,
        lib: String,
        lock: String? = "version = 4\n",
    ): ProjectManager.Project {
        val dir = File(tmp.root, name).apply { mkdirs() }
        File(dir, "src").mkdirs()
        File(dir, "Cargo.toml").writeText(manifest)
        File(dir, "src/main.rs").writeText("fn main() {}\n")
        File(dir, "src/lib.rs").writeText(lib)
        if (lock != null) File(dir, "Cargo.lock").writeText(lock)
        return ProjectManager.Project(name, dir)
    }

    private fun snapshot(dir: File): Map<String, String> =
        dir.walkTopDown()
            .filter { it.isFile }
            .associate { it.relativeTo(dir).path to it.readText() }

    @Test
    fun sameNamedStandardProjectsGetDistinctTargetDirectories() {
        val filesDir = tmp.newFolder("target-files")
        val manifest = "[package]\nname = \"app\"\n[dependencies]\nwinit = \"0.30\"\n"
        val p1 = standardProject("first_app", manifest, "pub extern \"C\" fn android_main() {}\n")
        val p2 = standardProject("second_app", manifest, "pub extern \"C\" fn android_main() {}\n")
        val d1 = ProjectBuilder.targetDirFor(filesDir, p1)
        val d2 = ProjectBuilder.targetDirFor(filesDir, p2)
        assertNotEquals("two standard projects named app must not share target dir", d1, d2)
        assertEquals("target dir must be stable for the same path", d1, ProjectBuilder.targetDirFor(filesDir, p1))
        assertNotEquals(ProjectBuilder.targetDir(filesDir), d1)
        assertNotEquals(ProjectBuilder.targetDir(filesDir), d2)
    }

    @Test
    fun sdkProjectsWithCollidingImportedPackageNamesGetPrivateTargets() {
        val filesDir = tmp.newFolder("sdk-target-files")
        val imported = standardProject(
            "imported_one",
            "[package]\nname = \"app\"\n[lib]\ncrate-type = [\"cdylib\"]\n",
            "pub extern \"C\" fn rusty_entry() -> i32 { 0 }\n",
        )
        val imported2 = standardProject(
            "imported_two",
            "[package]\nname = \"app\"\n[lib]\ncrate-type = [\"cdylib\"]\n",
            "pub extern \"C\" fn rusty_entry() -> i32 { 0 }\n",
        )
        val d1 = ProjectBuilder.targetDirFor(filesDir, imported)
        val d2 = ProjectBuilder.targetDirFor(filesDir, imported2)
        assertNotEquals("same internal crate name must not share a target dir", d1, d2)
        assertNotEquals(ProjectBuilder.targetDir(filesDir), d1)

        val created = standardProject(
            "unique_created",
            "[package]\nname = \"unique_created\"\n[lib]\ncrate-type = [\"cdylib\"]\n",
            "pub extern \"C\" fn rusty_entry() -> i32 { 0 }\n",
        )
        assertEquals(
            "created SDK projects whose package matches their unique folder keep the shared cache",
            ProjectBuilder.targetDir(filesDir),
            ProjectBuilder.targetDirFor(filesDir, created),
        )
    }

    @Test
    fun standardBuildUsesLibOnlyJsonArtifactAndLeavesProjectFilesUnchanged() {
        val manifest = "[package]\nname = \"app\"\n\n[lib]\ncrate-type = [\"cdylib\", \"rlib\"]\n\n" +
            "[dependencies]\nwinit = \"0.30\"\n"
        val lib = "pub fn run() {}\n#[no_mangle]\npub extern \"C\" fn android_main() {}\n"
        val project = standardProject("app", manifest, lib)
        val before = snapshot(project.dir)
        val env = standardEnv()
        val artifact = File(env.targetDir, "x86_64-linux-android/debug/libapp.so").apply {
            parentFile?.mkdirs()
            writeText("ELF")
        }
        var seenArgv: List<String>? = null
        val runner = ProcessRunner { argv, _, _, sink ->
            seenArgv = argv
            sink.stdout(
                """{"reason":"compiler-artifact","target":{"name":"app","kind":["cdylib"]},"filenames":["${artifact.absolutePath}"],"fresh":false}""",
            )
            sink.stdout("""{"reason":"build-finished","success":true}""")
            0
        }

        val result = ProjectBuilder.buildStandard(project, env, runner)

        assertTrue(result.success)
        assertEquals("libapp.so", result.sharedLibrary!!.name)
        assertTrue(seenArgv!!.contains("--lib"))
        assertEquals("x86_64-linux-android", seenArgv!![seenArgv!!.indexOf("--target") + 1])
        assertEquals("Rusty must not rewrite standard project files", before, snapshot(project.dir))
    }

    @Test
    fun standardBuildNamesMissingCdylibAndAndroidMain() {
        val bothMissing = standardProject(
            "missing-both",
            "[package]\nname = \"missing_both\"\n[dependencies]\nwinit = \"0.30\"\n",
            "pub fn other() {}\n",
        )
        val result = ProjectBuilder.buildStandard(
            bothMissing,
            standardEnv(),
            ProcessRunner { _, _, _, _ -> error("cargo must not run for an invalid standard project") },
        )
        assertFalse(result.success)
        assertTrue(result.diagnostics.any { it.message.contains("cdylib") })
        assertTrue(result.diagnostics.any { it.message.contains("android_main") })

        val onlyMissingMain = standardProject(
            "missing-main",
            "[package]\nname = \"missing_main\"\n[lib]\ncrate-type = [\"cdylib\"]\n" +
                "[dependencies]\nwinit = \"0.30\"\n",
            "pub fn other() {}\n",
        )
        val noMain = ProjectBuilder.buildStandard(
            onlyMissingMain,
            standardEnv(),
            ProcessRunner { _, _, _, _ -> error("cargo must not run for missing android_main") },
        )
        assertFalse(noMain.success)
        assertTrue(noMain.diagnostics.any { it.message.contains("android_main") })
        assertFalse(noMain.diagnostics.any { it.message.contains("cdylib") })
    }

    @Test
    fun sdkFingerprintIsStableForUnchangedSources() {
        val toolchain = installed()
        assertEquals(
            ProjectBuilder.sdkFingerprint(toolchain),
            ProjectBuilder.sdkFingerprint(toolchain),
        )
    }

    @Test
    fun sdkFingerprintChangesWhenSdkSourceChanges() {
        val toolchain = installed()
        val before = ProjectBuilder.sdkFingerprint(toolchain)
        File(toolchain.prefix, "sdk/rusty/src/lib.rs").appendText("\npub fn guarded() {}\n")
        val after = ProjectBuilder.sdkFingerprint(toolchain)
        assertNotEquals("an SDK source change must change the cache key input", before, after)
    }

    @Test
    fun sdkFingerprintChangesWhenManifestChanges() {
        val toolchain = installed()
        val before = ProjectBuilder.sdkFingerprint(toolchain)
        File(toolchain.prefix, "sdk/rusty/Cargo.toml").appendText("\n[features]\nwgpu = []\n")
        assertNotEquals(before, ProjectBuilder.sdkFingerprint(toolchain))
    }

    private fun lock(rootName: String, wgpuVersion: String): String = """
        version = 4

        [[package]]
        name = "$rootName"
        version = "0.1.0"
        dependencies = ["rusty", "wgpu"]

        [[package]]
        name = "rusty"
        version = "0.1.0"

        [[package]]
        name = "wgpu"
        version = "$wgpuVersion"
        source = "registry+https://github.com/rust-lang/crates.io-index"
        checksum = "deadbeef"
    """.trimIndent()

    @Test
    fun lockFingerprintIgnoresRootPackageName() {
        // A project's own name is in Cargo.lock; it must not change the dependency-set key.
        assertEquals(
            ProjectBuilder.lockFingerprintOf(lock("warmup", "31.0.1")),
            ProjectBuilder.lockFingerprintOf(lock("throwaway", "31.0.1")),
        )
    }

    @Test
    fun lockFingerprintChangesWithDependencyVersions() {
        assertNotEquals(
            ProjectBuilder.lockFingerprintOf(lock("a", "31.0.1")),
            ProjectBuilder.lockFingerprintOf(lock("a", "31.0.2")),
        )
    }

    @Test
    fun buildProfileIsPartOfWarmUpAndCacheIdentity() {
        val filesDir = tmp.newFolder("files-profile")
        val triple = "x86_64-linux-android"
        val key = "format=v2;profile=x;build=release;sdk=abc;lock=def"
        ProjectBuilder.targetDir(filesDir).mkdirs()
        ProjectBuilder.markWarmUpComplete(filesDir, key)
        assertTrue("release artifact missing", ProjectBuilder.needsWarmUp(filesDir, triple, key, profileDir = "release"))
        File(ProjectBuilder.targetDir(filesDir), "$triple/release").mkdirs()
        File(ProjectBuilder.targetDir(filesDir), "$triple/release/libwarmup.so").writeText("ELF")
        assertFalse(ProjectBuilder.needsWarmUp(filesDir, triple, key, profileDir = "release"))
        assertTrue(
            "debug profile must not satisfy a release key",
            ProjectBuilder.needsWarmUp(filesDir, triple, key, profileDir = "debug"),
        )
    }

    @Test
    fun buildOptionsProfileDirReflectsToggle() {
        val previous = org.rusty.app.compilation.BuildOptions.releaseBuild
        try {
            org.rusty.app.compilation.BuildOptions.releaseBuild = false
            assertEquals("debug", org.rusty.app.compilation.BuildOptions.profileDir())
            org.rusty.app.compilation.BuildOptions.releaseBuild = true
            assertEquals("release", org.rusty.app.compilation.BuildOptions.profileDir())
        } finally {
            org.rusty.app.compilation.BuildOptions.releaseBuild = previous
        }
    }

    @Test
    fun warmUpMarkerGatesNeedsWarmUpIndependentlyOfTheCacheKey() {
        val filesDir = tmp.newFolder("files")
        val triple = "x86_64-linux-android"
        val key = "format=v1;rustc=1.100.1;sdk=abc;lock=def"

        // No marker yet -> pending.
        assertTrue(ProjectBuilder.needsWarmUp(filesDir, triple, key))

        // Stamping the display key must NOT mark the warm-up complete.
        ProjectBuilder.targetDir(filesDir).mkdirs()
        File(ProjectBuilder.targetDir(filesDir), ".rusty-cache-key").writeText(key)
        assertTrue(ProjectBuilder.needsWarmUp(filesDir, triple, key))

        // Marker for this key + the warm-up artifact -> complete.
        ProjectBuilder.markWarmUpComplete(filesDir, key)
        assertTrue("artifact missing, still pending", ProjectBuilder.needsWarmUp(filesDir, triple, key))
        val libDir = File(ProjectBuilder.targetDir(filesDir), "$triple/debug").apply { mkdirs() }
        File(libDir, "libwarmup.so").writeText("ELF")
        assertFalse(ProjectBuilder.needsWarmUp(filesDir, triple, key))

        // A changed key is pending again.
        assertTrue(ProjectBuilder.needsWarmUp(filesDir, triple, "$key;extra"))
    }

    private fun lockWith(vararg pkgs: Triple<String, String, String>): String = buildString {
        append("version = 4\n")
        for ((name, version, source) in pkgs) {
            append("\n[[package]]\nname = \"$name\"\nversion = \"$version\"\n")
            append("source = \"$source\"\nchecksum = \"$name-$version\"\n")
        }
    }

    private fun projectDir(name: String, extraDeps: Boolean, lockText: String?): ProjectManager.Project {
        val dir = File(tmp.root, name).apply { mkdirs() }
        File(dir, "src").mkdirs()
        val deps = buildString {
            append("[package]\nname = \"$name\"\n\n[dependencies]\n")
            append("rusty-wrapper = { path = \"/sdk/rusty-wrapper\" }\n")
            append("rusty = { path = \"/sdk/rusty\", features = [\"wgpu\"] }\n")
            if (extraDeps) append("cfg-if = \"1\"\n")
        }
        File(dir, "Cargo.toml").writeText(deps)
        if (lockText != null) File(dir, "Cargo.lock").writeText(lockText)
        return ProjectManager.Project(name, dir)
    }

    @Test
    fun lockDiffReportsAddedAndChangedPackages() {
        val reg = "registry+https://github.com/rust-lang/crates.io-index"
        val canonical = lockWith(
            Triple("autocfg", "1.1.0", reg),
            Triple("num-traits", "0.2.19", reg),
        )
        val project = lockWith(
            Triple("autocfg", "1.1.1", reg),
            Triple("num-traits", "0.2.19", reg),
            Triple("cfg-if", "1.0.0", reg),
        )
        val diff = ProjectBuilder.lockDiff(canonical, project)
        assertEquals(listOf("cfg-if 1.0.0"), diff.added)
        assertEquals(listOf("autocfg 1.1.0->1.1.1"), diff.changed)
        assertTrue(diff.diverges)
    }

    @Test
    fun ensureGraphicsLockSeedsCanonicalEvenWhenTheProjectHasExtraDeps() {
        val filesDir = tmp.newFolder("files")
        val reg = "registry+https://github.com/rust-lang/crates.io-index"
        val canonical = lockWith(
            Triple("autocfg", "1.1.0", reg),
            Triple("num-traits", "0.2.19", reg),
        )
        val lockFile = ProjectBuilder.graphicsLock(filesDir)
        lockFile.parentFile?.mkdirs()
        lockFile.writeText(canonical)

        // A project edited to add a crate BEFORE its first build has no Cargo.lock.
        val p = projectDir("o", extraDeps = true, lockText = null)
        ProjectBuilder.ensureGraphicsLock(filesDir, p)
        assertEquals(
            "the project must start from the canonical lock, not re-resolve",
            canonical,
            File(p.dir, "Cargo.lock").readText(),
        )
    }

    @Test
    fun ensureGraphicsLockResetsADivergedProjectLockWithExtras() {
        val filesDir = tmp.newFolder("files2")
        val reg = "registry+https://github.com/rust-lang/crates.io-index"
        val canonical = lockWith(
            Triple("autocfg", "1.1.0", reg),
            Triple("num-traits", "0.2.19", reg),
        )
        ProjectBuilder.graphicsLock(filesDir).apply { parentFile?.mkdirs(); writeText(canonical) }

        val diverged = lockWith(
            Triple("autocfg", "1.1.1", reg),
            Triple("num-traits", "0.2.19", reg),
            Triple("cfg-if", "1.0.0", reg),
        )
        val p = projectDir("o2", extraDeps = true, lockText = diverged)
        ProjectBuilder.ensureGraphicsLock(filesDir, p)
        assertEquals(canonical, File(p.dir, "Cargo.lock").readText())
    }

    @Test
    fun ensureGraphicsLockKeepsACanonicalBasedProjectLockWithExtras() {
        val filesDir = tmp.newFolder("files3")
        val reg = "registry+https://github.com/rust-lang/crates.io-index"
        val canonical = lockWith(
            Triple("autocfg", "1.1.0", reg),
            Triple("num-traits", "0.2.19", reg),
        )
        ProjectBuilder.graphicsLock(filesDir).apply { parentFile?.mkdirs(); writeText(canonical) }

        // Canonical versions + the extra crate: this is the desired state and must be kept.
        val withExtra = lockWith(
            Triple("autocfg", "1.1.0", reg),
            Triple("num-traits", "0.2.19", reg),
            Triple("cfg-if", "1.0.0", reg),
        )
        val p = projectDir("o3", extraDeps = true, lockText = withExtra)
        ProjectBuilder.ensureGraphicsLock(filesDir, p)
        assertEquals(withExtra, File(p.dir, "Cargo.lock").readText())
    }

    @Test
    fun promoteGraphicsLockNeverPromotesAProjectWithExtras() {
        val filesDir = tmp.newFolder("files4")
        val reg = "registry+https://github.com/rust-lang/crates.io-index"
        val canonical = lockWith(Triple("autocfg", "1.1.0", reg))
        ProjectBuilder.graphicsLock(filesDir).apply { parentFile?.mkdirs(); writeText(canonical) }

        val withExtra = lockWith(
            Triple("autocfg", "1.1.0", reg),
            Triple("cfg-if", "1.0.0", reg),
        )
        val p = projectDir("o4", extraDeps = true, lockText = withExtra)
        ProjectBuilder.promoteGraphicsLock(filesDir, p)
        assertEquals("extra deps must not change graphics.lock", canonical, ProjectBuilder.graphicsLock(filesDir).readText())
    }

    @Test
    fun standardLibTargetNameReadsLibOrPackageName() {
        val project = standardProject(
            "folder_name",
            "[package]\nname = \"my-app\"\n[lib]\nname = \"custom_lib\"\ncrate-type = [\"cdylib\"]\n",
            "pub extern \"C\" fn android_main() {}\n",
        )
        assertEquals("custom_lib", ProjectBuilder.standardLibTargetName(project.dir, project.name))
        val noLibName = standardProject(
            "folder_two",
            "[package]\nname = \"my-app\"\n[lib]\ncrate-type = [\"cdylib\"]\n",
            "pub extern \"C\" fn android_main() {}\n",
        )
        assertEquals("my_app", ProjectBuilder.standardLibTargetName(noLibName.dir, noLibName.name))
        assertEquals("my-app", ProjectBuilder.cargoPackageName(noLibName.dir))
    }

    @Test
    fun seedingCopiesWarmDepsExcludesIncrementalAndCleansRootPackage() {
        val filesDir = tmp.newFolder("seed-files")
        val warm = ProjectBuilder.standardWarmDir(filesDir)
        val warmDep = File(warm, "x86_64-linux-android/debug/deps/libdep.rlib").apply {
            parentFile?.mkdirs()
            writeText("DEP")
        }
        File(warm, "x86_64-linux-android/debug/incremental/session/obj").apply {
            parentFile?.mkdirs()
            writeText("INCREMENTAL")
        }
        val project = standardProject(
            "seed_project",
            "[package]\nname = \"app\"\n[lib]\ncrate-type = [\"cdylib\"]\n",
            "pub extern \"C\" fn android_main() {}\n",
        )
        File(warm, ProjectBuilder.STANDARD_WARM_MARKER).writeText("warm-key")
        File(warm, ProjectBuilder.STANDARD_WARM_LOCK_MARKER)
            .writeText(ProjectBuilder.standardLockFingerprint(project))
        val target = File(tmp.root, "seed-target")
        val env = standardEnv().copy(targetDir = target)
        val calls = mutableListOf<Triple<List<String>, Map<String, String>, File>>()
        val runner = ProcessRunner { argv, envMap, cwd, _ ->
            calls += Triple(argv, envMap, cwd)
            0
        }

        val seeded = ProjectBuilder.seedStandardTargetIfNeeded(project, env, warm, "warm-key", runner)
        assertNotNull(seeded)
        val seed = seeded!!
        assertTrue(File(target, "x86_64-linux-android/debug/deps/libdep.rlib").isFile)
        assertEquals("DEP", File(target, "x86_64-linux-android/debug/deps/libdep.rlib").readText())
        assertTrue(
            "seeded dependency should be a hard link to the warm cache file",
            Files.isSameFile(
                warmDep.toPath(),
                File(target, "x86_64-linux-android/debug/deps/libdep.rlib").toPath(),
            ),
        )
        assertFalse(
            "incremental state must not be copied into another project",
            File(target, "x86_64-linux-android/debug/incremental").exists(),
        )
        assertFalse("warm marker must not be copied", File(target, ProjectBuilder.STANDARD_WARM_MARKER).exists())
        assertTrue(File(target, ProjectBuilder.STANDARD_SEED_MARKER).isFile)
        assertEquals(1, calls.size)
        val (argv, envMap, cwd) = calls.single()
        assertTrue(argv.containsAll(listOf("clean", "-p", "app", "--target", "x86_64-linux-android")))
        assertEquals(target.absolutePath, envMap["CARGO_TARGET_DIR"])
        assertEquals(project.dir, cwd)
        assertTrue(seed.line.contains("seeded"))
        assertTrue(seed.line.contains("cargo clean -p app"))
        assertEquals(1, seed.files)
        assertEquals(warmDep.length(), seed.bytes)

        assertNull(
            "an existing seeded target must not be overwritten on later builds",
            ProjectBuilder.seedStandardTargetIfNeeded(project, env, warm, "warm-key", runner),
        )
        assertEquals(1, calls.size)
    }

    @Test
    fun seedIsSkippedWhenWarmCacheKeyOrMarkerDoesNotMatch() {
        val filesDir = tmp.newFolder("seed-miss")
        val warm = ProjectBuilder.standardWarmDir(filesDir).apply { mkdirs() }
        File(warm, "x86_64-linux-android/debug/deps/libdep.rlib").apply {
            parentFile?.mkdirs()
            writeText("DEP")
        }
        val project = standardProject(
            "seed_miss",
            "[package]\nname = \"app\"\n[lib]\ncrate-type = [\"cdylib\"]\n",
            "pub extern \"C\" fn android_main() {}\n",
        )
        val target = File(tmp.root, "seed-miss-target")
        val env = standardEnv().copy(targetDir = target)
        val runner = ProcessRunner { _, _, _, _ -> error("cargo clean must not run without a valid warm cache") }
        assertNull(ProjectBuilder.seedStandardTargetIfNeeded(project, env, warm, "key", runner))
        assertFalse(target.exists())
        File(warm, ProjectBuilder.STANDARD_WARM_MARKER).writeText("key")
        File(warm, ProjectBuilder.STANDARD_WARM_LOCK_MARKER).writeText("wrong-lock")
        assertNull(ProjectBuilder.seedStandardTargetIfNeeded(project, env, warm, "key", runner))
        File(warm, ProjectBuilder.STANDARD_WARM_MARKER).writeText("stale-key")
        File(warm, ProjectBuilder.STANDARD_WARM_LOCK_MARKER)
            .writeText(ProjectBuilder.standardLockFingerprint(project))
        assertNull(ProjectBuilder.seedStandardTargetIfNeeded(project, env, warm, "key", runner))
    }

    @Test
    fun warmSnapshotCleansRootPackageAndExcludesIncremental() {
        val filesDir = tmp.newFolder("warm-files")
        val project = standardProject(
            "warm_project",
            "[package]\nname = \"app\"\n[lib]\ncrate-type = [\"cdylib\"]\n",
            "pub extern \"C\" fn android_main() {}\n",
        )
        val target = File(tmp.root, "warm-project-target")
        val dep = File(target, "x86_64-linux-android/debug/deps/libdep.rlib").apply {
            parentFile?.mkdirs()
            writeText("DEP")
        }
        val rootLib = File(target, "x86_64-linux-android/debug/libapp.so").apply {
            parentFile?.mkdirs()
            writeText("ROOT")
        }
        File(target, "x86_64-linux-android/debug/incremental/session/obj").apply {
            parentFile?.mkdirs()
            writeText("INCREMENTAL")
        }
        File(target, ProjectBuilder.STANDARD_SEED_MARKER).writeText("seed")
        val env = standardEnv().copy(targetDir = target)
        val warm = ProjectBuilder.standardWarmDir(filesDir)
        val calls = mutableListOf<List<String>>()
        val runner = ProcessRunner { argv, envMap, _, _ ->
            calls += argv
            val cleanTarget = File(envMap.getValue("CARGO_TARGET_DIR"))
            File(cleanTarget, "x86_64-linux-android/debug/libapp.so").delete()
            0
        }

        val saved = ProjectBuilder.ensureStandardWarmCache(project, env, warm, "warm-key", runner)
        assertNotNull(saved)
        val warmResult = saved!!
        assertTrue(File(warm, "x86_64-linux-android/debug/deps/libdep.rlib").isFile)
        assertFalse("root package must be cleaned from warm cache", File(warm, "x86_64-linux-android/debug/libapp.so").exists())
        assertFalse(File(warm, "x86_64-linux-android/debug/incremental").exists())
        assertFalse(File(warm, ProjectBuilder.STANDARD_SEED_MARKER).exists())
        assertTrue("project target must stay intact", rootLib.isFile)
        assertTrue(dep.isFile)
        assertEquals("warm-key", File(warm, ProjectBuilder.STANDARD_WARM_MARKER).readText().trim())
        assertEquals(
            ProjectBuilder.standardLockFingerprint(project),
            File(warm, ProjectBuilder.STANDARD_WARM_LOCK_MARKER).readText().trim(),
        )
        assertTrue(
            "warm snapshot should hard-link dependencies to the project target",
            Files.isSameFile(
                dep.toPath(),
                File(warm, "x86_64-linux-android/debug/deps/libdep.rlib").toPath(),
            ),
        )
        assertEquals(1, calls.size)
        assertTrue(calls.single().containsAll(listOf("clean", "-p", "app", "--target", "x86_64-linux-android")))
        assertTrue(warmResult.line.contains("saved"))
        assertTrue(warmResult.line.contains("cleaned package app"))
        assertEquals(2, warmResult.files)
        assertEquals(rootLib.length() + dep.length(), warmResult.bytes)

        assertNull(
            "matching warm cache must not be re-snapshotted",
            ProjectBuilder.ensureStandardWarmCache(project, env, warm, "warm-key", runner),
        )
        assertEquals(1, calls.size)
    }

    @Test
    fun failedWarmSnapshotCleanIsNotPublished() {
        val filesDir = tmp.newFolder("warm-fail")
        val project = standardProject(
            "warm_fail",
            "[package]\nname = \"app\"\n[lib]\ncrate-type = [\"cdylib\"]\n",
            "pub extern \"C\" fn android_main() {}\n",
        )
        val target = File(tmp.root, "warm-fail-target")
        File(target, "x86_64-linux-android/debug/deps/libdep.rlib").apply {
            parentFile?.mkdirs()
            writeText("DEP")
        }
        val env = standardEnv().copy(targetDir = target)
        val warm = ProjectBuilder.standardWarmDir(filesDir)
        val runner = ProcessRunner { _, _, _, _ -> 1 }
        val result = ProjectBuilder.ensureStandardWarmCache(project, env, warm, "key", runner)
        assertNotNull(result)
        assertTrue(result!!.line.contains("warm snapshot failed"))
        assertFalse("failed snapshot must not be published", File(warm, ProjectBuilder.STANDARD_WARM_MARKER).exists())
        assertFalse(File(filesDir, "rusty/standard-warm.tmp").exists())
    }

    @Test
    fun legacyFullCopySeedMigratesToHardLinkedWarmDeps() {
        val filesDir = tmp.newFolder("legacy-seed")
        val project = standardProject(
            "legacy_project",
            "[package]\nname = \"app\"\n[lib]\ncrate-type = [\"cdylib\"]\n",
            "pub extern \"C\" fn android_main() {}\n",
        )
        val warm = ProjectBuilder.standardWarmDir(filesDir)
        val warmDep = File(warm, "x86_64-linux-android/debug/deps/libdep.rlib").apply {
            parentFile?.mkdirs()
            writeText("DEP")
        }
        File(warm, ProjectBuilder.STANDARD_WARM_MARKER).writeText("warm-key")
        File(warm, ProjectBuilder.STANDARD_WARM_LOCK_MARKER)
            .writeText(ProjectBuilder.standardLockFingerprint(project))
        val target = File(tmp.root, "legacy-target")
        File(target, "x86_64-linux-android/debug/deps/libdep.rlib").apply {
            parentFile?.mkdirs()
            writeText("OLD-FULL-COPY")
        }
        File(target, "x86_64-linux-android/debug/old-extra.o").apply {
            parentFile?.mkdirs()
            writeText("OLD")
        }
        File(target, ProjectBuilder.STANDARD_SEED_MARKER).writeText("warm-key")
        val env = standardEnv().copy(targetDir = target)
        val runner = ProcessRunner { _, _, _, _ -> 0 }

        val result = ProjectBuilder.seedStandardTargetIfNeeded(project, env, warm, "warm-key", runner)
        assertNotNull(result)
        val seededDep = File(target, "x86_64-linux-android/debug/deps/libdep.rlib")
        assertTrue(Files.isSameFile(warmDep.toPath(), seededDep.toPath()))
        assertEquals("DEP", seededDep.readText())
        assertFalse("old full-copy files must be removed by migration", File(target, "x86_64-linux-android/debug/old-extra.o").exists())
        val marker = File(target, ProjectBuilder.STANDARD_SEED_MARKER).readText()
        assertTrue(marker.contains("v2"))
        assertTrue(marker.contains("link=1"))
        assertTrue(result!!.line.contains("hardlinked"))
    }

    @Test
    fun hardLinkedTargetIsDiscardedBeforeInputsChangeSoWarmCacheIsProtected() {
        val filesDir = tmp.newFolder("protect-warm")
        val project = standardProject(
            "protect_project",
            "[package]\nname = \"app\"\n[lib]\ncrate-type = [\"cdylib\"]\n",
            "pub extern \"C\" fn android_main() {}\n",
        )
        val warm = ProjectBuilder.standardWarmDir(filesDir)
        val warmDep = File(warm, "x86_64-linux-android/debug/deps/libdep.rlib").apply {
            parentFile?.mkdirs()
            writeText("WARM")
        }
        val oldLock = ProjectBuilder.standardLockFingerprint(project)
        File(warm, ProjectBuilder.STANDARD_WARM_MARKER).writeText("warm-key")
        File(warm, ProjectBuilder.STANDARD_WARM_LOCK_MARKER).writeText(oldLock)
        val target = File(tmp.root, "protect-target")
        val targetDep = File(target, "x86_64-linux-android/debug/deps/libdep.rlib")
        targetDep.parentFile?.mkdirs()
        Files.createLink(targetDep.toPath(), warmDep.toPath())
        File(target, ProjectBuilder.STANDARD_SEED_MARKER).writeText(
            "v2\nkey=warm-key\nlock=$oldLock\nlink=1\n",
        )
        // User changes the dependency lock: the hard-linked target no longer matches.
        File(project.dir, "Cargo.lock").writeText(
            "version = 4\n\n[[package]]\nname = \"extra\"\nversion = \"1.0.0\"\n" +
                "source = \"registry+https://github.com/rust-lang/crates.io-index\"\n" +
                "checksum = \"deadbeef\"\n",
        )
        val env = standardEnv().copy(targetDir = target)
        val runner = ProcessRunner { _, _, _, _ -> error("cargo clean must not run when warm cache is not reused") }

        assertNull(ProjectBuilder.seedStandardTargetIfNeeded(project, env, warm, "warm-key", runner))
        assertFalse("stale shared target must be unlinked before cargo runs", target.exists())
        assertTrue("warm cache file must survive", warmDep.isFile)
        assertEquals("WARM", warmDep.readText())
    }
}