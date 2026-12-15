package org.rusty.app.toolchain

import android.content.Context
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.rusty.app.BuildConfig
import org.rusty.app.diagnostics.DiagnosticsStore
import org.rusty.app.diagnostics.SlowBuild
import org.rusty.app.diagnostics.WarmUpRecord
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.projects.ProjectManager

/**
 * Background warm-up that primes the shared build cache via the normal project build
 * path (same cache key/profile/lock). Runs after a toolchain install or an app update
 * that changes the SDK, and after the cache is cleared, so the first real project does
 * not have to compile wgpu from scratch.
 *
 * All warm-ups are serialized by [mutex]; [runNow] runs inline (callers wait for it) and
 * [run] launches in the background. [WarmUpState.running] is true while either is
 * running or waiting, so the UI can show progress and a user build can wait.
 */
object WarmUp {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    /** Start a warm-up in the background (no-op if one is already running). */
    fun run(context: Context, toolchain: ToolchainManager.Installed) {
        WarmUpState.begin()
        scope.launch {
            try {
                mutex.withLock { doWarmUp(context, toolchain, force = false, ignoreBattery = false) }
            } finally {
                WarmUpState.end()
            }
        }
    }

    /**
     * Run the warm-up inline on the caller's IO coroutine and wait for it. Used by a
     * graphics build after a cache invalidation so the user does not pay for the cold
     * build. Returns true when the cache is ready.
     */
    suspend fun runNow(
        context: Context,
        toolchain: ToolchainManager.Installed,
        force: Boolean = false,
        ignoreBattery: Boolean = false,
    ): Boolean {
        WarmUpState.begin()
        return try {
            mutex.withLock { doWarmUp(context, toolchain, force, ignoreBattery) }
        } finally {
            WarmUpState.end()
        }
    }

    /** Suspend until no warm-up is running or waiting. */
    suspend fun awaitIdle() {
        WarmUpState.running.first { !it }
    }

    private suspend fun doWarmUp(
        context: Context,
        toolchain: ToolchainManager.Installed,
        force: Boolean,
        ignoreBattery: Boolean,
    ): Boolean {
        // Always bring the SDK current first: even if the warm-up is skipped, user builds
        // must compile against the SDK shipped with this app version.
        val sdk = File(toolchain.prefix, "sdk")
        val manager = ProjectManager(File(File(context.filesDir, "rusty/warmup"), "projects"))
        val project = manager.list().firstOrNull()
            ?: manager.create("warmup", ProjectManager.Template.GraphicsTriangle, sdk)
        ProjectBuilder.prepareGraphics(context, toolchain, project)

        val needed = force || ProjectBuilder.needsWarmUp(context, toolchain)
        // Record the kept/cleared decision even when nothing needs building.
        val cache = ProjectBuilder.ensureCacheKey(context, toolchain)
        if (!needed && !cache.changed) {
            WarmUpState.append("warm-up not needed (cache ready)")
            return true
        }
        if (!ignoreBattery && !batteryOk(context)) {
            WarmUpState.append("warm-up skipped (battery low, not charging)")
            return false
        }
        if (force) {
            DiagnosticsStore.appendCacheDecision(
                context,
                cleared = false,
                oldKey = cache.key,
                newKey = cache.key,
                reason = "retry warm-up requested",
            )
        }

        val startedAt = System.currentTimeMillis()
        WarmUpState.setFailed(false)
        WarmUpState.setCompiled(0)
        WarmUpState.append("warm-up start")
        return try {
            val result = ProjectBuilder.build(
                context,
                toolchain,
                project,
                onCompiling = { n -> WarmUpState.setCompiled(n) },
                captureFingerprint = true,
            )
            val wall = System.currentTimeMillis() - startedAt
            DiagnosticsStore.appendWarmUp(
                context,
                WarmUpRecord(
                    timestampMs = System.currentTimeMillis(),
                    appVersion = BuildConfig.VERSION_NAME,
                    ok = result.success,
                    durationMs = wall,
                    compiled = result.compiled,
                    fresh = result.fresh,
                    detail = "compiled=${result.compiled} fresh=${result.fresh}",
                    cargoMs = result.cargoMs,
                ),
            )
            if (result.compiled > SLOW_BUILD_CRATES) {
                DiagnosticsStore.appendSlowBuild(
                    context,
                    SlowBuild(
                        timestampMs = System.currentTimeMillis(),
                        appVersion = BuildConfig.VERSION_NAME,
                        project = "warmup",
                        compiled = result.compiled,
                        fresh = result.fresh,
                        durationMs = wall,
                        cargoMs = result.cargoMs,
                        reason = if (cache.changed) "warm-up after cache change" else "warm-up rebuild",
                        crates = result.compiledCrates,
                        dirty = result.fingerprintDirty,
                    ),
                )
            }
            WarmUpState.append(
                "warm-up ${if (result.success) "ok" else "FAILED"}: wall ${wall}ms, " +
                    "cargo ${result.cargoMs}ms, compiled=${result.compiled}, fresh=${result.fresh}",
            )
            WarmUpState.setFailed(!result.success)
            result.success
        } catch (e: Exception) {
            WarmUpState.append("warm-up error: ${e.message}")
            WarmUpState.setFailed(true)
            false
        }
    }

    /** Any build compiling more than this many crates is recorded for diagnostics. */
    const val SLOW_BUILD_CRATES = 5

    private fun batteryOk(context: Context): Boolean {
        val bm = context.getSystemService(android.os.BatteryManager::class.java) ?: return true
        val capacity = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (capacity in 0..19) return bm.isCharging
        return true
    }
}