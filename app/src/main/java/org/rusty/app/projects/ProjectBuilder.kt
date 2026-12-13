package org.rusty.app.projects

import android.content.Context
import java.io.File
import org.rusty.app.compilation.BuildEnvironment
import org.rusty.app.compilation.BuildResult
import org.rusty.app.compilation.Builder
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.WarmUpState

/**
 * The single build path used by both normal project builds and the warm-up, so the
 * shared cache is written and keyed identically. (A separate warm-up invocation with a
 * different cache key caused the first normal build to clear the warm-up's cache.)
 */
object ProjectBuilder {

    fun targetDir(context: Context): File = File(context.filesDir, "rusty/target")

    fun build(
        context: Context,
        toolchain: ToolchainManager.Installed,
        project: ProjectManager.Project,
        onCompiling: ((Int) -> Unit)? = null,
    ): BuildResult {
        ensureCacheKey(context, toolchain)
        val env = BuildEnvironment(
            toolchain = toolchain,
            nativeLibDir = File(context.applicationInfo.nativeLibraryDir),
            clangTarget = "${toolchain.triple}31",
            triple = toolchain.triple,
            targetDir = targetDir(context),
            cargoHome = File(context.filesDir, "rusty/cargo"),
        )
        return Builder(env).compile(project.dir, project.name.replace('-', '_'), onCompiling)
    }

    /**
     * Stamp the shared cache with rustc version + template profile + cache format. On a
     * mismatch (rustc/profile/format changed, not routine app updates) the cache is
     * cleared so stale artifacts are never reused. Returns true if it cleared.
     * Must be called by every build (including warm-up) so the key matches.
     */
    fun ensureCacheKey(context: Context, toolchain: ToolchainManager.Installed): Boolean {
        val dir = targetDir(context)
        val keyFile = File(dir, ".rusty-cache-key")
        val key = "format=${ProjectManager.CACHE_FORMAT};rustc=${toolchain.rustVersion};" +
            "profile=${ProjectManager.CACHE_PROFILE_KEY}"
        val old = if (keyFile.isFile) keyFile.readText().trim() else null
        if (old == key) {
            WarmUpState.append("cache kept (key=$key)")
            return false
        }
        dir.deleteRecursively()
        dir.mkdirs()
        keyFile.writeText(key)
        WarmUpState.append("cache cleared (old=${old ?: "none"} -> new=$key)")
        return true
    }
}