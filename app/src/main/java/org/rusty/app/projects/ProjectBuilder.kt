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
        val cleared: Boolean,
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

    /** SHA-256 of the canonical graphics lock, or null if it does not exist yet. */
    fun lockFingerprint(context: Context): String? {
        val lock = graphicsLock(context)
        if (!lock.isFile) return null
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(lock.readBytes())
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
        val cacheLine = if (cache.cleared) {
            "cache: cleared (old=${cache.oldKey ?: "none"} -> new=${cache.key})\n"
        } else {
            "cache: kept (${cache.key})\n"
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
            return CacheKeyResult(cleared = false, key = key, oldKey = old, summary = "kept")
        }
        val reason = if (old == null) "no prior cache key" else "inputs changed (SDK/profile/format)"
        dir.deleteRecursively()
        dir.mkdirs()
        keyFile.writeText(key)
        WarmUpState.append("cache cleared (old=${old ?: "none"} -> new=$key; $reason)")
        DiagnosticsStore.appendCacheDecision(context, cleared = true, oldKey = old, newKey = key, reason = reason)
        return CacheKeyResult(cleared = true, key = key, oldKey = old, summary = "cleared")
    }

    /** Write the current key without clearing (used after a build settled the lock). */
    fun stampKey(context: Context, toolchain: ToolchainManager.Installed) {
        val dir = targetDir(context)
        dir.mkdirs()
        File(dir, ".rusty-cache-key").writeText(cacheKey(context, toolchain))
    }
}