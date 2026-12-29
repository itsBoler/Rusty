package org.rusty.app.projects

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import org.rusty.app.compilation.BuildEnvironment
import org.rusty.app.compilation.BuildOptions
import org.rusty.app.compilation.BuildResult
import org.rusty.app.compilation.Builder
import org.rusty.app.compilation.CargoCommand
import org.rusty.app.compilation.Diagnostic
import org.rusty.app.compilation.OutputSink
import org.rusty.app.compilation.ProcessRunner
import org.rusty.app.compilation.SystemProcessRunner
import org.rusty.app.diagnostics.DiagnosticsStore
import org.rusty.app.toolchain.SdkAssets
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.WarmUpState
import org.rusty.app.toolchain.WrapperBin

/**
 * The single build path used by both normal project builds and the warm-up, so the
 * shared cache is written and keyed identically. Also records cache decisions (for the
 * Diagnostics screen) and prepends a `cache: kept|changed|cleared` line to the build log.
 *
 * The key is derived from the **real inputs**: rustc version, template profile, a SHA-256
 * of the vendored SDK crates, and the canonical lock's resolved registry dependency set.
 * Warm-up completion is tracked separately by [WARM_MARKER] (written only after a
 * successful warm-up or graphics build), so stamping the key can never make a pending
 * warm-up look satisfied.
 */
object ProjectBuilder {

    data class CacheKeyResult(
        /** The target directory was wiped (format/invocation changed). */
        val cleared: Boolean,
        /** The derived key changed, so a warm-up is needed to rebuild dirty units. */
        val changed: Boolean,
        val key: String,
        val oldKey: String?,
        val summary: String,
    )

    private val SDK_CRATES = listOf("rusty-abi", "rusty-wrapper", "rusty")
    private const val KEY_FILE = ".rusty-cache-key"
    private const val WARM_MARKER = ".rusty-warm-key"
    const val STANDARD_SEED_MARKER = ".rusty-standard-seed"
    const val STANDARD_WARM_MARKER = ".rusty-standard-warm"

    fun targetDir(context: Context): File = targetDir(context.filesDir)
    fun targetDir(filesDir: File): File = File(filesDir, "rusty/target")

    /** Per-project target directory keyed by the project path. */
    fun projectTargetDir(filesDir: File, projectDir: File): File {
        val canonical = runCatching { projectDir.canonicalFile.path }.getOrDefault(projectDir.absolutePath)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)
        return File(filesDir, "rusty/project-target/$digest")
    }

    private fun manifestSectionValue(projectDir: File, section: String, key: String): String? {
        val manifest = File(projectDir, "Cargo.toml")
        if (!manifest.isFile) return null
        val text = runCatching { manifest.readText() }.getOrNull() ?: return null
        var inSection = false
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("[") && line.endsWith("]")) {
                inSection = line == "[$section]"
                continue
            }
            if (!inSection) continue
            val match = Regex("^$key\\s*=\\s*\"([^\"]+)\"").find(line) ?: continue
            return match.groupValues[1]
        }
        return null
    }

    /** The `[package] name` from the project's Cargo.toml (used by cargo clean/seeding). */
    fun cargoPackageName(projectDir: File): String? =
        manifestSectionValue(projectDir, "package", "name")

    /** The cdylib crate target name: `[lib] name`, else the package name, else the folder name. */
    fun standardLibTargetName(projectDir: File, fallback: String): String =
        (manifestSectionValue(projectDir, "lib", "name")
            ?: cargoPackageName(projectDir)
            ?: fallback).replace('-', '_')

    private fun packageName(projectDir: File): String? = cargoPackageName(projectDir)

    /**
     * Standard projects and imported SDK projects whose package name differs from their
     * unique project folder name get a target directory keyed by project path, so two
     * projects with the same crate name can never reuse each other's compiled library.
     */
    fun targetDirFor(context: Context, project: ProjectManager.Project): File =
        targetDirFor(context.filesDir, project)

    fun targetDirFor(filesDir: File, project: ProjectManager.Project): File =
        targetDirFor(filesDir, project.name, project.dir, project.kind == ProjectManager.Kind.Standard)

    fun targetDirFor(
        filesDir: File,
        projectName: String,
        projectDir: File,
        standard: Boolean,
    ): File {
        if (standard) return projectTargetDir(filesDir, projectDir)
        val pkg = packageName(projectDir)
        if (pkg != null && pkg != projectName) return projectTargetDir(filesDir, projectDir)
        return targetDir(filesDir)
    }

    /** Canonical dependency set shared by every graphics project (seeded/promoted). */
    fun graphicsLock(context: Context): File = graphicsLock(context.filesDir)
    fun graphicsLock(filesDir: File): File = File(filesDir, "rusty/graphics.lock")

    /** SHA-256 of the SDK crates' manifests and sources (changes whenever the SDK changes). */
    fun sdkFingerprint(toolchain: ToolchainManager.Installed): String {
        val sdk = File(toolchain.prefix, "sdk")
        val digest = MessageDigest.getInstance("SHA-256")
        for (crate in SDK_CRATES) {
            val dir = File(sdk, crate)
            val files = mutableListOf<File>()
            File(dir, "Cargo.toml").takeIf { it.isFile }?.let { files.add(it) }
            val src = File(dir, "src")
            if (src.isDirectory) {
                src.walkTopDown().filter { it.isFile }.forEach { files.add(it) }
            }
            for (file in files.sortedBy { it.relativeTo(sdk).path }) {
                digest.update(file.relativeTo(sdk).path.toByteArray())
                digest.update(0.toByte())
                digest.update(file.readBytes())
                digest.update(0.toByte())
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** A registry/git package in a `Cargo.lock`. */
    data class LockPkg(val name: String, val version: String, val source: String, val checksum: String)

    data class LockDiff(
        val added: List<String>,
        val removed: List<String>,
        val changed: List<String>,
    ) {
        val diverges: Boolean get() = changed.isNotEmpty()
    }

    private fun parseLockPackages(lockText: String): List<LockPkg> {
        val blocks = lockText.split(Regex("(?m)^\\[\\[package\\]\\][ \\t]*$"))
        return blocks.drop(1).mapNotNull { block ->
            val name = Regex("(?m)^name = \"([^\"]+)\"").find(block)?.groupValues?.get(1)
                ?: return@mapNotNull null
            val version = Regex("(?m)^version = \"([^\"]+)\"").find(block)?.groupValues?.get(1) ?: ""
            // No `source` means a path/root package; exclude it from the dependency diff.
            val source = Regex("(?m)^source = \"([^\"]+)\"").find(block)?.groupValues?.get(1)
                ?: return@mapNotNull null
            val checksum = Regex("(?m)^checksum = \"([^\"]+)\"").find(block)?.groupValues?.get(1) ?: ""
            LockPkg(name, version, source, checksum)
        }
    }

    /** Compare a project lock against the canonical one (registry/git packages only). */
    fun lockDiff(canonicalText: String, projectText: String): LockDiff {
        val c = parseLockPackages(canonicalText).associateBy { it.name }
        val p = parseLockPackages(projectText).associateBy { it.name }
        val added = p.filterKeys { it !in c }.values.map { "${it.name} ${it.version}" }.sorted()
        val removed = c.filterKeys { it !in p }.values.map { "${it.name} ${it.version}" }.sorted()
        val changed = c.keys
            .filter { it in p && (c.getValue(it).version != p.getValue(it).version ||
                c.getValue(it).source != p.getValue(it).source ||
                c.getValue(it).checksum != p.getValue(it).checksum) }
            .sorted()
            .map { "${it} ${c.getValue(it).version}->${p.getValue(it).version}" }
        return LockDiff(added, removed, changed)
    }

    /** Human note about how a project's lock relates to the canonical lock (empty if equal). */
    fun lockNote(context: Context, project: ProjectManager.Project): String = lockNote(context.filesDir, project)

    fun lockNote(filesDir: File, project: ProjectManager.Project): String {
        val canonical = graphicsLock(filesDir)
        val projectLock = File(project.dir, "Cargo.lock")
        if (!canonical.isFile || !projectLock.isFile) return ""
        val diff = lockDiff(canonical.readText(), projectLock.readText())
        if (diff.added.isEmpty() && diff.removed.isEmpty() && diff.changed.isEmpty()) return ""
        val parts = mutableListOf<String>()
        if (diff.added.isNotEmpty()) {
            parts.add("+${diff.added.size} added (${diff.added.joinToString(", ")})")
        }
        if (diff.removed.isNotEmpty()) parts.add("-${diff.removed.size} removed")
        if (diff.changed.isNotEmpty()) {
            parts.add(
                "project lock diverges from graphics.lock: ${diff.changed.size} packages " +
                    "(${diff.changed.joinToString(", ")})",
            )
        }
        return parts.joinToString("; ")
    }

    /** SHA-256 of the canonical lock's resolved dependency set, or null if absent. */
    fun lockFingerprint(context: Context): String? {
        val lock = graphicsLock(context)
        if (!lock.isFile) return null
        return lockFingerprintOf(lock.readText())
    }

    /** Pure normalization of a `Cargo.lock` body (registry/git packages only). */
    fun lockFingerprintOf(lockText: String): String {
        val blocks = lockText.split(Regex("(?m)^\\[\\[package\\]\\][ \\t]*$"))
        val deps = blocks.drop(1).mapNotNull { block ->
            val name = Regex("(?m)^name = \"([^\"]+)\"").find(block)?.groupValues?.get(1)
                ?: return@mapNotNull null
            val version = Regex("(?m)^version = \"([^\"]+)\"").find(block)?.groupValues?.get(1) ?: ""
            // No `source` means a path/root package; skip it.
            val source = Regex("(?m)^source = \"([^\"]+)\"").find(block)?.groupValues?.get(1)
                ?: return@mapNotNull null
            val checksum = Regex("(?m)^checksum = \"([^\"]+)\"").find(block)?.groupValues?.get(1) ?: ""
            "$name\t$version\t$source\t$checksum"
        }.sorted()
        val digest = MessageDigest.getInstance("SHA-256")
        deps.forEach {
            digest.update(it.toByteArray())
            digest.update(0.toByte())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** The cache key: real build inputs only. */
    fun cacheKey(context: Context, toolchain: ToolchainManager.Installed): String {
        val sdk = sdkFingerprint(toolchain).take(16)
        val lock = lockFingerprint(context)?.take(16) ?: "none"
        val wrap = WrapperBin.fingerprint(context).take(16)
        return "format=${ProjectManager.CACHE_FORMAT};rustc=${toolchain.rustVersion};" +
            "profile=${ProjectManager.CACHE_PROFILE_KEY};build=${BuildOptions.profileDir()};" +
            "sdk=$sdk;lock=$lock;wrap=$wrap"
    }

    private fun component(key: String, name: String): String? =
        key.substringAfter("$name=", "").substringBefore(";").ifEmpty { null }

    fun storedKey(context: Context): String? = storedKey(context.filesDir)
    fun storedKey(filesDir: File): String? {
        val keyFile = File(targetDir(filesDir), KEY_FILE)
        return if (keyFile.isFile) keyFile.readText().trim() else null
    }

    /** Record that the warm-up completed for [key] (written only after a successful build). */
    fun markWarmUpComplete(filesDir: File, key: String) {
        val dir = targetDir(filesDir)
        dir.mkdirs()
        File(dir, WARM_MARKER).writeText(key)
    }

    fun warmUpComplete(filesDir: File, key: String): Boolean {
        val marker = File(targetDir(filesDir), WARM_MARKER)
        return marker.isFile && marker.readText().trim() == key
    }

    /** True until a successful warm-up/graphics build has completed for the current key. */
    fun needsWarmUp(
        filesDir: File,
        triple: String,
        key: String,
        warmUpLibName: String = "libwarmup.so",
        profileDir: String = BuildOptions.profileDir(),
    ): Boolean {
        if (!warmUpComplete(filesDir, key)) return true
        return !File(targetDir(filesDir), "$triple/$profileDir/$warmUpLibName").isFile
    }

    fun needsWarmUp(context: Context, toolchain: ToolchainManager.Installed): Boolean =
        needsWarmUp(context.filesDir, toolchain.triple, cacheKey(context, toolchain))

    /** Bring the installed SDK current and seed the canonical dependency lock. */
    fun prepareGraphics(
        context: Context,
        toolchain: ToolchainManager.Installed,
        project: ProjectManager.Project,
    ) {
        SdkAssets.sync(context, toolchain)
        ensureGraphicsLock(context, project)
    }

    /** Seed [project] with the canonical lock (or promote the project's lock canonically). */
    fun ensureGraphicsLock(context: Context, project: ProjectManager.Project) =
        ensureGraphicsLock(context.filesDir, project)

    fun ensureGraphicsLock(filesDir: File, project: ProjectManager.Project) {
        val canonical = graphicsLock(filesDir)
        val projectLock = File(project.dir, "Cargo.lock")
        val hasExtraDeps = ProjectManager.graphicsTomlHasExtraDeps(project)
        if (!canonical.isFile) {
            if (projectLock.isFile && !hasExtraDeps) {
                canonical.parentFile?.mkdirs()
                canonical.writeText(projectLock.readText())
            }
            return
        }
        val canonicalText = canonical.readText()
        if (!projectLock.isFile) {
            // ALWAYS start from the canonical lock — even when the manifest already has
            // extra dependencies. With no lock, cargo would re-resolve the entire graph
            // against the live index and could pick newer patch versions of autocfg /
            // num-traits / … than the cached ones, invalidating the whole wgpu tree.
            projectLock.writeText(canonicalText)
            return
        }
        if (!hasExtraDeps) {
            // Keep drift away for template projects.
            if (projectLock.readText() != canonicalText) projectLock.writeText(canonicalText)
            return
        }
        // Extras: keep the project's lock only while it agrees with the canonical versions.
        // If any canonical package diverged (e.g. an old resolution), reset to the canonical
        // and let cargo re-add the extra crates minimally, preserving every locked version.
        val current = projectLock.readText()
        if (lockDiff(canonicalText, current).diverges) {
            projectLock.writeText(canonicalText)
        }
    }

    /**
     * After a successful build, make the project's (possibly updated) lock canonical —
     * **unless** the project added its own crates. One user's extra dependencies must never
     * change the shared lock used by the warm-up and other projects (that would invalidate
     * the wgpu cache for everyone).
     */
    fun promoteGraphicsLock(context: Context, project: ProjectManager.Project) =
        promoteGraphicsLock(context.filesDir, project)

    fun promoteGraphicsLock(filesDir: File, project: ProjectManager.Project) {
        if (ProjectManager.graphicsTomlHasExtraDeps(project)) return
        val projectLock = File(project.dir, "Cargo.lock")
        if (!projectLock.isFile) return
        val canonical = graphicsLock(filesDir)
        val text = projectLock.readText()
        if (!canonical.isFile || canonical.readText() != text) {
            canonical.parentFile?.mkdirs()
            canonical.writeText(text)
        }
    }

    fun cacheSizeBytes(context: Context): Long {
        val dir = targetDir(context)
        return if (!dir.exists()) 0L else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /**
     * Pure standard-project build path (unit-testable without Android): validate that the
     * project has a cdylib and android_main, then run `cargo build --lib --target <triple>`.
     * Never touches the project's Cargo.toml, src/lib.rs, or Cargo.lock itself.
     */
    fun buildStandard(
        project: ProjectManager.Project,
        env: BuildEnvironment,
        runner: ProcessRunner = SystemProcessRunner,
        onCompiling: ((Int) -> Unit)? = null,
        onLine: ((String, String) -> Unit)? = null,
    ): BuildResult {
        val problems = ProjectImportRules.standardProjectProblems(project.dir)
        if (problems.isNotEmpty()) {
            val diagnostics = problems.map {
                Diagnostic(level = "error", message = it.message, file = it.file)
            }
            return BuildResult(
                success = false,
                sharedLibrary = null,
                diagnostics = diagnostics,
                output = diagnostics.joinToString("\n") { it.render() },
                exitCode = null,
            )
        }
        return Builder(env, runner).compile(
            crateDir = project.dir,
            crateName = standardLibTargetName(project.dir, project.name),
            onCompiling = onCompiling,
            onLine = onLine,
            libOnly = true,
        )
    }

    // Standard projects keep their own target dirs (so two projects both named `app`
    // cannot reuse each other's library), but copying the whole dependency graph for every
    // project is slow. The first successful standard build snapshots its compiled
    // dependencies into a shared warm target (with the root package cleaned). Every new
    // standard project seeds its private target from that snapshot and runs
    // `cargo clean -p <package>` before building, so only the user's crate is recompiled.

    data class CopyStats(val files: Int, val bytes: Long)

    data class StandardSeedResult(
        val files: Int,
        val bytes: Long,
        val copyMs: Long,
        val cleanMs: Long,
        val cleanExit: Int?,
        val line: String,
    )

    data class StandardWarmResult(
        val files: Int,
        val bytes: Long,
        val copyMs: Long,
        val cleanMs: Long,
        val cleanExit: Int?,
        val line: String,
    )

    fun standardWarmDir(filesDir: File): File = File(filesDir, "rusty/standard-warm")

    fun standardWarmKey(
        rustcVersion: String,
        triple: String,
        profileDir: String,
        wrapperFingerprint: String,
    ): String = "rustc=$rustcVersion;triple=$triple;profile=$profileDir;wrap=${wrapperFingerprint.take(16)}"

    private fun mb(bytes: Long): String =
        String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

    internal fun copyTargetTree(
        src: File,
        dst: File,
        skipNames: Set<String> = emptySet(),
    ): CopyStats {
        require(src.isDirectory) { "source target dir missing: $src" }
        dst.mkdirs()
        var files = 0
        var bytes = 0L
        fun copyDir(dir: File) {
            val children = dir.listFiles() ?: return
            for (child in children) {
                if (child.isDirectory) {
                    // Incremental compilation state is per-project and can be very large;
                    // it is useless (and potentially stale) in another project's target.
                    if (child.name == "incremental") continue
                    copyDir(child)
                } else if (child.isFile) {
                    if (child.name in skipNames) continue
                    val rel = child.relativeTo(src)
                    val out = File(dst, rel.path)
                    out.parentFile?.mkdirs()
                    child.copyTo(out, overwrite = true)
                    val modified = child.lastModified()
                    if (modified > 0) out.setLastModified(modified)
                    if (child.canExecute()) runCatching { out.setExecutable(true, false) }
                    files++
                    bytes += child.length()
                }
            }
        }
        copyDir(src)
        return CopyStats(files, bytes)
    }

    private fun cargoCleanArgv(env: BuildEnvironment, packageName: String): List<String> = buildList {
        add("/system/bin/linker64")
        add(File(env.toolchain.prefix, "bin/cargo").absolutePath)
        add("clean")
        add("-p")
        add(packageName)
        add("--target")
        add(env.triple)
        if (BuildOptions.releaseBuild) add("--release")
    }

    private fun cleanCargoPackage(
        projectDir: File,
        env: BuildEnvironment,
        packageName: String,
        runner: ProcessRunner,
    ): Pair<Int, Long> {
        val sink = object : OutputSink {
            override fun stdout(line: String) = Unit
            override fun stderr(line: String) = Unit
        }
        val started = System.currentTimeMillis()
        val exit = runner.run(
            cargoCleanArgv(env, packageName),
            CargoCommand.environment(env),
            projectDir,
            sink,
        )
        return exit to (System.currentTimeMillis() - started)
    }

    /**
     * Seed a brand-new standard project's private target dir from the warm dependency
     * snapshot and clean the project's own package so it is always rebuilt from the
     * current source. Existing project target dirs are left untouched.
     */
    @Synchronized
    fun seedStandardTargetIfNeeded(
        project: ProjectManager.Project,
        env: BuildEnvironment,
        warmDir: File,
        warmKey: String,
        runner: ProcessRunner = SystemProcessRunner,
    ): StandardSeedResult? {
        val targetDir = env.targetDir
        val seedMarker = File(targetDir, STANDARD_SEED_MARKER)
        if (targetDir.isDirectory && (seedMarker.isFile || File(targetDir, env.triple).exists())) {
            return null
        }
        val warmMarker = File(warmDir, STANDARD_WARM_MARKER)
        if (!warmMarker.isFile || warmMarker.readText().trim() != warmKey) return null
        if (targetDir.exists()) targetDir.deleteRecursively()
        targetDir.mkdirs()
        val copyStarted = System.currentTimeMillis()
        val stats = try {
            copyTargetTree(
                warmDir,
                targetDir,
                skipNames = setOf(STANDARD_WARM_MARKER, STANDARD_SEED_MARKER),
            )
        } catch (t: Throwable) {
            targetDir.deleteRecursively()
            throw t
        }
        val copyMs = System.currentTimeMillis() - copyStarted
        seedMarker.writeText(warmKey)
        val pkg = cargoPackageName(project.dir) ?: project.name.replace('-', '_')
        val (cleanExit, cleanMs) = cleanCargoPackage(project.dir, env, pkg, runner)
        val line = "standard cache: seeded ${mb(stats.bytes)} (${stats.files} files) from warm deps " +
            "in $copyMs ms; cargo clean -p $pkg in $cleanMs ms (exit=$cleanExit)"
        return StandardSeedResult(stats.files, stats.bytes, copyMs, cleanMs, cleanExit, line)
    }

    /**
     * After the first successful standard build, snapshot its private target into the
     * shared warm dependency cache. The snapshot's root package is cleaned using cargo
     * with CARGO_TARGET_DIR pointing at the snapshot, so only dependencies remain.
     */
    @Synchronized
    fun ensureStandardWarmCache(
        project: ProjectManager.Project,
        env: BuildEnvironment,
        warmDir: File,
        warmKey: String,
        runner: ProcessRunner = SystemProcessRunner,
    ): StandardWarmResult? {
        val warmMarker = File(warmDir, STANDARD_WARM_MARKER)
        if (warmDir.isDirectory && warmMarker.isFile && warmMarker.readText().trim() == warmKey) {
            return null
        }
        val src = env.targetDir
        if (!src.isDirectory || !File(src, env.triple).isDirectory) return null
        val parent = warmDir.parentFile ?: return null
        parent.mkdirs()
        val tmp = File(parent, "${warmDir.name}.tmp")
        try {
            if (tmp.exists()) tmp.deleteRecursively()
            tmp.mkdirs()
            val copyStarted = System.currentTimeMillis()
            val stats = copyTargetTree(
                src,
                tmp,
                skipNames = setOf(STANDARD_SEED_MARKER, STANDARD_WARM_MARKER),
            )
            val copyMs = System.currentTimeMillis() - copyStarted
            val pkg = cargoPackageName(project.dir) ?: project.name.replace('-', '_')
            val (cleanExit, cleanMs) = cleanCargoPackage(
                project.dir,
                env.copy(targetDir = tmp),
                pkg,
                runner,
            )
            if (cleanExit != 0) {
                tmp.deleteRecursively()
                return StandardWarmResult(
                    stats.files,
                    stats.bytes,
                    copyMs,
                    cleanMs,
                    cleanExit,
                    "standard cache: warm snapshot failed (cargo clean -p $pkg exit=$cleanExit)",
                )
            }
            File(tmp, STANDARD_WARM_MARKER).writeText(warmKey)
            if (warmDir.exists()) warmDir.deleteRecursively()
            if (!tmp.renameTo(warmDir)) {
                tmp.deleteRecursively()
                return null
            }
            val line = "standard cache: saved ${mb(stats.bytes)} (${stats.files} files) of warm deps " +
                "in $copyMs ms; cleaned package $pkg in $cleanMs ms"
            return StandardWarmResult(stats.files, stats.bytes, copyMs, cleanMs, cleanExit, line)
        } catch (t: Throwable) {
            runCatching { tmp.deleteRecursively() }
            throw t
        }
    }

    fun build(
        context: Context,
        toolchain: ToolchainManager.Installed,
        project: ProjectManager.Project,
        onCompiling: ((Int) -> Unit)? = null,
        captureFingerprint: Boolean = false,
        manageCache: Boolean = true,
        onLine: ((String, String) -> Unit)? = null,
        runner: ProcessRunner = SystemProcessRunner,
    ): BuildResult {
        val standard = project.kind == ProjectManager.Kind.Standard
        if (project.kind == ProjectManager.Kind.Graphics) {
            prepareGraphics(context, toolchain, project)
        }
        val cache = if (standard) {
            val stored = storedKey(context)
            CacheKeyResult(
                cleared = false,
                changed = false,
                key = stored ?: "standard",
                oldKey = stored,
                summary = "kept",
            )
        } else if (manageCache) {
            ensureCacheKey(context, toolchain)
        } else {
            // Terminal builds must not clear/rewrite the shared cache while a warm-up may
            // be building; just report the currently stored key.
            val stored = storedKey(context)
            CacheKeyResult(
                cleared = false,
                changed = false,
                key = stored ?: cacheKey(context, toolchain),
                oldKey = stored,
                summary = "kept",
            )
        }
        val env = BuildEnvironment(
            toolchain = toolchain,
            nativeLibDir = File(context.applicationInfo.nativeLibraryDir),
            wrapperDir = WrapperBin.ensure(context),
            clangTarget = "${toolchain.triple}31",
            triple = toolchain.triple,
            targetDir = targetDirFor(context.filesDir, project),
            cargoHome = File(context.filesDir, "rusty/cargo"),
            captureFingerprint = captureFingerprint,
        )
        val warmKey = if (standard) {
            standardWarmKey(
                toolchain.rustVersion,
                env.triple,
                BuildOptions.profileDir(),
                WrapperBin.fingerprint(context),
            )
        } else {
            ""
        }
        val warmDir = standardWarmDir(context.filesDir)
        val standardLines = mutableListOf<String>()
        if (standard) {
            runCatching {
                seedStandardTargetIfNeeded(project, env, warmDir, warmKey, runner)
            }.onSuccess { seed ->
                if (seed != null) standardLines += seed.line
            }.onFailure { t ->
                standardLines += "standard cache: seed failed (${t.message ?: "unknown error"})"
            }
        }
        val built = if (standard) {
            buildStandard(project, env, runner = runner, onCompiling = onCompiling, onLine = onLine)
        } else {
            Builder(env).compile(
                project.dir,
                project.name.replace('-', '_'),
                onCompiling,
                onLine,
            )
        }
        if (standard && built.success) {
            runCatching {
                ensureStandardWarmCache(project, env, warmDir, warmKey, runner)
            }.onSuccess { warm ->
                if (warm != null) standardLines += warm.line
            }.onFailure { t ->
                standardLines += "standard cache: warm snapshot failed (${t.message ?: "unknown error"})"
            }
        }
        val result = if (standardLines.isEmpty()) built else built.copy(
            output = standardLines.joinToString("\n") + "\n" + built.output,
        )
        if (project.kind == ProjectManager.Kind.Graphics) {
            // Lock the dependency set, re-stamp the key, and — only on success — record that
            // the warm-up is complete for this key.
            promoteGraphicsLock(context, project)
            stampKey(context, toolchain)
            if (result.success) markWarmUpComplete(context.filesDir, cacheKey(context, toolchain))
        }
        val cacheLine = when {
            !cache.changed -> "cache: kept (${cache.key})\n"
            cache.cleared ->
                "cache: cleared (old=${cache.oldKey ?: "none"} -> new=${cache.key})\n"
            else ->
                "cache: changed (old=${cache.oldKey ?: "none"} -> new=${cache.key}; " +
                    "reusing artifacts, rebuilding dirty units)\n"
        }
        val lockLine = if (project.kind == ProjectManager.Kind.Graphics) {
            val note = lockNote(context, project)
            if (note.isNotEmpty()) "lock: $note\n" else ""
        } else {
            ""
        }
        return result.copy(
            cacheLine = cacheLine.trimEnd(),
            lockLine = lockLine.trimEnd(),
        )
    }

    /**
     * Stamp the display key. A non-format change does **not** wipe the target (cargo
     * rebuilds dirty units); only an incompatible format does. This never affects
     * [needsWarmUp], which is driven by the warm-up marker.
     */
    fun ensureCacheKey(context: Context, toolchain: ToolchainManager.Installed): CacheKeyResult {
        val dir = targetDir(context)
        val keyFile = File(dir, KEY_FILE)
        val key = cacheKey(context, toolchain)
        val old = if (keyFile.isFile) keyFile.readText().trim() else null
        if (old == key) {
            WarmUpState.append("cache kept (key=$key)")
            DiagnosticsStore.appendCacheDecision(
                context, cleared = false, oldKey = old, newKey = key, reason = "key unchanged",
            )
            return CacheKeyResult(false, false, key, old, "kept")
        }
        val oldFormat = old?.let { component(it, "format") }
        val formatChanged = old != null && oldFormat != ProjectManager.CACHE_FORMAT
        // The linker path is stable now; if the wrapper *content* changed, force a rebuild
        // (cargo cannot see it because the path is unchanged). Only when both keys carry a
        // wrapper hash (not the first migration).
        val oldWrap = old?.let { component(it, "wrap") }
        val newWrap = component(key, "wrap")
        val wrapChanged = oldWrap != null && newWrap != null && oldWrap != newWrap
        val reason = when {
            old == null -> "new cache"
            formatChanged -> "cache format changed"
            wrapChanged -> "compiler/linker wrapper changed"
            else -> "inputs changed (SDK/lock/profile/toolchain); artifacts kept"
        }
        val wiped = formatChanged || wrapChanged
        if (wiped) dir.deleteRecursively()
        dir.mkdirs()
        keyFile.writeText(key)
        WarmUpState.append(
            "cache ${if (wiped) "cleared" else "changed"} " +
                "(old=${old ?: "none"} -> new=$key; $reason)",
        )
        DiagnosticsStore.appendCacheDecision(
            context, cleared = wiped, oldKey = old, newKey = key, reason = reason,
        )
        return CacheKeyResult(wiped, true, key, old, if (wiped) "cleared" else "changed")
    }

    /** Write the current key without wiping (used after a build settled the lock). */
    fun stampKey(context: Context, toolchain: ToolchainManager.Installed) {
        val dir = targetDir(context)
        dir.mkdirs()
        File(dir, KEY_FILE).writeText(cacheKey(context, toolchain))
    }
}