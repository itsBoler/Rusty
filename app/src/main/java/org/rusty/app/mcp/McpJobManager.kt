package org.rusty.app.mcp

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONObject
import org.rusty.app.BuildConfig
import org.rusty.app.BuildForeground
import org.rusty.app.benchmark.BenchmarkDefinitions
import org.rusty.app.HeadlessGfxClient
import org.rusty.app.RustyDomain
import org.rusty.app.compilation.BuildResult
import org.rusty.app.compilation.Diagnostic
import org.rusty.app.diagnostics.DiagnosticsStore
import org.rusty.app.diagnostics.SlowBuild
import org.rusty.app.exec.ExecutionController
import org.rusty.app.exec.ExecutionState
import org.rusty.app.projects.BuildCache
import org.rusty.app.projects.CargoToml
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.WarmUp
import org.rusty.app.toolchain.WarmUpState

/**
 * M3a headless build/run job manager. Long work runs on a background coroutine in the
 * main process, registers in the shared busy registry, wraps builds in BuildForeground,
 * cancels user-started UI jobs on conflict (AI priority, non-blocking notice), and
 * exposes paginated logs through [McpJobStore].
 */
class McpJobManager(
    private val context: Context,
    private val domain: RustyDomain,
) {
    private val store = McpJobStore()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val runningJobs = ConcurrentHashMap<String, Job>()
    private val activeExecutions = ConcurrentHashMap<String, ExecutionController>()
    private val activeGfxRuns = ConcurrentHashMap<String, String>()
    private val stopRequested = ConcurrentHashMap.newKeySet<String>()

    private fun toolchain(): ToolchainManager.Installed? {
        val abi = ToolchainManager.abiFor(android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "") ?: return null
        return ToolchainManager(context.filesDir, abi).installedOrNull()
            ?: ToolchainManager(File(context.filesDir, "validation"), abi).installedOrNull()
    }

    private fun project(name: String): ProjectManager.Project =
        domain.projects.list().firstOrNull { it.name == name }
            ?: throw McpToolException("project_not_found", "Project not found: $name")

    private fun requireToolchain() {
        if (toolchain() == null) {
            throw McpToolException(
                "toolchain_not_installed",
                "Rust toolchain is not installed; install it in Rusty Settings and retry.",
            )
        }
    }

    private fun checkNoMcpConflict(project: String?) {
        val activeGlobal = store.activeGlobal()
        val activeProject = project?.let { store.activeForProject(it) }
        val conflict = activeGlobal ?: activeProject
        if (conflict != null) {
            throw McpToolException(
                "project_busy",
                "Another MCP job is active: ${conflict.id} (${conflict.kind})",
                JSONObject().put("jobId", conflict.id).put("active", conflict.kind),
            )
        }
    }

    private fun launchJob(
        kind: String,
        project: String?,
        initialResult: JSONObject? = null,
    ): JSONObject {
        val record = store.create(kind, project)
        if (initialResult != null) store.setResult(record.id, initialResult)
        val job = scope.launch {
            runJob(record.id)
        }
        runningJobs[record.id] = job
        job.invokeOnCompletion { runningJobs.remove(record.id) }
        return JSONObject()
            .put("jobId", record.id)
            .put("kind", kind)
            .put("project", project ?: JSONObject.NULL)
            .put("status", "queued")
    }

    fun startBuild(projectName: String): JSONObject {
        synchronized(lock) {
            project(projectName)
            requireToolchain()
            checkNoMcpConflict(projectName)
            return launchJob("build", projectName)
        }
    }

    fun startRun(projectName: String): JSONObject {
        synchronized(lock) {
            project(projectName)
            requireToolchain()
            checkNoMcpConflict(projectName)
            return launchJob("run", projectName)
        }
    }

    fun startAddDependency(
        projectName: String,
        name: String,
        version: String,
        features: List<String>,
    ): JSONObject {
        synchronized(lock) {
            val p = project(projectName)
            requireToolchain()
            checkNoMcpConflict(projectName)
            val toml = p.cargoToml
            if (!toml.isFile) throw McpToolException("file_not_found", "Cargo.toml not found")
            try {
                // Validate synchronously; the job repeats the write under busy.
                CargoToml.addDependency(toml.readText(), name, version, features)
            } catch (e: CargoToml.Failure) {
                throw McpToolException(e.code, e.message ?: "Invalid dependency")
            }
            val dep = JSONObject().put("name", name).put("version", version).put("features", JSONArray(features))
            return launchJob(
                "add_dependency",
                projectName,
                JSONObject().put("dependency", dep),
            ).put("dependency", dep)
        }
    }

    fun startWarmUp(force: Boolean): JSONObject {
        synchronized(lock) {
            requireToolchain()
            checkNoMcpConflict(null)
            return launchJob("warm_up", null, JSONObject().put("force", force)).put("force", force)
        }
    }

    fun startClearCache(): JSONObject {
        synchronized(lock) {
            checkNoMcpConflict(null)
            return launchJob("clear_build_cache", null)
        }
    }

    fun startBenchmark(ids: List<String>, suite: String, repeats: Int?, waitForIdle: Boolean): JSONObject {
        synchronized(lock) {
            if (ids.any { it in BenchmarkDefinitions.requiresToolchain }) requireToolchain()
            checkNoMcpConflict(null)
            val anyActive = store.activeJobs().firstOrNull()
            if (anyActive != null) {
                throw McpToolException(
                    "project_busy",
                    "Another MCP job is active: ${anyActive.id} (${anyActive.kind})",
                    JSONObject().put("jobId", anyActive.id).put("active", anyActive.kind),
                )
            }
            val request = JSONObject()
                .put("suite", suite)
                .put("requested", JSONArray(ids))
                .put("repeats", repeats ?: JSONObject.NULL)
                .put("waitForIdle", waitForIdle)
            val out = launchJob(
                "benchmark",
                null,
                JSONObject().put("benchmarkRequest", request),
            )
            out.put("benchmarks", JSONArray(ids))
            out.put("suite", suite)
            if (repeats != null) out.put("repeats", repeats)
            out.put("waitForIdle", waitForIdle)
            return out
        }
    }

    fun getJobSnapshot(jobId: String): JSONObject? = store.snapshotJson(jobId, 0, 1, "all")

    fun getLogs(jobId: String, offset: Int, limit: Int, stream: String): JSONObject {
        if (stream !in setOf("all", "stdout", "stderr", "info")) {
            throw McpToolException("invalid_argument", "stream must be all|stdout|stderr|info")
        }
        return store.snapshotJson(jobId, offset, limit, stream)
            ?: throw McpToolException("job_not_found", "Job not found: $jobId")
    }

    fun stop(jobId: String?, project: String?): JSONObject {
        if (jobId.isNullOrBlank() && project.isNullOrBlank()) {
            throw McpToolException("invalid_argument", "Provide jobId or project")
        }
        val job = if (!jobId.isNullOrBlank()) {
            store.get(jobId) ?: throw McpToolException("job_not_found", "Job not found: $jobId")
        } else {
            store.activeForProject(project!!)
                ?: throw McpToolException("no_active_job", "No active MCP job for project $project")
        }
        if (job.status.terminal) {
            return JSONObject()
                .put("jobId", job.id)
                .put("kind", job.kind)
                .put("project", job.project ?: JSONObject.NULL)
                .put("status", job.status.wire)
                .put("stopped", false)
        }
        stopRequested.add(job.id)
        val execution = activeExecutions[job.id]
        val gfxRequest = activeGfxRuns[job.id]
        if (job.kind == "benchmark") {
            if (gfxRequest != null) {
                Thread { runCatching { HeadlessGfxClient.stop(context, gfxRequest) } }.start()
            }
            runningJobs[job.id]?.cancel()
        } else if (execution != null) {
            // Let the run coroutine observe Finished/Failed and flush logs/status.
            runCatching { execution.stop() }
        } else if (gfxRequest != null) {
            Thread { runCatching { HeadlessGfxClient.stop(context, gfxRequest) } }.start()
        } else {
            runningJobs[job.id]?.cancel()
        }
        val deadline = System.currentTimeMillis() + 8_000
        while (!job.status.terminal && System.currentTimeMillis() < deadline) {
            Thread.sleep(40)
        }
        if (!job.status.terminal) {
            runningJobs[job.id]?.cancel()
            val extraEnd = System.currentTimeMillis() + 2_000
            while (!job.status.terminal && System.currentTimeMillis() < extraEnd) Thread.sleep(40)
        }
        return JSONObject()
            .put("jobId", job.id)
            .put("kind", job.kind)
            .put("project", job.project ?: JSONObject.NULL)
            .put("status", job.status.wire)
            .put("stopped", job.status == McpJobStatus.STOPPED || job.status == McpJobStatus.CANCELLED)
    }

    /** Cancel all active jobs when the MCP service is disabled/destroyed. */
    fun cancelAll() {
        for (job in store.activeJobs()) {
            stopRequested.add(job.id)
            activeExecutions[job.id]?.let { runCatching { it.stop() } }
            activeGfxRuns[job.id]?.let { rid ->
                Thread { runCatching { HeadlessGfxClient.stop(context, rid) } }.start()
            }
            runningJobs[job.id]?.cancel()
        }
    }

    private suspend fun runJob(jobId: String) {
        val job = store.get(jobId) ?: return
        var busyHandle: org.rusty.app.projects.ProjectBusyRegistry.Handle? = null
        try {
            // AI priority: stop a user-started build/run and post a non-blocking notice.
            val ui = domain.uiRunner
            if (ui != null && ui.activeInfo() != null) {
                val stopped = ui.cancelForAi()
                if (stopped != null) {
                    val (project, kind) = stopped
                    val notice = "AI stopped your $kind on $project to run ${job.kind}" +
                        (job.project?.let { " on $it" } ?: "")
                    domain.postAiNotice(notice)
                    appendJobLine(jobId, "info", notice)
                }
            }
            val busyKey = job.project ?: CACHE_BUSY_KEY
            val kind = when (job.kind) {
                "run", "build", "add_dependency" -> "build"
                "warm_up" -> "warm_up"
                "benchmark" -> "benchmark"
                else -> job.kind
            }
            busyHandle = domain.busy.acquire(busyKey, kind)
            if (busyHandle == null) {
                val active = domain.busy.kindOf(busyKey) ?: "active"
                store.markTerminal(
                    jobId,
                    McpJobStatus.FAILED,
                    error = McpJobError("project_busy", "Project is busy ($active); stop it first"),
                )
                return
            }
            store.markRunning(jobId)
            when (job.kind) {
                "build" -> runBuildJob(jobId, busyHandle)
                "run" -> {
                    val p = project(job.project ?: "")
                    if (p.kind == ProjectManager.Kind.Graphics) runGraphicsJob(jobId, busyHandle)
                    else runTerminalJob(jobId, busyHandle)
                }
                "add_dependency" -> runAddDependencyJob(jobId, busyHandle)
                "warm_up" -> runWarmUpJob(jobId)
                "clear_build_cache" -> runClearCacheJob(jobId)
                "benchmark" -> runBenchmarkJob(jobId)
                else -> store.markTerminal(
                    jobId,
                    McpJobStatus.FAILED,
                    error = McpJobError("unknown_job_kind", "Unknown job kind: ${job.kind}"),
                )
            }
        } catch (e: CancellationException) {
            val status = if (job.kind == "run" && job.id in stopRequested) {
                McpJobStatus.STOPPED
            } else {
                McpJobStatus.CANCELLED
            }
            appendJobLine(jobId, "info", "Job ${status.wire}")
            store.markTerminal(
                jobId,
                status,
                error = McpJobError(status.wire, "Job ${status.wire}"),
            )
            throw e
        } catch (t: Throwable) {
            appendJobLine(jobId, "info", "Job failed: ${t.message ?: t.javaClass.simpleName}")
            store.markTerminal(
                jobId,
                McpJobStatus.FAILED,
                error = McpJobError("internal_error", t.message ?: t.javaClass.simpleName),
            )
        } finally {
            activeExecutions.remove(jobId)
            activeGfxRuns.remove(jobId)
            stopRequested.remove(jobId)
            busyHandle?.let { domain.busy.release(it) }
        }
    }

    private fun appendJobLine(jobId: String, stream: String, text: String, project: ProjectManager.Project? = null) {
        store.appendLine(jobId, stream, text)
        val projectName = project?.name ?: store.get(jobId)?.project
        domain.aiLog.append(projectName, stream, text)
    }

    private fun appendSanitized(jobId: String, stream: String, line: String, project: ProjectManager.Project?) {
        appendJobLine(jobId, stream, sanitizeLog(line, project), project)
    }

    @Volatile
    private var toolchainPrefixCache: String? = null

    private val tokenText: String by lazy {
        runCatching {
            val f = McpTokenStore.tokenFile(context)
            if (f.isFile) f.readText().trim() else ""
        }.getOrDefault("")
    }

    private fun toolchainPrefix(): String? {
        toolchainPrefixCache?.let { return it }
        val p = toolchain()?.prefix?.absolutePath
        if (p != null) toolchainPrefixCache = p
        return p
    }

    private fun sanitizeLog(text: String, project: ProjectManager.Project?): String {
        var s = text
        val projectDir = project?.dir?.absolutePath
        if (!projectDir.isNullOrEmpty()) {
            s = s.replace("$projectDir/", "").replace(projectDir, "")
        }
        val filesDir = context.filesDir.absolutePath
        s = s.replace("$filesDir/", "<app>/").replace(filesDir, "<app>")
        toolchainPrefix()?.let { tc ->
            s = s.replace("$tc/", "<toolchain>/").replace(tc, "<toolchain>")
        }
        val nativeDir = context.applicationInfo.nativeLibraryDir
        s = s.replace("$nativeDir/", "<native>/").replace(nativeDir, "<native>")
        val cargoHome = File(context.filesDir, "rusty/cargo").absolutePath
        s = s.replace("$cargoHome/", "<cargo>/").replace(cargoHome, "<cargo>")
        if (tokenText.isNotEmpty()) s = s.replace(tokenText, "<token>")
        return s
    }

    private suspend fun executeBuild(
        jobId: String,
        project: ProjectManager.Project,
    ): BuildResult {
        val tc = toolchain()
            ?: throw McpToolException("toolchain_not_installed", "Rust toolchain is not installed; install it in Rusty Settings and retry.")
        val onLine: (String, String) -> Unit = { stream, line ->
            appendSanitized(jobId, stream, line, project)
        }
        return if (project.kind == ProjectManager.Kind.Graphics) {
            ProjectBuilder.prepareGraphics(context, tc, project)
            val needed = ProjectBuilder.needsWarmUp(context, tc)
            if (needed) {
                appendJobLine(jobId, "info", "Preparing graphics cache (warm-up)…", project)
                WarmUp.runNow(
                    context,
                    tc,
                    force = false,
                    ignoreBattery = true,
                    onLine = onLine,
                )
            } else if (WarmUpState.running.value) {
                appendJobLine(jobId, "info", "Waiting for warm-up…", project)
                WarmUp.awaitIdle()
            }
            runInterruptible(Dispatchers.IO) {
                ProjectBuilder.build(context, tc, project, onLine = onLine)
            }
        } else {
            runInterruptible(Dispatchers.IO) {
                ProjectBuilder.build(
                    context,
                    tc,
                    project,
                    manageCache = false,
                    onLine = onLine,
                )
            }
        }
    }

    private fun diagnosticsJson(project: ProjectManager.Project, diagnostics: List<Diagnostic>): List<JSONObject> =
        diagnostics.map { d ->
            val file = d.file?.let { raw ->
                domain.projects.diagnosticPath(project, raw) ?: sanitizeLog(raw, project)
            }
            JSONObject()
                .put("level", d.level)
                .put("message", d.message)
                .put("code", d.code ?: JSONObject.NULL)
                .put("file", file ?: JSONObject.NULL)
                .put("line", d.line ?: JSONObject.NULL)
                .put("column", d.column ?: JSONObject.NULL)
                .put("endLine", d.endLine ?: JSONObject.NULL)
                .put("endColumn", d.endColumn ?: JSONObject.NULL)
        }

    private fun appendBuildSummaryLines(jobId: String, project: ProjectManager.Project, result: BuildResult) {
        listOf(result.cacheLine, result.lockLine, result.phaseTiming)
            .filter { it.isNotBlank() }
            .forEach { appendSanitized(jobId, "info", it, project) }
    }

    private fun recordSlowBuild(project: ProjectManager.Project, result: BuildResult, startedAt: Long, reason: String) {
        val sdkCrates = WarmUp.sdkCrates()
        val sdkTimes = sdkCrates
            .mapNotNull { name -> result.crateMillis[name]?.let { "$name=${it}ms" } }
            .joinToString(",")
        val sdkRebuilt = result.compiledCrates.any { it in sdkCrates }
        if (result.compiled <= WarmUp.SLOW_BUILD_CRATES && !sdkRebuilt) return
        DiagnosticsStore.appendSlowBuild(
            context,
            SlowBuild(
                timestampMs = System.currentTimeMillis(),
                appVersion = BuildConfig.VERSION_NAME,
                project = project.name,
                projectKind = project.kind.name.lowercase(),
                lockNote = if (project.kind == ProjectManager.Kind.Graphics) {
                    ProjectBuilder.lockNote(context, project)
                } else "",
                compiled = result.compiled,
                fresh = result.fresh,
                durationMs = System.currentTimeMillis() - startedAt,
                cargoMs = result.cargoMs,
                reason = reason,
                crates = result.compiledCrateIds.ifEmpty { result.compiledCrates },
                dirty = result.fingerprintDirty,
                sdkTimes = sdkTimes,
            ),
        )
    }

    private fun buildSummary(project: ProjectManager.Project, result: BuildResult): McpJobBuildSummary =
        McpJobBuildSummary(
            success = result.success,
            compiled = result.compiled,
            fresh = result.fresh,
            compiledCrates = result.compiledCrates,
            cargoMs = result.cargoMs,
            exitCode = result.exitCode,
            diagnostics = diagnosticsJson(project, result.diagnostics),
        )

    private suspend fun runBuildJob(jobId: String, busyHandle: org.rusty.app.projects.ProjectBusyRegistry.Handle) {
        val job = store.get(jobId) ?: return
        val project = project(job.project ?: return)
        val started = System.currentTimeMillis()
        BuildForeground.start(context, "AI building ${project.name}…")
        val result = try {
            executeBuild(jobId, project)
        } finally {
            BuildForeground.stop(context)
        }
        appendBuildSummaryLines(jobId, project, result)
        recordSlowBuild(project, result, started, "MCP build")
        val summary = buildSummary(project, result)
        if (result.success) {
            store.markTerminal(jobId, McpJobStatus.SUCCEEDED, build = summary)
        } else {
            store.markTerminal(
                jobId,
                McpJobStatus.FAILED,
                build = summary,
                error = McpJobError("build_failed", "Build failed"),
            )
        }
    }

    private class LineAssembler(private val onLine: (String) -> Unit) {
        private val sb = StringBuilder()

        @Synchronized
        fun append(chunk: String) {
            sb.append(chunk)
            while (true) {
                val idx = sb.indexOf("\n")
                if (idx < 0) break
                var line = sb.substring(0, idx)
                if (line.endsWith("\r")) line = line.dropLast(1)
                onLine(line)
                sb.delete(0, idx + 1)
            }
            if (sb.length > 64 * 1024) {
                onLine(sb.toString())
                sb.setLength(0)
            }
        }

        @Synchronized
        fun flush() {
            if (sb.isNotEmpty()) {
                onLine(sb.toString())
                sb.setLength(0)
            }
        }
    }

    private suspend fun runTerminalJob(jobId: String, busyHandle: org.rusty.app.projects.ProjectBusyRegistry.Handle) {
        val job = store.get(jobId) ?: return
        val project = project(job.project ?: return)
        val started = System.currentTimeMillis()
        BuildForeground.start(context, "AI building ${project.name}…")
        val result = try {
            executeBuild(jobId, project)
        } finally {
            BuildForeground.stop(context)
        }
        appendBuildSummaryLines(jobId, project, result)
        recordSlowBuild(project, result, started, "MCP run build")
        val build = buildSummary(project, result)
        if (!result.success) {
            store.markTerminal(
                jobId,
                McpJobStatus.FAILED,
                build = build,
                error = McpJobError("build_failed", "Build failed"),
            )
            return
        }
        val so = result.sharedLibrary
        if (so == null) {
            store.markTerminal(
                jobId,
                McpJobStatus.FAILED,
                build = build,
                error = McpJobError("no_library", "No shared library produced"),
            )
            return
        }
        appendJobLine(jobId, "info", "Build succeeded; running program…", project)
        val runtime = File(context.applicationInfo.nativeLibraryDir, "librusty_runtime.so")
        val assembler = LineAssembler { line -> appendSanitized(jobId, "stdout", line, project) }
        val controller = ExecutionController(
            runtimeLib = runtime,
            sampleLib = so,
            onOutput = { chunk -> assembler.append(chunk) },
            projectDir = project.dir,
        )
        activeExecutions[jobId] = controller
        val runStarted = System.currentTimeMillis()
        controller.run(so)
        // stop() can race with the launch window between registering the controller and
        // the process actually starting; honor a stop request as soon as it's running.
        if (jobId in stopRequested) runCatching { controller.stop() }
        domain.busy.setKind(busyHandle, "terminal")
        val state = try {
            controller.state.first {
                it is ExecutionState.Finished || it is ExecutionState.Failed
            }
        } catch (e: CancellationException) {
            // cancelAll()/service shutdown cancelled the job while the program was running.
            runCatching { controller.stop() }
            throw e
        }
        assembler.flush()
        val runMs = System.currentTimeMillis() - runStarted
        val stopped = jobId in stopRequested
        val exitCode = (state as? ExecutionState.Finished)?.exitCode
        val outcome = when {
            stopped -> "stopped by user"
            state is ExecutionState.Failed -> "Failed: ${state.message}"
            exitCode == 0 -> "Finished"
            exitCode != null -> "Exited with code $exitCode"
            else -> "Failed"
        }
        val runSummary = McpJobRunSummary(exitCode, outcome, runMs)
        val status = when {
            stopped -> McpJobStatus.STOPPED
            state is ExecutionState.Finished && state.isSuccess -> McpJobStatus.SUCCEEDED
            else -> McpJobStatus.FAILED
        }
        store.markTerminal(
            jobId,
            status,
            build = build,
            run = runSummary,
            error = if (status == McpJobStatus.FAILED) {
                McpJobError("run_failed", "Program $outcome")
            } else if (status == McpJobStatus.STOPPED) {
                McpJobError("stopped", "Program stopped by user")
            } else null,
        )
    }

    private suspend fun runGraphicsJob(jobId: String, busyHandle: org.rusty.app.projects.ProjectBusyRegistry.Handle) {
        val job = store.get(jobId) ?: return
        val project = project(job.project ?: return)
        val started = System.currentTimeMillis()
        BuildForeground.start(context, "AI building ${project.name}…")
        val result = try {
            executeBuild(jobId, project)
        } finally {
            BuildForeground.stop(context)
        }
        appendBuildSummaryLines(jobId, project, result)
        recordSlowBuild(project, result, started, "MCP headless graphics run build")
        val build = buildSummary(project, result)
        if (!result.success) {
            store.markTerminal(
                jobId, McpJobStatus.FAILED, build = build,
                error = McpJobError("build_failed", "Build failed"),
            )
            return
        }
        val so = result.sharedLibrary
        if (so == null) {
            store.markTerminal(
                jobId, McpJobStatus.FAILED, build = build,
                error = McpJobError("no_library", "No shared library produced"),
            )
            return
        }
        domain.busy.setKind(busyHandle, "graphics-run")
        val requestId = "run-$jobId-${System.currentTimeMillis()}"
        activeGfxRuns[jobId] = requestId
        val dir = File(context.filesDir, "mcp/gfx/$requestId").apply { mkdirs() }
        val payload = JSONObject()
            .put("requestId", requestId)
            .put("mode", "run")
            .put("project", project.name)
            .put("program", so.absolutePath)
            .put("width", 640)
            .put("height", 480)
            .put("measurementWindowMs", 3000)
            .put("resultPath", File(dir, "result.txt").absolutePath)
            .put("statsPath", File(dir, "stats.json").absolutePath)
        appendJobLine(jobId, "info", "Build succeeded; running graphics headless (:gfxshot 640x480)…", project)
        val runStarted = System.currentTimeMillis()
        val resp = HeadlessGfxClient.request(context, payload, 24L * 3600 * 1000)
        activeGfxRuns.remove(jobId)
        val runMs = System.currentTimeMillis() - runStarted
        val outcome = resp.optString("outcome").ifEmpty {
            if (resp.optBoolean("ok")) "finished" else "${resp.optString("code")}: ${resp.optString("message")}"
        }
        val failed = !resp.optBoolean("ok") || resp.optBoolean("failed") ||
            outcome.startsWith("program panicked") || outcome.startsWith("program crashed") ||
            outcome.startsWith("wgpu init failed") || outcome.startsWith("no host window")
        val stopped = jobId in stopRequested || outcome.startsWith("stopped by user") ||
            resp.optString("state") == "stopped"
        val status = when {
            stopped -> McpJobStatus.STOPPED
            failed -> McpJobStatus.FAILED
            else -> McpJobStatus.SUCCEEDED
        }
        val errorCode = when {
            stopped -> "stopped"
            outcome.startsWith("program panicked") -> "program_panicked"
            outcome.startsWith("program crashed") -> "program_crashed"
            outcome.startsWith("wgpu init failed") -> "gfx_init_failed"
            !resp.optBoolean("ok") -> resp.optString("code").ifEmpty { "run_failed" }
            failed -> "run_failed"
            else -> null
        }
        val extra = JSONObject()
        resp.optJSONObject("stats")?.let { extra.put("frameStats", it) }
        appendJobLine(jobId, "info", "Headless graphics outcome: $outcome", project)
        store.markTerminal(
            jobId,
            status,
            build = build,
            run = McpJobRunSummary(null, outcome, runMs),
            error = if (status == McpJobStatus.SUCCEEDED) null else McpJobError(
                errorCode ?: "run_failed",
                if (stopped) "Graphics program stopped by user" else "Graphics program $outcome",
            ),
            result = extra,
        )
    }

    private suspend fun runBenchmarkJob(jobId: String) {
        val job = store.get(jobId) ?: return
        val request = job.result?.optJSONObject("benchmarkRequest")
        if (request == null) {
            store.markTerminal(
                jobId,
                McpJobStatus.FAILED,
                error = McpJobError("invalid_argument", "Missing benchmark request"),
            )
            return
        }
        val runner = McpBenchmarkRunner(
            context = context,
            domain = domain,
            appendInfo = { line -> appendSanitized(jobId, "info", line, null) },
            trackGfx = { rid -> activeGfxRuns[jobId] = rid },
            untrackGfx = { activeGfxRuns.remove(jobId) },
            hasOtherMcpJob = { store.activeJobs().any { it.id != jobId } },
        )
        try {
            val benchmark = runner.run(jobId, request)
            store.markTerminal(
                jobId,
                McpJobStatus.SUCCEEDED,
                result = JSONObject().put("benchmark", benchmark),
            )
        } catch (e: BenchmarkFailure) {
            appendJobLine(jobId, "info", "Benchmark failed: ${e.message}")
            store.markTerminal(
                jobId,
                McpJobStatus.FAILED,
                result = JSONObject().put(
                    "benchmark",
                    JSONObject()
                        .put("suite", request.optString("suite", "all"))
                        .put("requested", request.optJSONArray("requested") ?: JSONArray())
                        .put("results", JSONArray())
                        .put("allClean", false)
                        .put("error", e.code + ": " + (e.message ?: e.code)),
                ),
                error = McpJobError(e.code, e.message ?: e.code),
            )
        }
    }

    private suspend fun runAddDependencyJob(jobId: String, busyHandle: org.rusty.app.projects.ProjectBusyRegistry.Handle) {
        val job = store.get(jobId) ?: return
        val project = project(job.project ?: return)
        val extra = job.result
        val depName = extra?.optJSONObject("dependency")?.optString("name").orEmpty()
        val depVersion = extra?.optJSONObject("dependency")?.optString("version").orEmpty().ifEmpty { "*" }
        val depFeatures = extra?.optJSONObject("dependency")?.optJSONArray("features")?.let { arr ->
            (0 until arr.length()).map { arr.getString(it) }
        } ?: emptyList()
        val toml = project.cargoToml
        val updated = try {
            CargoToml.addDependency(toml.readText(), depName, depVersion, depFeatures)
        } catch (e: CargoToml.Failure) {
            store.markTerminal(
                jobId,
                McpJobStatus.FAILED,
                error = McpJobError(e.code, e.message ?: "Invalid dependency"),
            )
            return
        }
        domain.projects.writeFile(project, "Cargo.toml", updated)
        appendJobLine(jobId, "info", "Added dependency $depName = \"$depVersion\"" + if (depFeatures.isNotEmpty()) " features=$depFeatures" else "", project)
        val started = System.currentTimeMillis()
        BuildForeground.start(context, "AI building ${project.name}…")
        val result = try {
            executeBuild(jobId, project)
        } finally {
            BuildForeground.stop(context)
        }
        appendBuildSummaryLines(jobId, project, result)
        recordSlowBuild(project, result, started, "MCP add_dependency build")
        val summary = buildSummary(project, result)
        val resultExtra = JSONObject().put(
            "dependency",
            JSONObject().put("name", depName).put("version", depVersion).put("features", JSONArray(depFeatures)),
        )
        if (result.success) {
            store.markTerminal(jobId, McpJobStatus.SUCCEEDED, build = summary, result = resultExtra)
        } else {
            store.markTerminal(
                jobId,
                McpJobStatus.FAILED,
                build = summary,
                error = McpJobError("build_failed", "Build failed after adding dependency"),
                result = resultExtra,
            )
        }
    }

    private suspend fun runWarmUpJob(jobId: String) {
        val tc = toolchain()
            ?: throw McpToolException("toolchain_not_installed", "Rust toolchain is not installed; install it in Rusty Settings and retry.")
        val job = store.get(jobId)
        val force = job?.result?.optBoolean("force", false) ?: false
        // startWarmUp stores force in the initial result snapshot if present; fall back to false.
        val started = System.currentTimeMillis()
        val ok = WarmUp.runNow(
            context,
            tc,
            force = force,
            ignoreBattery = true,
            onLine = { stream, line -> appendSanitized(jobId, stream, line, null) },
        )
        val duration = System.currentTimeMillis() - started
        val extra = JSONObject().put("ok", ok).put("durationMs", duration)
        if (ok) {
            store.markTerminal(jobId, McpJobStatus.SUCCEEDED, result = extra)
        } else {
            store.markTerminal(
                jobId,
                McpJobStatus.FAILED,
                error = McpJobError("warm_up_failed", "Warm-up failed"),
                result = extra,
            )
        }
    }

    private suspend fun runClearCacheJob(jobId: String) {
        val beforeBreakdown = BuildCache.breakdown(context)
        val before = beforeBreakdown.totalBytes
        val oldKey = ProjectBuilder.storedKey(context)
        val tc = toolchain()
        val derived = tc?.let { runCatching { ProjectBuilder.cacheKey(context, it) }.getOrNull() }
        runInterruptible(Dispatchers.IO) { BuildCache.clearAll(context.filesDir) }
        DiagnosticsStore.appendCacheDecision(
            context,
            cleared = true,
            oldKey = oldKey,
            newKey = derived ?: oldKey ?: "none",
            reason = "cleared by MCP",
        )
        val after = BuildCache.cacheSizeBytes(context)
        appendJobLine(
            jobId,
            "info",
            "Cleared all build folders (shared, standard warm, project targets, analyzer/validation): " +
                "$before bytes -> $after bytes",
        )
        val extra = JSONObject()
            .put("clearedBytes", before)
            .put("storedKeyBefore", oldKey ?: JSONObject.NULL)
            .put("cacheSizeAfter", after)
        store.markTerminal(jobId, McpJobStatus.SUCCEEDED, result = extra)
    }

    companion object {
        const val CACHE_BUSY_KEY = "__rusty_cache__"
    }
}
