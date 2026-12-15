package org.rusty.app.projects

import android.content.Context
import java.io.File
import java.security.MessageDigest
import org.rusty.app.compilation.BuildEnvironment
import org.rusty.app.compilation.BuildResult
import org.rusty.app.compilation.Builder
import org.rusty.app.diagnostics.DiagnosticsStore
import org.rusty.app.toolchain.SdkAssets
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.WarmUpState

/**
 * The single build path used by both normal project builds and the warm-up, so the
 * shared cache is written and keyed identically. Also records cache decisions (for the
 * Diagnostics screen) and prepends a `cache: kept/cleared` line to the build log.
 *
 * The cache key is derived from the **real inputs**: rustc version, template profile,
 * and a SHA-256 of the vendored SDK crates (`Cargo.toml` + `src/`). That is what makes
 * an app update that changes the SDK invalidate the cache instead of silently reusing
 * stale artifacts. Dependency versions are pinned separately by the canonical
 * [graphicsLock] so every graphics project resolves the same set as the warm-up.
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

    fun targetDir(context: Context): File = File(context.filesDir, "rusty/target")

    /** Canonical dependency set shared by every graphics project (seeded/promoted). */
    fun graphicsLock(context: Context): File = File(context.filesDir, "rusty/graphics.lock")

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

    /**
     * SHA-256 of the canonical graphics lock's **resolved dependency set** (registry/git
     * packages only), or null if the lock does not exist yet.
     *
     * The root package and path dependencies are deliberately excluded: `Cargo.lock`
     * contains the project's own name, so hashing the whole file would change the key for
     * every project and oscillate. Path-dependency content is covered by [sdkFingerprint].
     */
    fun lockFingerprint(context: Context): String? {
        val lock = graphicsLock(context)
        if (!lock.isFile) return null
        return lockFingerprintOf(lock.readText())
    }

    /** Pure normalization of a `Cargo.lock` body (testable without a Context). */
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

    /** The cache key: real build inputs only (no hand-maintained profile constants beyond format). */
    fun cacheKey(context: Context, toolchain: ToolchainManager.Installed): String {
        val sdk = sdkFingerprint(toolchain).take(16)
        val lock = lockFingerprint(context)?.take(16) ?: "none"
        return "format=${ProjectManager.CACHE_FORMAT};rustc=${toolchain.rustVersion};" +
            "profile=${ProjectManager.CACHE_PROFILE_KEY};sdk=$sdk;lock=$lock"
    }

    fun storedKey(context: Context): String? {
        val keyFile = File(targetDir(context), ".rusty-cache-key")
        return if (keyFile.isFile) keyFile.readText().trim() else null
    }

    /**
     * Bring the installed SDK current and seed the canonical dependency lock, before any
     * key calculation or build. Safe to call repeatedly.
     */
    fun prepareGraphics(
        context: Context,
        toolchain: ToolchainManager.Installed,
        project: ProjectManager.Project,
    ) {
        SdkAssets.sync(context, toolchain)
        ensureGraphicsLock(context, project)
    }

    /**
     * Make [project] use the canonical dependency set. If no canonical lock exists yet,
     * promote the project's existing lock; otherwise overwrite the project lock so a new
     * (or previously resolved) project cannot drift to a different wgpu patch set.
     */
    fun ensureGraphicsLock(context: Context, project: ProjectManager.Project) {
        val canonical = graphicsLock(context)
        val projectLock = File(project.dir, "Cargo.lock")
        if (canonical.isFile) {
            val text = canonical.readText()
            if (!projectLock.isFile || projectLock.readText() != text) {
                projectLock.writeText(text)
            }
        } else if (projectLock.isFile) {
            canonical.parentFile?.mkdirs()
            canonical.writeText(projectLock.readText())
        }
    }

    /** After a successful build, make the project's (possibly updated) lock canonical. */
    fun promoteGraphicsLock(context: Context, project: ProjectManager.Project) {
        val projectLock = File(project.dir, "Cargo.lock")
        if (!projectLock.isFile) return
        val canonical = graphicsLock(context)
        val text = projectLock.readText()
        if (!canonical.isFile || canonical.readText() != text) {
            canonical.parentFile?.mkdirs()
            canonical.writeText(text)
        }
    }

    /** True when a warm-up build is needed (key changed or its artifacts are gone). */
    fun needsWarmUp(context: Context, toolchain: ToolchainManager.Installed): Boolean {
        if (storedKey(context) != cacheKey(context, toolchain)) return true
        val warmupLib = File(targetDir(context), "${toolchain.triple}/debug/libwarmup.so")
        return !warmupLib.isFile
    }

    fun cacheSizeBytes(context: Context): Long =
        if (!targetDir(context).exists()) {
            0L
        } else {
            targetDir(context).walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }

    fun build(
        context: Context,
        toolchain: ToolchainManager.Installed,
        project: ProjectManager.Project,
        onCompiling: ((Int) -> Unit)? = null,
        captureFingerprint: Boolean = false,
        manageCache: Boolean = true,
    ): BuildResult {
        if (project.kind == ProjectManager.Kind.Graphics) {
            prepareGraphics(context, toolchain, project)
        }
        val cache = if (manageCache) {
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
            clangTarget = "${toolchain.triple}31",
            triple = toolchain.triple,
            targetDir = targetDir(context),
            cargoHome = File(context.filesDir, "rusty/cargo"),
            captureFingerprint = captureFingerprint,
        )
        val result = Builder(env).compile(project.dir, project.name.replace('-', '_'), onCompiling)
        if (project.kind == ProjectManager.Kind.Graphics) {
            // Lock the dependency set and re-stamp the key: the build may have created the
            // lock (first run) or updated it, and the target now matches it.
            promoteGraphicsLock(context, project)
            stampKey(context, toolchain)
        }
        val cacheLine = when {
            !cache.changed -> "cache: kept (${cache.key})\n"
            cache.cleared ->
                "cache: cleared (old=${cache.oldKey ?: "none"} -> new=${cache.key})\n"
            else ->
                "cache: changed (old=${cache.oldKey ?: "none"} -> new=${cache.key}; " +
                    "reusing artifacts, rebuilding dirty units)\n"
        }
        return result.copy(output = cacheLine + result.output)
    }

    /**
     * Stamp the shared cache with the derived key. On a mismatch (SDK changed, profile or
     * format changed) the cache is cleared so stale artifacts are never reused. The
     * decision is logged and persisted for the Diagnostics screen.
     */
    fun ensureCacheKey(
        context: Context,
        toolchain: ToolchainManager.Installed,
    ): CacheKeyResult {
        val dir = targetDir(context)
        val keyFile = File(dir, ".rusty-cache-key")
        val key = cacheKey(context, toolchain)
        val old = if (keyFile.isFile) keyFile.readText().trim() else null
        if (old == key) {
            WarmUpState.append("cache kept (key=$key)")
            DiagnosticsStore.appendCacheDecision(
                context,
                cleared = false,
                oldKey = old,
                newKey = key,
                reason = "key unchanged",
            )
            return CacheKeyResult(
                cleared = false,
                changed = false,
                key = key,
                oldKey = old,
                summary = "kept",
            )
        }
        // Only wipe on an incompatible cache format/invocation. For SDK/lock/toolchain
        // changes, cargo's own fingerprints rebuild the dirty units; wiping would throw
        // away valid artifacts (and make every update pay a full rebuild).
        val oldFormat = old?.let {
            it.substringAfter("format=", "").substringBefore(";").ifEmpty { null }
        }
        val formatChanged = old != null && oldFormat != ProjectManager.CACHE_FORMAT
        val reason = when {
            old == null -> "new cache"
            formatChanged -> "cache format changed"
            else -> "inputs changed (SDK/lock/profile/toolchain); artifacts kept"
        }
        if (formatChanged) dir.deleteRecursively()
        dir.mkdirs()
        keyFile.writeText(key)
        WarmUpState.append("cache ${if (formatChanged) "cleared" else "changed"} " +
            "(old=${old ?: "none"} -> new=$key; $reason)")
        DiagnosticsStore.appendCacheDecision(
            context,
            cleared = formatChanged,
            oldKey = old,
            newKey = key,
            reason = reason,
        )
        return CacheKeyResult(
            cleared = formatChanged,
            changed = true,
            key = key,
            oldKey = old,
            summary = if (formatChanged) "cleared" else "changed",
        )
    }

    /** Write the current key without clearing (used after a build settled the lock). */
    fun stampKey(context: Context, toolchain: ToolchainManager.Installed) {
        val dir = targetDir(context)
        dir.mkdirs()
        File(dir, ".rusty-cache-key").writeText(cacheKey(context, toolchain))
    }
}