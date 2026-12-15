package org.rusty.app.projects

import android.content.Context
import java.io.File
import org.rusty.app.compilation.BuildEnvironment
import org.rusty.app.compilation.BuildResult
import org.rusty.app.compilation.Builder
import org.rusty.app.diagnostics.DiagnosticsStore
import org.rusty.app.toolchain.SdkAssets
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.WarmUpState

/**
 * The single build path used by both normal project builds and the warm-up, so the
 * shared cache is written and keyed identically. Also records each cache decision (for
 * the Diagnostics screen) and prepends a `cache: kept/cleared` line to the build log.
 */
object ProjectBuilder {

    data class CacheKeyResult(
        val cleared: Boolean,
        val key: String,
        val oldKey: String?,
        val summary: String,
    )

    fun targetDir(context: Context): File = File(context.filesDir, "rusty/target")

    /** The cache key depends only on rustc version + template profile/features + format. */
    fun cacheKey(toolchain: ToolchainManager.Installed): String =
        "format=${ProjectManager.CACHE_FORMAT};rustc=${toolchain.rustVersion};" +
            "profile=${ProjectManager.CACHE_PROFILE_KEY}"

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
        onCacheCleared: (() -> Unit)? = null,
    ): BuildResult {
        val cache = ensureCacheKey(context, toolchain)
        // Re-warm only on a real invalidation (a prior key existed), not on a first-ever
        // cache — onboarding / the first build populates that.
        if (cache.cleared && cache.oldKey != null) onCacheCleared?.invoke()
        // Graphics projects compile against the installed toolchain's vendored SDK; keep it
        // current with the app (panic catching, heartbeat) without re-downloading the toolchain.
        if (project.kind == ProjectManager.Kind.Graphics) SdkAssets.sync(context, toolchain)
        val env = BuildEnvironment(
            toolchain = toolchain,
            nativeLibDir = File(context.applicationInfo.nativeLibraryDir),
            clangTarget = "${toolchain.triple}31",
            triple = toolchain.triple,
            targetDir = targetDir(context),
            cargoHome = File(context.filesDir, "rusty/cargo"),
        )
        val result = Builder(env).compile(project.dir, project.name.replace('-', '_'), onCompiling)
        // A kept key with a from-scratch rebuild means the artifacts were gone (not a key
        // change) — record it so the Diagnostics history explains a slow warm-up.
        if (!cache.cleared) {
            val timing = result.output.lineSequence().firstOrNull { it.startsWith("phase timing") }
            val compiled = Regex("compiled=(\\d+)").find(timing ?: "")?.groupValues?.get(1)?.toInt() ?: 0
            val fresh = Regex("fresh=(\\d+)").find(timing ?: "")?.groupValues?.get(1)?.toInt() ?: 0
            if (compiled > 0 && fresh == 0) {
                DiagnosticsStore.appendCacheDecision(
                    context,
                    cleared = false,
                    oldKey = cache.key,
                    newKey = cache.key,
                    reason = "kept but rebuilt from scratch (no reusable artifacts)",
                )
            }
        }
        val cacheLine = if (cache.cleared) {
            "cache: cleared (old=${cache.oldKey ?: "none"} -> new=${cache.key})\n"
        } else {
            "cache: kept (${cache.key})\n"
        }
        return result.copy(output = cacheLine + result.output)
    }

    /**
     * Stamp the shared cache with the version key. On a mismatch (rustc/profile/format
     * changed, not routine app updates) the cache is cleared so stale artifacts are never
     * reused. The decision is logged and persisted for the Diagnostics screen.
     */
    fun ensureCacheKey(context: Context, toolchain: ToolchainManager.Installed): CacheKeyResult {
        val dir = targetDir(context)
        val keyFile = File(dir, ".rusty-cache-key")
        val key = cacheKey(toolchain)
        val old = if (keyFile.isFile) keyFile.readText().trim() else null
        if (old == key) {
            WarmUpState.append("cache kept (key=$key)")
            DiagnosticsStore.appendCacheDecision(context, cleared = false, oldKey = old, newKey = key, reason = "key unchanged")
            return CacheKeyResult(cleared = false, key = key, oldKey = old, summary = "kept")
        }
        val reason = if (old == null) "no prior cache key" else "key changed"
        dir.deleteRecursively()
        dir.mkdirs()
        keyFile.writeText(key)
        WarmUpState.append("cache cleared (old=${old ?: "none"} -> new=$key; $reason)")
        DiagnosticsStore.appendCacheDecision(context, cleared = true, oldKey = old, newKey = key, reason = reason)
        return CacheKeyResult(cleared = true, key = key, oldKey = old, summary = "cleared")
    }
}