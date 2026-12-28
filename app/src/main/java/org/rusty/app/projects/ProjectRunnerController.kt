package org.rusty.app.projects

import android.content.Context
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.rusty.app.BuildConfig
import org.rusty.app.BuildForeground
import org.rusty.app.StandardEditorGeometry
import org.rusty.app.StandardRunRegistry
import org.rusty.app.StandardViewportState
import org.rusty.app.compilation.BuildResult
import org.rusty.app.compilation.Diagnostic
import org.rusty.app.diagnostics.DiagnosticsStore
import org.rusty.app.diagnostics.SlowBuild
import org.rusty.app.exec.ExecutionController
import org.rusty.app.export.ProjectExporter
import org.rusty.app.exec.ExecutionState
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.WarmUp
import org.rusty.app.toolchain.WarmUpState

/**
 * Compiles the user's project on-device with the installed toolchain and runs the
 * produced `cdylib` through the Rusty runtime, streaming status and output.
 * Reuses the toolchain installed by the Phase-2.5 validation if the production
 * location is empty, so a user who already installed it does not re-download.
 */
class ProjectRunnerController(
    private val context: Context,
    private val busy: ProjectBusyRegistry = ProjectBusyRegistry(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow("Idle")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _output = MutableStateFlow("")
    val output: StateFlow<String> = _output.asStateFlow()

    private val _diagnostics = MutableStateFlow<List<Diagnostic>>(emptyList())
    val diagnostics: StateFlow<List<Diagnostic>> = _diagnostics.asStateFlow()

    private val _phaseTiming = MutableStateFlow<String?>(null)
    val phaseTiming: StateFlow<String?> = _phaseTiming.asStateFlow()

    private val _graphicsLaunch = MutableStateFlow<File?>(null)
    val graphicsLaunch: StateFlow<File?> = _graphicsLaunch.asStateFlow()

    private val _standardViewport = MutableStateFlow<StandardViewportState?>(null)
    val standardViewport: StateFlow<StandardViewportState?> = _standardViewport.asStateFlow()
    @Volatile
    private var initialStandardViewport: StandardViewportState? = null
    @Volatile
    private var editorGeometry: StandardEditorGeometry = StandardEditorGeometry()

    @Volatile
    private var run: ExecutionController? = null
    private var activeTerminalBusy: ProjectBusyRegistry.Handle? = null
    private var activeGraphicsBusy: ProjectBusyRegistry.Handle? = null
    @Volatile
    private var activeJob: Job? = null
    @Volatile
    private var activeProject: String? = null
    @Volatile
    private var activeKind: String? = null
    @Volatile
    private var standardSession: StandardRunSession? = null
    @Volatile
    private var standardCallback: StandardRunRegistry.Callback? = null

    /** Push the viewport chrome state/geometry from the editor before a standard Run. */
    fun setStandardViewport(state: StandardViewportState, geometry: StandardEditorGeometry) {
        initialStandardViewport = state.normalized()
        editorGeometry = geometry
    }

    /** Keep the floating :gfxna window aligned with the editor while a standard Run is active. */
    fun updateStandardGeometry(geometry: StandardEditorGeometry) {
        if (geometry == editorGeometry) return
        editorGeometry = geometry
        standardSession?.updateEditorGeometry(geometry)
    }

    /** The user-started build/run currently holding the shared project busy state. */
    fun activeInfo(): Pair<String, String>? {
        val project = activeProject ?: return null
        val kind = activeKind ?: return null
        if (activeJob?.isActive == true || activeTerminalBusy != null || activeGraphicsBusy != null) {
            return project to kind
        }
        return null
    }

    /**
     * M3 conflict policy: AI has priority. Stop/cancel the user's active job, release its
     * busy handle immediately (the old coroutine's finally is token-guarded), and let the
     * MCP job take over. Returns (project, kind) that was stopped, or null if none.
     */
    suspend fun cancelForAi(): Pair<String, String>? {
        val info = activeInfo() ?: return null
        stopRequested = true
        run?.let { runCatching { it.stop() } }
        activeTerminalBusy?.let { busy.release(it) }
        activeTerminalBusy = null
        activeGraphicsBusy?.let { busy.release(it) }
        activeGraphicsBusy = null
        standardSession?.let { runCatching { it.stop() } }
        val job = activeJob
        if (job != null && job.isActive) {
            job.cancel()
            withTimeoutOrNull(5_000) { job.join() }
        }
        activeJob = null
        activeProject = null
        activeKind = null
        return info
    }

    /** True when the user stopped the running terminal program (for the status line). */
    @Volatile
    private var stopRequested = false

    private fun abi(): String? =
        ToolchainManager.abiFor(android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "")

    private fun toolchain(): ToolchainManager.Installed? {
        val abi = abi() ?: return null
        ToolchainManager(context.filesDir, abi).installedOrNull()?.let { return it }
        // Reuse the Phase-2.5 install so no second 400 MB download is required.
        val validationBase = File(context.filesDir, "validation")
        return ToolchainManager(validationBase, abi).installedOrNull()
    }

    /**
     * Save helpers for the editor: the current file is written by [ProjectManager]; the
     * runner only refreshes the generated wrapper before a build.
     */
    fun prepare(project: ProjectManager.Project) {
        // Keep the generated wrapper current (adds panic catching to older projects), but
        // never touch a standard project's own src/lib.rs.
        if (project.kind != ProjectManager.Kind.Standard) {
            ProjectManager.ensureWrapper(project)
        }
    }

    fun run(project: ProjectManager.Project) {
        val toolchain = toolchain()
        if (toolchain == null) {
            setStatus("Toolchain not installed (open Developer: Phase 2.5 validation to install it)")
            return
        }
        val busyHandle = busy.acquire(project.name, "build")
        if (busyHandle == null) {
            setStatus("Project busy (${busy.kindOf(project.name) ?: "active"}); stop it first")
            return
        }
        activeTerminalBusy = busyHandle
        activeProject = project.name
        activeKind = "build"
        prepare(project)
        _output.value = ""
        _diagnostics.value = emptyList()
        _phaseTiming.value = null
        stopRequested = false
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                setStatus("Compiling")
                val startedAt = System.currentTimeMillis()
                val nativeDir = File(context.applicationInfo.nativeLibraryDir)
                BuildForeground.start(context, "Compiling…")
                val result = try {
                    runInterruptible(Dispatchers.IO) {
                        ProjectBuilder.build(context, toolchain, project, manageCache = false)
                    }
                } finally {
                    BuildForeground.stop(context)
                }
                if (activeJob !== self) return@launch
                record(result)
                recordSlowBuild(project, result, startedAt, "terminal build")
                val compileMs = System.currentTimeMillis() - startedAt
                if (!result.success) {
                    setStatus("Compile failed (${compileMs}ms)")
                    // Keep the cache/phase header at the top; diagnostics render separately.
                    _output.value = result.output
                    return@launch
                }
                val so = result.sharedLibrary
                if (so == null) {
                    setStatus("No library produced")
                    return@launch
                }
                if (project.kind == ProjectManager.Kind.Standard) {
                    busy.setKind(busyHandle, "standard")
                    activeKind = "standard"
                    setStatus("Running")
                    _output.value = result.output
                    val viewport = initialStandardViewport ?: StandardViewportState()
                    _standardViewport.value = viewport
                    val session = StandardRunSession(
                        context,
                        project,
                        so,
                        result.output,
                        viewport,
                        editorGeometry,
                    )
                    standardSession = session
                    val callback = object : StandardRunRegistry.Callback {
                        override fun stop() {
                            this@ProjectRunnerController.stop()
                        }

                        override fun restart() {
                            session.restart()
                        }
                    }
                    standardCallback = callback
                    StandardRunRegistry.register(callback)
                    val outputJob = launch {
                        session.output.collect { _output.value = it }
                    }
                    val viewportJob = launch {
                        session.viewportState.collect { state ->
                            if (state != null) _standardViewport.value = state
                        }
                    }
                    try {
                        val outcome = session.run()
                        if (activeJob !== self) return@launch
                        _output.value = session.output.value
                        val runMs = session.runMs
                        val finalStatus = when (outcome) {
                            "stopped by user" -> "stopped by user (compile ${compileMs}ms)"
                            "Finished" -> "Finished (compile ${compileMs}ms, run ${runMs}ms)"
                            else -> "$outcome (compile ${compileMs}ms, run ${runMs}ms)"
                        }
                        setStatus(finalStatus)
                    } finally {
                        outputJob.cancel()
                        viewportJob.cancel()
                        if (standardCallback === callback) {
                            StandardRunRegistry.clear(callback)
                            standardCallback = null
                        }
                        if (standardSession === session) standardSession = null
                    }
                    return@launch
                }

                busy.setKind(busyHandle, "terminal")
                activeKind = "terminal"
                setStatus("Running")
                _output.value = result.output
                val programStream = StringBuilder()
                val streamLock = Any()
                var lastStreamPublish = 0L
                val controller = ExecutionController(
                    runtimeLib = File(nativeDir, "librusty_runtime.so"),
                    sampleLib = so,
                    projectDir = project.dir,
                    onOutput = { chunk ->
                        val snapshot = synchronized(streamLock) {
                            programStream.append(chunk)
                            if (programStream.length > 256_000) {
                                programStream.delete(0, programStream.length - 256_000)
                            }
                            val now = System.currentTimeMillis()
                            if (now - lastStreamPublish >= 100) {
                                lastStreamPublish = now
                                buildString {
                                    append(result.output)
                                    if (programStream.isNotEmpty()) {
                                        append('\n')
                                        append(programStream)
                                    }
                                }
                            } else {
                                null
                            }
                        }
                        if (snapshot != null && activeJob === self) _output.value = snapshot
                    },
                )
                run = controller
                controller.runSample()
                // Wait until the program exits or Stop signals it. No fixed timeout: a
                // program may legitimately run for a long time, and Stop is always available.
                val state = controller.state.first {
                    it is ExecutionState.Finished || it is ExecutionState.Failed
                }
                if (activeJob !== self) return@launch
                val program = controller.output.value
                _output.value = buildString {
                    append(result.output)
                    if (program.isNotEmpty()) {
                        append('\n')
                        append(program)
                    }
                }
                val runMs = System.currentTimeMillis() - startedAt - compileMs
                run = null
                if (stopRequested) {
                    setStatus("stopped by user (compile ${compileMs}ms)")
                    return@launch
                }
                val panicLoc = PANIC_LOCATION.find(program)?.groupValues?.get(1)
                val exitCode = (state as? ExecutionState.Finished)?.exitCode
                val outcome = when {
                    panicLoc != null ->
                        "program panicked at $panicLoc" +
                            if (exitCode != null) " (exit code $exitCode)" else ""
                    state is ExecutionState.Finished && state.isSuccess -> "Finished"
                    state is ExecutionState.Finished -> "Exited with code ${state.exitCode}"
                    else -> "Failed"
                }
                setStatus("$outcome (compile ${compileMs}ms, run ${runMs}ms)")
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                if (activeJob === self) setStatus("Error: ${t.message}")
            } finally {
                busy.release(busyHandle)
                if (activeTerminalBusy === busyHandle) activeTerminalBusy = null
                if (activeJob === self) {
                    activeJob = null
                    activeProject = null
                    activeKind = null
                }
            }
        }
        activeJob = job
        job.start()
    }

    /** Terminate the running program. */
    fun stop() {
        standardSession?.let {
            stopRequested = true
            it.stop()
            return
        }
        val controller = run ?: return
        stopRequested = true
        controller.stop()
    }

    private fun setStatus(value: String) {
        _status.value = value
        if (BuildConfig.DEBUG) android.util.Log.d("RustyRunner", value)
    }

    /** Publish structured diagnostics and the phase-timing line for the UI. */
    private fun record(result: BuildResult) {
        _diagnostics.value = result.diagnostics
        _phaseTiming.value = result.phaseTiming.takeIf { it.isNotBlank() }
    }

    /** Persist a slow build (>5 crates, or any SDK crate) with what was rebuilt and why. */
    private fun recordSlowBuild(
        project: ProjectManager.Project,
        result: BuildResult,
        startedAt: Long,
        reason: String,
    ) {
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
                } else {
                    ""
                },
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

    /** Forward a line of user input to the running program's stdin. */
    fun sendInput(line: String) {
        run?.sendInput(line)
    }

    /** The editor launches the graphics viewport when this is non-null, then consumes it. */
    fun consumeGraphicsLaunch() {
        _graphicsLaunch.value = null
    }

    /** Record the graphics program's outcome (finished / panicked / crashed / stopped). */
    fun reportGraphicsOutcome(outcome: String) {
        activeGraphicsBusy?.let { busy.release(it) }
        activeGraphicsBusy = null
        activeJob = null
        activeProject = null
        activeKind = null
        _output.value = buildString {
            if (_output.value.isNotEmpty()) {
                append(_output.value)
                append('\n')
            }
            append(outcome)
        }
        _status.value = outcome.lineSequence().firstOrNull() ?: "Finished"
    }

    /** The embedded viewport started the graphics program: expose the Running state. */
    fun markGraphicsRunning() {
        if (activeGraphicsBusy != null) _status.value = "Running"
    }

    /**
     * Re-run the last compiled graphics program without rebuilding (viewport Restart):
     * reacquire the project busy handle and mark the running state.
     */
    fun beginGraphicsReplay(project: ProjectManager.Project): Boolean {
        val handle = busy.acquire(project.name, "build") ?: return false
        activeGraphicsBusy = handle
        activeProject = project.name
        activeKind = "graphics"
        busy.setKind(handle, "graphics")
        prepare(project)
        _output.value = ""
        _diagnostics.value = emptyList()
        _phaseTiming.value = null
        _status.value = "Running"
        return true
    }

    /** The vendored SDK dir for the installed toolchain, or null if it isn't installed. */
    fun graphicsSdkDir(): File? = toolchain()?.let { File(it.prefix, "sdk") }

    /**
     * Build the project and package it as a standalone APK. Honours the shared project busy
     * registry so an export cannot race a Run, and reuses the same cache/warm-up path as a
     * normal build.
     */
    suspend fun exportApk(
        project: ProjectManager.Project,
        onProgress: (String) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        val toolchain = toolchain()
            ?: return@withContext Result.failure(IllegalStateException("Toolchain not installed"))
        val busyHandle = busy.acquire(project.name, "export")
            ?: return@withContext Result.failure(
                IllegalStateException("Project busy (${busy.kindOf(project.name) ?: "active"}); stop it first"),
            )
        prepare(project)
        _output.value = ""
        _diagnostics.value = emptyList()
        _phaseTiming.value = null
        try {
            _status.value = "Preparing export…"
            onProgress("Preparing export…")
            BuildForeground.start(context, "Exporting APK…")
            val startedAt = System.currentTimeMillis()
            val result = try {
                if (project.kind == ProjectManager.Kind.Graphics) {
                    ProjectBuilder.prepareGraphics(context, toolchain, project)
                    if (ProjectBuilder.needsWarmUp(context, toolchain)) {
                        onProgress("Preparing graphics…")
                        _status.value = "Preparing graphics…"
                        WarmUp.runNow(context, toolchain, ignoreBattery = true)
                    } else if (WarmUpState.running.value) {
                        onProgress("Waiting for warm-up…")
                        _status.value = "Waiting for warm-up…"
                        WarmUp.awaitIdle()
                    }
                    runInterruptible(Dispatchers.IO) {
                        onProgress("Building…")
                        _status.value = "Building…"
                        ProjectBuilder.build(context, toolchain, project)
                    }
                } else {
                    runInterruptible(Dispatchers.IO) {
                        onProgress("Building…")
                        _status.value = "Building…"
                        ProjectBuilder.build(context, toolchain, project, manageCache = false)
                    }
                }
            } finally {
                BuildForeground.stop(context)
            }
            record(result)
            recordSlowBuild(project, result, startedAt, "apk export")
            if (!result.success) {
                _output.value = result.output
                _status.value = "Compile failed"
                return@withContext Result.failure(IllegalStateException("Compile failed (see terminal log)"))
            }
            val sharedLibrary = result.sharedLibrary
                ?: return@withContext Result.failure(IllegalStateException("No library produced"))
            val abi = abiForTriple(toolchain.triple)
            val exported = runInterruptible(Dispatchers.IO) {
                ProjectExporter.export(context, project, sharedLibrary, abi) { message ->
                    _status.value = message
                    onProgress(message)
                }
            }
            _status.value = "Exported ${exported.name}"
            _output.value = buildString {
                append(result.output)
                if (isNotEmpty()) append('\n')
                append("Exported APK: ${exported.absolutePath}")
            }
            return@withContext Result.success(exported)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            return@withContext Result.failure(t)
        } finally {
            busy.release(busyHandle)
        }
    }

    private fun abiForTriple(triple: String): String = when {
        triple.startsWith("aarch64") -> "arm64-v8a"
        triple.startsWith("armv7") -> "armeabi-v7a"
        triple.startsWith("x86_64") -> "x86_64"
        triple.startsWith("i686") -> "x86"
        else -> "arm64-v8a"
    }

    /**
     * Compile a graphics project on-device (cargo, since targetSdk 28 permits running crate
     * build scripts) and open the produced `cdylib` in the graphics viewport.
     *
     * Before compiling, the SDK is synced, the canonical dependency lock is seeded, and —
     * if the cache key changed (e.g. this app update changed the SDK) or the warm-up is
     * otherwise stale — the warm-up is run **inline** so the user's first build is not the
     * one that compiles wgpu from scratch. A build started while a warm-up runs waits for it.
     */
    /**
     * Debug/test-only override: run this prebuilt program through the visible viewport
     * session without compiling. Used by instrumentation pixel tests on bundled samples.
     */
    @Volatile
    var testBundledProgram: File? = null

    fun runGraphics(project: ProjectManager.Project) {
        if (BuildConfig.DEBUG) {
            val bundled = testBundledProgram
            if (bundled != null) {
                val busyHandle = busy.acquire(project.name, "build")
                if (busyHandle == null) {
                    setStatus("Project busy (${busy.kindOf(project.name) ?: "active"}); stop it first")
                    return
                }
                activeGraphicsBusy = busyHandle
                activeProject = project.name
                activeKind = "build"
                prepare(project)
                _output.value = ""
                _diagnostics.value = emptyList()
                _phaseTiming.value = null
                _status.value = "Launching (compile 0ms)"
                busy.setKind(busyHandle, "graphics")
                activeKind = "graphics"
                _graphicsLaunch.value = bundled
                return
            }
        }
        val toolchain = toolchain()
        if (toolchain == null) {
            setStatus("Toolchain not installed (open Developer: Phase 2.5 validation to install it)")
            return
        }
        val busyHandle = busy.acquire(project.name, "build")
        if (busyHandle == null) {
            setStatus("Project busy (${busy.kindOf(project.name) ?: "active"}); stop it first")
            return
        }
        activeGraphicsBusy = busyHandle
        activeProject = project.name
        activeKind = "build"
        prepare(project)
        _output.value = ""
        _diagnostics.value = emptyList()
        _phaseTiming.value = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            var keepBusy = false
            try {
                _status.value = "Preparing graphics…"
                val startedAt = System.currentTimeMillis()
                // Live feedback: warm-up progress, or elapsed compile time.
                val ticker = launch {
                    while (true) {
                        if (activeJob !== self) break
                        val s = (System.currentTimeMillis() - startedAt) / 1000
                        val warm = WarmUpState.running.value
                        val n = WarmUpState.compiled.value
                        _status.value = when {
                            warm && n > 0 -> "Preparing graphics… ${WarmUpState.progressText(n)}"
                            warm -> "Preparing graphics…"
                            else -> "Compiling… ${s}s — the first wgpu build can take a few minutes"
                        }
                        delay(700)
                    }
                }
                var reason = "graphics build"
                BuildForeground.start(context, "Preparing graphics…")
                val result = try {
                    ProjectBuilder.prepareGraphics(context, toolchain, project)
                    val needed = ProjectBuilder.needsWarmUp(context, toolchain)
                    when {
                        needed -> {
                            reason = "graphics build after cache invalidation"
                            if (activeJob === self) _status.value = "Preparing graphics…"
                            WarmUp.runNow(context, toolchain, ignoreBattery = true)
                        }
                        WarmUpState.running.value -> {
                            reason = "graphics build after waiting for warm-up"
                            if (activeJob === self) _status.value = "Waiting for warm-up…"
                            WarmUp.awaitIdle()
                        }
                    }
                    runInterruptible(Dispatchers.IO) {
                        ProjectBuilder.build(context, toolchain, project)
                    }
                } finally {
                    ticker.cancel()
                    BuildForeground.stop(context)
                }
                if (activeJob !== self) return@launch
                record(result)
                recordSlowBuild(project, result, startedAt, reason)
                val compileMs = System.currentTimeMillis() - startedAt
                if (!result.success) {
                    setStatus("Compile failed (${compileMs}ms)")
                    // Keep the cache/phase header at the top; diagnostics render separately.
                    _output.value = result.output
                    return@launch
                }
                val so = result.sharedLibrary
                if (so == null) {
                    _status.value = "No library produced (${compileMs}ms)"
                    return@launch
                }
                _status.value = "Launching (compile ${compileMs}ms)"
                _output.value = result.output
                busy.setKind(busyHandle, "graphics")
                activeKind = "graphics"
                keepBusy = true
                _graphicsLaunch.value = so
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                if (activeJob === self) setStatus("Error: ${t.message}")
            } finally {
                if (!keepBusy) {
                    busy.release(busyHandle)
                    if (activeGraphicsBusy === busyHandle) activeGraphicsBusy = null
                    if (activeJob === self) {
                        activeJob = null
                        activeProject = null
                        activeKind = null
                    }
                }
            }
        }
        activeJob = job
        job.start()
    }

    /**
     * Stop any UI-started program and clear shared runner state when the editor closes.
     * The controller is shared across projects, so leaving a running project must not
     * leave its "Running" status behind for the next project's Run/Stop button (or let
     * an old terminal job keep running/overwrite the next project's state).
     */
    fun onEditorClosed() {
        stopRequested = true
        standardSession?.let { runCatching { it.stop() } }
        run?.let { runCatching { it.stop() } }
        run = null

        activeTerminalBusy?.let { busy.release(it) }
        activeTerminalBusy = null
        activeGraphicsBusy?.let { busy.release(it) }
        activeGraphicsBusy = null

        val job = activeJob
        activeJob = null
        activeProject = null
        activeKind = null
        job?.cancel()

        _graphicsLaunch.value = null
        _standardViewport.value = null
        initialStandardViewport = null
        _status.value = "Idle"
        _output.value = ""
        _diagnostics.value = emptyList()
        _phaseTiming.value = null
    }

    private companion object {
        /** Rust's `thread 'main' panicked at <file>:<line>:<col>:` message. */
        val PANIC_LOCATION = Regex("panicked at ([^:\\n]+:\\d+:\\d+)")
    }
}