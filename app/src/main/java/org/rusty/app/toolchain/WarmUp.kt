package org.rusty.app.toolchain

import android.content.Context
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.rusty.app.BuildConfig
import org.rusty.app.BuildForeground
import org.rusty.app.compilation.BuildOptions
import org.rusty.app.diagnostics.DiagnosticsStore
import org.rusty.app.diagnostics.SlowBuild
import org.rusty.app.diagnostics.WarmUpRecord
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.projects.ProjectManager

/**
 * Background warm-up that primes the shared build cache via the normal project build
 * path (same cache key/profile/lock). Runs after a toolchain install or an app update
 * that changes the SDK, and after the cache is cleared.
 *
 * Completion is tracked by [ProjectBuilder.needsWarmUp] (a marker written only after a
 * successful build), so nothing here can make a pending warm-up look satisfied. All work
 * runs on [Dispatchers.IO]; [runNow] is used by callers that must wait.
 */
object WarmUp {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    /** Any build compiling more than this many crates is recorded for diagnostics. */
    const val SLOW_BUILD_CRATES = 5

    private val SDK_CRATES = listOf("rusty-abi", "rusty-wrapper", "rusty")

    /** The three vendored SDK crates whose recompiles are always worth recording. */
    fun sdkCrates(): List<String> = SDK_CRATES

    /**
     * Start a warm-up in the background (serialized with any other warm-up). This lives
     * on the process-level scope, so leaving Settings/Diagnostics never cancels it.
     */
    fun run(
        context: Context,
        toolchain: ToolchainManager.Installed,
        force: Boolean = false,
        ignoreBattery: Boolean = false,
        preWork: (suspend () -> Unit)? = null,
    ) {
        WarmUpState.begin()
        scope.launch {
            try {
                mutex.withLock {
                    preWork?.invoke()
                    doWarmUp(context, toolchain, force = force, ignoreBattery = ignoreBattery, onLine = null)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                WarmUpState.append("warm-up error: ${t.message}")
                WarmUpState.setFailed(true)
            } finally {
                WarmUpState.end()
            }
        }
    }

    /**
     * Run the warm-up inline on [Dispatchers.IO] and wait for it. Used by a graphics build
     * after a cache invalidation, and by the Diagnostics Retry action, so neither the user
     * nor the UI thread pays for a cold build.
     */
    suspend fun runNow(
        context: Context,
        toolchain: ToolchainManager.Installed,
        force: Boolean = false,
        ignoreBattery: Boolean = false,
        onLine: ((String, String) -> Unit)? = null,
    ): Boolean {
        WarmUpState.begin()
        return try {
            withContext(Dispatchers.IO) {
                mutex.withLock { doWarmUp(context, toolchain, force, ignoreBattery, onLine) }
            }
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
        onLine: ((String, String) -> Unit)?,
    ): Boolean {
        // Always bring the SDK current first: user builds must compile against this app's SDK.
        val sdk = File(toolchain.prefix, "sdk")
        val manager = ProjectManager(File(File(context.filesDir, "rusty/warmup"), "projects"))
        val project = manager.list().firstOrNull()
            ?: manager.create("warmup", ProjectManager.Template.GraphicsTriangle, sdk)
        // The warm-up project persists across toolchain reinstalls/imports. Keep its
        // manifest pointing at the active toolchain's SDK path so a stale path (removed
        // production toolchain or validation import) never breaks warm-up resolution.
        val wantManifest = ProjectManager.graphicsCargoToml(project.name, sdk)
        if (!project.cargoToml.isFile || project.cargoToml.readText() != wantManifest) {
            project.cargoToml.writeText(wantManifest)
        }
        ProjectBuilder.prepareGraphics(context, toolchain, project)

        val needed = force || ProjectBuilder.needsWarmUp(context, toolchain)
        if (!needed) {
            // Record the kept decision, but never treat this as completion.
            ProjectBuilder.ensureCacheKey(context, toolchain)
            WarmUpState.setFailed(false)
            WarmUpState.append("warm-up not needed (cache ready)")
            return true
        }
        // Battery check happens BEFORE any state is written, so a skipped warm-up stays
        // pending and is retried (a user build runs with ignoreBattery = true).
        if (!ignoreBattery && !batteryOk(context)) {
            WarmUpState.append("warm-up skipped (battery low, not charging)")
            return false
        }
        val cache = ProjectBuilder.ensureCacheKey(context, toolchain)
        if (force) {
            DiagnosticsStore.appendCacheDecision(
                context, cleared = false, oldKey = cache.key, newKey = cache.key,
                reason = "retry warm-up requested",
            )
        }

        val startedAt = System.currentTimeMillis()
        WarmUpState.setFailed(false)
        WarmUpState.setCompiled(0)
        WarmUpState.append("warm-up start")
        BuildForeground.start(context, "Preparing graphics…")
        return try {
            val result = runInterruptible(Dispatchers.IO) {
                ProjectBuilder.build(
                    context,
                    toolchain,
                    project,
                    onCompiling = { n -> WarmUpState.setCompiled(n) },
                    // Trace capture is debug-only (off in release) and bounded even when on.
                    captureFingerprint = BuildConfig.DEBUG && BuildOptions.fingerprintTrace,
                    onLine = onLine,
                )
            }
            val wall = System.currentTimeMillis() - startedAt
            WarmUpState.setExpected(result.compiled + result.fresh)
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
            val sdkTimes = SDK_CRATES
                .mapNotNull { name -> result.crateMillis[name]?.let { "$name=${it}ms" } }
                .joinToString(",")
            val sdkRebuilt = result.compiledCrates.any { it in SDK_CRATES }
            if (result.compiled > SLOW_BUILD_CRATES || sdkRebuilt) {
                DiagnosticsStore.appendSlowBuild(
                    context,
                    SlowBuild(
                        timestampMs = System.currentTimeMillis(),
                        appVersion = BuildConfig.VERSION_NAME,
                        project = "warmup",
                        projectKind = "graphics",
                        lockNote = ProjectBuilder.lockNote(context, project),
                        compiled = result.compiled,
                        fresh = result.fresh,
                        durationMs = wall,
                        cargoMs = result.cargoMs,
                        reason = when {
                            !result.success -> "warm-up FAILED"
                            cache.changed -> "warm-up after cache change"
                            else -> "warm-up rebuild"
                        },
                        crates = result.compiledCrateIds.ifEmpty { result.compiledCrates },
                        dirty = result.fingerprintDirty,
                        sdkTimes = sdkTimes,
                    ),
                )
            }
            WarmUpState.append(
                "warm-up ${if (result.success) "ok" else "FAILED"}: wall ${wall}ms, " +
                    "cargo ${result.cargoMs}ms, compiled=${result.compiled}, fresh=${result.fresh}" +
                    if (sdkTimes.isNotEmpty()) ", $sdkTimes" else "",
            )
            WarmUpState.setFailed(!result.success)
            result.success
        } catch (e: CancellationException) {
            WarmUpState.append("warm-up cancelled")
            throw e
        } catch (e: Exception) {
            WarmUpState.append("warm-up error: ${e.message}")
            WarmUpState.setFailed(true)
            false
        } finally {
            BuildForeground.stop(context)
        }
    }

    private fun batteryOk(context: Context): Boolean {
        val bm = context.getSystemService(android.os.BatteryManager::class.java) ?: return true
        val capacity = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (capacity in 0..19) return bm.isCharging
        return true
    }
}