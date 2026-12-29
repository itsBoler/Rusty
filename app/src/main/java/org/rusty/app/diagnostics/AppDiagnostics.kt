package org.rusty.app.diagnostics

import android.content.Context
import android.os.Build
import android.os.StatFs
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.rusty.app.BuildConfig
import org.rusty.app.compilation.BuildOptions
import org.rusty.app.mcp.McpRuntime
import org.rusty.app.projects.BuildCache
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.WarmUpState

/**
 * Shared read-only diagnostics/settings values for the UI and MCP diagnostics tools, so
 * `get_diagnostics_screen` / `get_cache_status` match what the Diagnostics screen shows.
 * No absolute app-private paths and never the MCP token.
 */
object AppDiagnostics {
    data class ToolchainState(
        val androidAbi: String?,
        val toolchainAbi: String?,
        val production: ToolchainManager.Installed?,
        val validation: ToolchainManager.Installed?,
    ) {
        val installed: ToolchainManager.Installed? get() = production ?: validation
    }

    fun toolchainState(context: Context): ToolchainState {
        val androidAbi = Build.SUPPORTED_ABIS.firstOrNull()
        val abi = ToolchainManager.abiFor(androidAbi ?: "")
        val production = abi?.let { ToolchainManager(context.filesDir, it).installedOrNull() }
        val validation = abi?.let {
            ToolchainManager(File(context.filesDir, "validation"), it).installedOrNull()
        }
        return ToolchainState(androidAbi, abi, production, validation)
    }

    fun humanBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = listOf("B", "KB", "MB", "GB")
        var v = bytes.toDouble()
        var i = 0
        while (v >= 1024 && i < units.size - 1) {
            v /= 1024
            i++
        }
        return "%.1f %s".format(v, units[i])
    }

    private fun breakdownJson(b: BuildCache.Breakdown): JSONObject {
        val targets = JSONArray()
        b.projectTargets.forEach { t ->
            targets.put(
                JSONObject()
                    .put("id", t.id)
                    .put("project", t.projectName ?: JSONObject.NULL)
                    .put("path", t.projectPath ?: JSONObject.NULL)
                    .put("orphan", t.orphan)
                    .put("bytes", t.bytes)
                    .put("sizeText", humanBytes(t.bytes)),
            )
        }
        return JSONObject()
            .put("totalBytes", b.totalBytes)
            .put("totalText", humanBytes(b.totalBytes))
            .put("sharedGraphicsBytes", b.sharedBytes)
            .put("sharedGraphicsText", humanBytes(b.sharedBytes))
            .put("standardWarmBytes", b.standardWarmBytes)
            .put("standardWarmText", humanBytes(b.standardWarmBytes))
            .put("projectTargetsBytes", b.projectTargetsBytes)
            .put("projectTargetsText", humanBytes(b.projectTargetsBytes))
            .put("analyzerTargetBytes", b.analyzerBytes)
            .put("analyzerTargetText", humanBytes(b.analyzerBytes))
            .put("validationTargetBytes", b.validationTargetBytes)
            .put("validationTargetText", humanBytes(b.validationTargetBytes))
            .put("cargoRegistryBytes", b.cargoHomeBytes)
            .put("cargoRegistryText", humanBytes(b.cargoHomeBytes))
            .put("validationCargoBytes", b.validationCargoBytes)
            .put("validationCargoText", humanBytes(b.validationCargoBytes))
            .put("projectTargets", targets)
    }

    private fun cacheValues(
        context: Context,
        breakdown: BuildCache.Breakdown = BuildCache.breakdown(context),
    ): JSONObject {
        val installed = toolchainState(context).installed
        val out = JSONObject()
        val size = breakdown.totalBytes
        out.put("storageBreakdown", breakdownJson(breakdown))
        if (installed == null) {
            out.put("rustcVersion", "not installed")
            out.put("cacheKeyDerived", "n/a")
            out.put("cacheKeyStored", "(none)")
            out.put("warmUpPending", false)
            out.put("cacheSizeBytes", size)
            out.put("cacheSizeText", humanBytes(size))
        } else {
            val derived = ProjectBuilder.cacheKey(context, installed)
            val stored = ProjectBuilder.storedKey(context) ?: "(none)"
            val pending = ProjectBuilder.needsWarmUp(context, installed)
            out.put("rustcVersion", installed.rustVersion)
            out.put("cacheKeyDerived", derived)
            out.put("cacheKeyStored", stored)
            out.put("warmUpPending", pending)
            out.put("cacheSizeBytes", size)
            out.put("cacheSizeText", humanBytes(size))
        }
        return out
    }

    private fun cacheDecisionsJson(context: Context): JSONArray {
        val arr = JSONArray()
        DiagnosticsStore.readCacheDecisions(context).forEach { d ->
            arr.put(
                JSONObject()
                    .put("timestampMs", d.timestampMs)
                    .put("time", DiagnosticsStore.formatTime(d.timestampMs))
                    .put("appVersion", d.appVersion)
                    .put("cleared", d.cleared)
                    .put("verdict", DiagnosticsStore.cacheVerdict(d))
                    .put("oldKey", d.oldKey ?: JSONObject.NULL)
                    .put("newKey", d.newKey)
                    .put("reason", d.reason),
            )
        }
        return arr
    }

    private fun lastWarmUpJson(context: Context): Any {
        val w = DiagnosticsStore.readWarmUp(context) ?: return JSONObject.NULL
        return JSONObject()
            .put("timestampMs", w.timestampMs)
            .put("time", DiagnosticsStore.formatTime(w.timestampMs))
            .put("appVersion", w.appVersion)
            .put("ok", w.ok)
            .put("durationMs", w.durationMs)
            .put("compiled", w.compiled)
            .put("fresh", w.fresh)
            .put("detail", w.detail)
            .put("cargoMs", w.cargoMs)
    }

    private fun slowBuildsJson(context: Context): JSONArray {
        val arr = JSONArray()
        DiagnosticsStore.readSlowBuilds(context).forEach { s ->
            arr.put(
                JSONObject()
                    .put("timestampMs", s.timestampMs)
                    .put("time", DiagnosticsStore.formatTime(s.timestampMs))
                    .put("appVersion", s.appVersion)
                    .put("project", s.project)
                    .put("projectKind", s.projectKind)
                    .put("compiled", s.compiled)
                    .put("fresh", s.fresh)
                    .put("durationMs", s.durationMs)
                    .put("cargoMs", s.cargoMs)
                    .put("reason", s.reason)
                    .put("crates", JSONArray(s.crates))
                    .put("dirty", JSONArray(s.dirty))
                    .put("sdkTimes", s.sdkTimes)
                    .put("lockNote", s.lockNote),
            )
        }
        return arr
    }

    private fun exitsJson(context: Context): JSONArray {
        val arr = JSONArray()
        CrashStore.readExits(context).forEach { e ->
            val isCrash = e.importance < 400 && (e.reason.contains("crash") || e.reason == "anr")
            arr.put(
                JSONObject()
                    .put("timestampMs", e.timestampMs)
                    .put("time", DiagnosticsStore.formatTime(e.timestampMs))
                    .put("processName", e.processName)
                    .put("reason", e.reason)
                    .put("label", CrashStore.exitLabel(e))
                    .put("status", e.status)
                    .put("importance", e.importance)
                    .put("description", e.description)
                    .put("isCrash", isCrash),
            )
        }
        return arr
    }

    fun diagnosticsScreen(context: Context): JSONObject {
        val tc = toolchainState(context)
        val breakdown = BuildCache.breakdown(context)
        val cache = cacheValues(context, breakdown)
        return JSONObject()
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("androidAbi", tc.androidAbi ?: JSONObject.NULL)
            .put("templateProfile", ProjectManager.CACHE_PROFILE_KEY)
            .put("rustcVersion", cache.getString("rustcVersion"))
            .put("cacheKeyDerived", cache.getString("cacheKeyDerived"))
            .put("cacheKeyStored", cache.getString("cacheKeyStored"))
            .put("warmUpPending", cache.getBoolean("warmUpPending"))
            .put("cacheSizeBytes", cache.getLong("cacheSizeBytes"))
            .put("cacheSizeText", cache.getString("cacheSizeText"))
            .put("storageBreakdown", breakdownJson(breakdown))
            .put("cacheDirRelative", "rusty/target + rusty/standard-warm + rusty/project-target")
            .put("dependencyLockRelative", "rusty/graphics.lock")
            .put("cacheDecisions", cacheDecisionsJson(context))
            .put("lastWarmUp", lastWarmUpJson(context))
            .put("slowBuilds", slowBuildsJson(context))
            .put("exits", exitsJson(context))
            .put("crashes", CrashStore.readCrashes(context))
            .put(
                "summaryText",
                DiagnosticsStore.summaryText(context) + "\n" + CrashStore.summaryText(context),
            )
    }

    fun cacheStatus(context: Context): JSONObject {
        val breakdown = BuildCache.breakdown(context)
        val cache = cacheValues(context, breakdown)
        return JSONObject()
            .put("cacheKeyDerived", cache.getString("cacheKeyDerived"))
            .put("cacheKeyStored", cache.getString("cacheKeyStored"))
            .put("warmUpPending", cache.getBoolean("warmUpPending"))
            .put("cacheSizeBytes", cache.getLong("cacheSizeBytes"))
            .put("cacheSizeText", cache.getString("cacheSizeText"))
            .put("storageBreakdown", breakdownJson(breakdown))
            .put("warmUpRunning", WarmUpState.running.value)
            .put("warmUpFailed", WarmUpState.failed.value)
            .put(
                "warmUpProgressText",
                WarmUpState.progressText(WarmUpState.compiled.value),
            )
            .put("cacheDecisions", cacheDecisionsJson(context))
            .put("lastWarmUp", lastWarmUpJson(context))
            .put("slowBuilds", slowBuildsJson(context))
    }

    fun lastExits(context: Context): JSONObject = JSONObject()
        .put("exits", exitsJson(context))
        .put("crashes", CrashStore.readCrashes(context))
        .put("summaryText", CrashStore.summaryText(context))

    fun toolchainInfo(context: Context): JSONObject {
        val tc = toolchainState(context)
        val installed = tc.installed
        val prefix = installed?.prefix
        return JSONObject()
            .put("installed", installed != null)
            .put("androidAbi", tc.androidAbi ?: JSONObject.NULL)
            .put("toolchainAbi", tc.toolchainAbi ?: JSONObject.NULL)
            .put("rustVersion", installed?.rustVersion ?: JSONObject.NULL)
            .put("triple", installed?.triple ?: JSONObject.NULL)
            .put(
                "installedSizeBytes",
                tc.production?.let { ToolchainManager(context.filesDir, it.abi).installedSizeBytes() }
                    ?: tc.validation?.let {
                        ToolchainManager(File(context.filesDir, "validation"), it.abi).installedSizeBytes()
                    } ?: 0L,
            )
            .put("productionInstalled", tc.production != null)
            .put("validationInstalled", tc.validation != null)
            .put("rustcPresent", prefix != null && File(prefix, "bin/rustc").isFile)
            .put("cargoPresent", prefix != null && File(prefix, "bin/cargo").isFile)
            .put("sdkPresent", prefix != null && File(prefix, "sdk").isDirectory)
            .put("rustAnalyzerPresent", installed?.hasAnalyzer == true)
            .put("rustSrcPresent", installed?.rustSrcLibrary?.isDirectory == true)
    }

    fun settings(context: Context): JSONObject {
        val tc = toolchainState(context)
        val state = McpRuntime.status.state.value
        val freeBytes = runCatching {
            StatFs(context.filesDir.absolutePath).availableBytes
        }.getOrDefault(0L)
        val breakdown = BuildCache.breakdown(context)
        val cacheBytes = breakdown.totalBytes
        return JSONObject()
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("androidAbi", tc.androidAbi ?: JSONObject.NULL)
            .put("androidSdkInt", Build.VERSION.SDK_INT)
            .put("mcpEnabled", McpRuntime.isEnabled(context))
            .put("mcpServerRunning", state.running)
            .put("mcpPort", state.port ?: JSONObject.NULL)
            .put("mcpFixedPort", state.fixedPort)
            .put("mcpConfiguredPort", McpRuntime.configuredPort(context))
            .put("mcpPortRange", McpRuntime.PORT_RANGE)
            .put("mcpReselected", state.reselected)
            .put("mcpTestMode", McpRuntime.testMode.value)
            .put("toolchainInstalled", tc.installed != null)
            .put("rustVersion", tc.installed?.rustVersion ?: "not installed")
            .put("cacheSizeBytes", cacheBytes)
            .put("cacheSizeText", humanBytes(cacheBytes))
            .put("storageBreakdown", breakdownJson(breakdown))
            .put("freeSpaceBytes", freeBytes)
            .put("freeSpaceText", humanBytes(freeBytes))
            .put("buildJobs", BuildOptions.jobs)
            .put("fingerprintTrace", BuildOptions.fingerprintTrace)
            .put("buildProfile", BuildOptions.profileDir())
            .put("developerBuild", BuildConfig.DEBUG)
    }
}
