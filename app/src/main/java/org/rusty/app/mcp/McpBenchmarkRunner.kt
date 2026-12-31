package org.rusty.app.mcp

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONObject
import org.rusty.app.HeadlessGfxClient
import org.rusty.app.RustyDomain
import org.rusty.app.benchmark.BenchmarkContext
import org.rusty.app.benchmark.BenchmarkDefinitions
import org.rusty.app.benchmark.BenchmarkDef
import org.rusty.app.benchmark.BenchmarkStats
import org.rusty.app.benchmark.BenchmarkStore
import org.rusty.app.benchmark.ColdStartRecorder
import org.rusty.app.diagnostics.DiagnosticsStore
import org.rusty.app.diagnostics.ResourceStats
import org.rusty.app.graphics.GfxStatusStore
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.WarmUp

class BenchmarkFailure(val code: String, message: String) : Exception(message)

/**
 * Executes M5 benchmark jobs 3.1-3.7: idle wait, repetition, raw samples/summary,
 * device context, clean criteria and persisted latest results. Every result carries its
 * mode label; visible and headless measurements are never compared as equivalent.
 */
class McpBenchmarkRunner(
    context: Context,
    private val domain: RustyDomain,
    private val appendInfo: (String) -> Unit,
    private val trackGfx: (String) -> Unit,
    private val untrackGfx: () -> Unit,
    private val hasOtherMcpJob: () -> Boolean,
) {
    private val app = context.applicationContext
    private val tokenText: String by lazy {
        runCatching {
            val f = McpTokenStore.tokenFile(app)
            if (f.isFile) f.readText().trim() else ""
        }.getOrDefault("")
    }

    suspend fun run(jobId: String, request: JSONObject): JSONObject {
        val ids = ArrayList<String>()
        request.optJSONArray("requested")?.let { arr ->
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotEmpty() }?.let { ids.add(it) }
        }
        if (ids.isEmpty()) throw BenchmarkFailure("invalid_argument", "No benchmarks requested")
        val suite = request.optString("suite", "all")
        val repeats = request.optInt("repeats", -1).takeIf { it in 1..10 }
        val waitForIdle = request.optBoolean("waitForIdle", true)
        val startedAt = System.currentTimeMillis()
        val results = JSONArray()
        for (id in ids) {
            currentCoroutineContext().ensureActive()
            val def = BenchmarkDefinitions.byId(id)
                ?: throw BenchmarkFailure("invalid_argument", "Unknown benchmark id: $id")
            appendInfo("Benchmark $id (${def.mode}) start")
            val result = runOne(jobId, def, repeats, waitForIdle)
            val clean = sanitizeJson(result) as JSONObject
            results.put(clean)
            BenchmarkStore.saveLatest(app, id, clean)
            appendInfo(
                "Benchmark $id done: mode=${def.mode} clean=${clean.optBoolean("clean")} " +
                    "samples=${clean.optJSONArray("samples")?.length() ?: 0}",
            )
        }
        var allClean = true
        for (i in 0 until results.length()) {
            if (!results.getJSONObject(i).optBoolean("clean", false)) allClean = false
        }
        return JSONObject()
            .put("suite", suite)
            .put("requested", JSONArray(ids))
            .put("results", results)
            .put("allClean", allClean)
            .put("startedAtMs", startedAt)
            .put("finishedAtMs", System.currentTimeMillis())
    }

    private suspend fun runOne(
        jobId: String,
        def: BenchmarkDef,
        repeatOverride: Int?,
        waitForIdle: Boolean,
    ): JSONObject {
        if (def.id == "3.1") return ColdStartRecorder.liveResult(app)
        if (waitForIdle) awaitIdle(jobId)
        currentCoroutineContext().ensureActive()
        val start = BenchmarkContext.snapshot(app)
        val repeats = repeatOverride ?: def.defaultRepeats
        if (def.id == "3.6") return runMainPssCpu(jobId, def, repeats, start)
        val samples = ArrayList<Double>()
        val extra = JSONObject()
        val baseExtra = JSONObject()
        when (def.id) {
            "3.2" -> runWarmUpCold(jobId, repeats, samples, extra)
            "3.3" -> runGraphicsColdBuild(jobId, repeats, samples, extra)
            "3.4" -> runWarmIncrementalBuild(jobId, repeats, samples, extra)
            "3.5" -> runWarmUpWarm(jobId, repeats, samples, extra)
            "3.7" -> runHeadlessPss(jobId, repeats, samples, extra)
            else -> throw BenchmarkFailure("invalid_argument", "Unsupported benchmark id: ${def.id}")
        }
        currentCoroutineContext().ensureActive()
        val end = BenchmarkContext.snapshot(app)
        return buildSingleResult(def, repeats, samples, start, end, extra, baseExtra)
    }

    private suspend fun awaitIdle(jobId: String) {
        val deadline = SystemClock.elapsedRealtime() + 45_000L
        while (true) {
            val s = BenchmarkContext.snapshot(app)
            val failures = cleanFailures(s, s)
            if (failures.isEmpty()) return
            if (SystemClock.elapsedRealtime() >= deadline) {
                appendInfo("Idle wait timed out after 45s: ${failures.joinToString(",")}")
                return
            }
            delay(500)
        }
    }

    private fun cleanFailures(
        start: BenchmarkContext.State,
        end: BenchmarkContext.State,
    ): List<String> {
        val out = LinkedHashSet<String>()
        if (!start.screenInteractive || !end.screenInteractive) out.add("screen_off")
        if (!start.rustyForeground || !end.rustyForeground) out.add("rusty_not_foreground")
        if (start.lastInputAgeMs < 30_000L) out.add("input_age_lt_30s")
        if (end.inputCount != start.inputCount) out.add("user_input_during_run")
        if (end.testNoiseCount != start.testNoiseCount) out.add("test_noise")
        if (end.appPauseCount != start.appPauseCount) out.add("rusty_left_foreground_during_run")
        if ((start.batteryLevelPct in 0..29 && !start.charging) ||
            (end.batteryLevelPct in 0..29 && !end.charging)
        ) out.add("battery_low")
        if (BenchmarkContext.thermalRank(start.thermalStatus) >= 2 ||
            BenchmarkContext.thermalRank(end.thermalStatus) >= 2
        ) out.add("thermal_moderate_plus")
        if (start.lowMemory || end.lowMemory) out.add("low_memory")
        if (hasOtherMcpJob() ||
            domain.busy.keys().any { it != McpJobManager.CACHE_BUSY_KEY }
        ) out.add("other_job_active")
        if (visibleGfxRunning()) out.add("visible_gfx_running")
        return out.toList()
    }

    private fun visibleGfxRunning(): Boolean {
        val root = GfxStatusStore.read(app)
        val visible = root.optJSONObject("visible") ?: return false
        if (visible.optString("state") != "running") return false
        val am = app.getSystemService(ActivityManager::class.java) ?: return false
        return am.runningAppProcesses?.any { it.processName == "${app.packageName}:gfx" } == true
    }

    private fun buildSingleResult(
        def: BenchmarkDef,
        repeats: Int,
        samples: List<Double>,
        start: BenchmarkContext.State,
        end: BenchmarkContext.State,
        extra: JSONObject,
        baseExtra: JSONObject,
    ): JSONObject {
        val samplesArr = JSONArray()
        samples.forEach { samplesArr.put(BenchmarkStats.round3(it)) }
        val summary = BenchmarkStats.summarize(samples)
        val spreadPct = summary.optDouble("spreadPct", 0.0)
        val varianceOk = repeats < 2 || spreadPct <= VARIANCE_THRESHOLD_PCT
        val failures = cleanFailures(start, end)
        val target = def.target?.let { t ->
            val met = samples.isNotEmpty() && summary.optDouble("avg", 0.0) <= t.toDouble()
            JSONObject().put("value", t).put("met", met)
        } ?: JSONObject.NULL
        for (k in baseExtra.keys()) extra.put(k, baseExtra.get(k))
        return JSONObject()
            .put("id", def.id)
            .put("name", def.name)
            .put("mode", def.mode)
            .put("units", def.units)
            .put("repeats", repeats)
            .put("samples", samplesArr)
            .put("summary", summary)
            .put("spreadPct", spreadPct)
            .put("varianceThresholdPct", VARIANCE_THRESHOLD_PCT)
            .put("varianceOk", varianceOk)
            .put("target", target)
            .put("assisted", false)
            .put("instructions", JSONObject.NULL)
            .put("clean", failures.isEmpty())
            .put("cleanFailed", JSONArray(failures))
            .put("context", BenchmarkContext.toJson(start))
            .put("contextEnd", BenchmarkContext.toJson(end))
            .put("extra", extra)
    }

    private suspend fun runMainPssCpu(
        jobId: String,
        def: BenchmarkDef,
        repeats: Int,
        start: BenchmarkContext.State,
    ): JSONObject {
        val samplesArr = JSONArray()
        val pssValues = ArrayList<Double>()
        val cpuValues = ArrayList<Double>()
        for (i in 0 until repeats) {
            currentCoroutineContext().ensureActive()
            val prevCpu = Process.getElapsedCpuTime()
            val prevWall = SystemClock.elapsedRealtime()
            delay(2000L)
            val snap = ResourceStats.sample(app, prevCpu, prevWall)
            val pssMb = BenchmarkStats.round3(snap.mainPssKb / 1024.0)
            val cpu = BenchmarkStats.round3(snap.cpuPercent)
            pssValues.add(pssMb)
            cpuValues.add(cpu)
            samplesArr.put(JSONObject().put("pssMb", pssMb).put("cpuPercent", cpu))
        }
        currentCoroutineContext().ensureActive()
        val end = BenchmarkContext.snapshot(app)
        val pssSummary = BenchmarkStats.summarize(pssValues)
        val cpuSummary = BenchmarkStats.summarize(cpuValues)
        val summary = JSONObject().put("pssMb", pssSummary).put("cpuPercent", cpuSummary)
        val spreadPct = pssSummary.optDouble("spreadPct", 0.0)
        val varianceOk = repeats < 2 || spreadPct <= VARIANCE_THRESHOLD_PCT
        val failures = cleanFailures(start, end)
        val extra = JSONObject()
            .put("note", "CPU % is 100% = one fully busy core; variance gate uses PSS only.")
            .put("varianceGateMetric", "pssMb")
        return JSONObject()
            .put("id", def.id)
            .put("name", def.name)
            .put("mode", def.mode)
            .put("units", def.units)
            .put("repeats", repeats)
            .put("samples", samplesArr)
            .put("summary", summary)
            .put("spreadPct", spreadPct)
            .put("varianceThresholdPct", VARIANCE_THRESHOLD_PCT)
            .put("varianceOk", varianceOk)
            .put("target", JSONObject.NULL)
            .put("assisted", false)
            .put("instructions", JSONObject.NULL)
            .put("clean", failures.isEmpty())
            .put("cleanFailed", JSONArray(failures))
            .put("context", BenchmarkContext.toJson(start))
            .put("contextEnd", BenchmarkContext.toJson(end))
            .put("extra", extra)
    }

    private fun toolchain(): ToolchainManager.Installed? {
        val abi = ToolchainManager.abiFor(android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "") ?: return null
        return ToolchainManager(app.filesDir, abi).installedOrNull()
            ?: ToolchainManager(File(app.filesDir, "validation"), abi).installedOrNull()
    }

    private fun requireToolchain(): ToolchainManager.Installed =
        toolchain() ?: throw BenchmarkFailure(
            "toolchain_not_installed",
            "Rust toolchain is not installed; install it in Rusty first.",
        )

    private fun internalProjects(): ProjectManager {
        val dir = File(app.filesDir, "mcp/benchmarks/projects")
        dir.mkdirs()
        return ProjectManager(dir)
    }

    private suspend fun clearSharedCache(reason: String) {
        val target = ProjectBuilder.targetDir(app)
        val before = if (target.exists()) {
            target.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        } else 0L
        val oldKey = ProjectBuilder.storedKey(app)
        val tc = toolchain()
        val derived = tc?.let { runCatching { ProjectBuilder.cacheKey(app, it) }.getOrNull() }
        runInterruptible(Dispatchers.IO) { target.deleteRecursively() }
        DiagnosticsStore.appendCacheDecision(
            app,
            cleared = true,
            oldKey = oldKey,
            newKey = derived ?: oldKey ?: "none",
            reason = reason,
        )
        appendInfo("Cleared shared build cache: $before bytes -> ${ProjectBuilder.cacheSizeBytes(app)} bytes")
        currentCoroutineContext().ensureActive()
    }

    private suspend fun runWarmUpCold(
        jobId: String,
        repeats: Int,
        samples: MutableList<Double>,
        extra: JSONObject,
    ) {
        val tc = requireToolchain()
        WarmUp.awaitIdle()
        val compiledArr = JSONArray()
        val freshArr = JSONArray()
        val cargoArr = JSONArray()
        for (i in 0 until repeats) {
            currentCoroutineContext().ensureActive()
            clearSharedCache("cleared by MCP benchmark 3.2")
            currentCoroutineContext().ensureActive()
            val started = SystemClock.elapsedRealtime()
            val ok = WarmUp.runNow(app, tc, force = true, ignoreBattery = true, onLine = null)
            val wall = (SystemClock.elapsedRealtime() - started).toDouble()
            val rec = DiagnosticsStore.readWarmUp(app)
            if (!ok) {
                throw BenchmarkFailure(
                    "benchmark_failed",
                    "Warm-up cold failed" + (rec?.detail?.let { ": $it" } ?: ""),
                )
            }
            samples.add(wall)
            compiledArr.put(rec?.compiled ?: 0)
            freshArr.put(rec?.fresh ?: 0)
            cargoArr.put(rec?.cargoMs ?: 0L)
        }
        extra.put("compiled", compiledArr)
            .put("fresh", freshArr)
            .put("cargoMs", cargoArr)
    }

    private suspend fun runGraphicsColdBuild(
        jobId: String,
        repeats: Int,
        samples: MutableList<Double>,
        extra: JSONObject,
    ) {
        val tc = requireToolchain()
        val sdk = File(tc.prefix, "sdk")
        val manager = internalProjects()
        val project = manager.list().firstOrNull { it.name == "bench_gfx" }
            ?: manager.create("bench_gfx", ProjectManager.Template.GraphicsTriangle, sdk)
        WarmUp.awaitIdle()
        runInterruptible(Dispatchers.IO) { ProjectBuilder.prepareGraphics(app, tc, project) }
        val compiledArr = JSONArray()
        val freshArr = JSONArray()
        val cargoArr = JSONArray()
        for (i in 0 until repeats) {
            currentCoroutineContext().ensureActive()
            clearSharedCache("cleared by MCP benchmark 3.3")
            currentCoroutineContext().ensureActive()
            val started = SystemClock.elapsedRealtime()
            val result = runInterruptible(Dispatchers.IO) {
                ProjectBuilder.build(app, tc, project, onLine = null)
            }
            val wall = (SystemClock.elapsedRealtime() - started).toDouble()
            if (!result.success) {
                throw BenchmarkFailure("benchmark_failed", "Graphics cold build failed (exit ${result.exitCode})")
            }
            samples.add(wall)
            compiledArr.put(result.compiled)
            freshArr.put(result.fresh)
            cargoArr.put(result.cargoMs)
        }
        extra.put("compiled", compiledArr)
            .put("fresh", freshArr)
            .put("cargoMs", cargoArr)
    }

    private suspend fun runWarmIncrementalBuild(
        jobId: String,
        repeats: Int,
        samples: MutableList<Double>,
        extra: JSONObject,
    ) {
        val tc = requireToolchain()
        WarmUp.awaitIdle()
        val manager = internalProjects()
        val project = manager.list().firstOrNull { it.name == "bench_small" }
            ?: manager.create("bench_small", ProjectManager.Template.TerminalHello)
        val original = "fn main() {\n    let marker = 1;\n    println!(\"{}\", marker);\n}\n"
        val variant = original.replace("marker = 1", "marker = 2")
        manager.writeMain(project, original)
        currentCoroutineContext().ensureActive()
        val pre = runInterruptible(Dispatchers.IO) {
            ProjectBuilder.build(app, tc, project, manageCache = false, onLine = null)
        }
        if (!pre.success) {
            throw BenchmarkFailure("benchmark_failed", "Warm project prebuild failed (exit ${pre.exitCode})")
        }
        extra.put("prebuildMs", pre.cargoMs)
        val compiledArr = JSONArray()
        val freshArr = JSONArray()
        val cargoArr = JSONArray()
        var current = original
        try {
            for (i in 0 until repeats) {
                currentCoroutineContext().ensureActive()
                val next = if (current == original) variant else original
                manager.writeMain(project, next)
                val started = SystemClock.elapsedRealtime()
                val result = runInterruptible(Dispatchers.IO) {
                    ProjectBuilder.build(app, tc, project, manageCache = false, onLine = null)
                }
                val wall = (SystemClock.elapsedRealtime() - started).toDouble()
                if (!result.success) {
                    throw BenchmarkFailure("benchmark_failed", "Warm project build failed (exit ${result.exitCode})")
                }
                samples.add(wall)
                compiledArr.put(result.compiled)
                freshArr.put(result.fresh)
                cargoArr.put(result.cargoMs)
                current = next
            }
        } finally {
            runCatching { manager.writeMain(project, original) }
        }
        extra.put("compiled", compiledArr)
            .put("fresh", freshArr)
            .put("cargoMs", cargoArr)
    }

    private suspend fun runWarmUpWarm(
        jobId: String,
        repeats: Int,
        samples: MutableList<Double>,
        extra: JSONObject,
    ) {
        val tc = requireToolchain()
        WarmUp.awaitIdle()
        // One unmeasured prime ensures the warm-up project/crate and cargo metadata are
        // actually warm before the timed repeats (like 3.4's prebuild); setup only, the
        // 40% variance threshold and forced WarmUp.runNow measurement are unchanged.
        val primeStarted = SystemClock.elapsedRealtime()
        val primeOk = WarmUp.runNow(app, tc, force = true, ignoreBattery = true, onLine = null)
        val primeWall = (SystemClock.elapsedRealtime() - primeStarted).toDouble()
        val primeRec = DiagnosticsStore.readWarmUp(app)
        if (!primeOk) {
            throw BenchmarkFailure(
                "benchmark_failed",
                "Warm-up warm prime failed" + (primeRec?.detail?.let { ": $it" } ?: ""),
            )
        }
        val compiledArr = JSONArray()
        val freshArr = JSONArray()
        val cargoArr = JSONArray()
        for (i in 0 until repeats) {
            currentCoroutineContext().ensureActive()
            val started = SystemClock.elapsedRealtime()
            val ok = WarmUp.runNow(app, tc, force = true, ignoreBattery = true, onLine = null)
            val wall = (SystemClock.elapsedRealtime() - started).toDouble()
            val rec = DiagnosticsStore.readWarmUp(app)
            if (!ok) {
                throw BenchmarkFailure(
                    "benchmark_failed",
                    "Warm-up warm failed" + (rec?.detail?.let { ": $it" } ?: ""),
                )
            }
            samples.add(wall)
            compiledArr.put(rec?.compiled ?: 0)
            freshArr.put(rec?.fresh ?: 0)
            cargoArr.put(rec?.cargoMs ?: 0L)
        }
        extra.put("primeMs", BenchmarkStats.round3(primeWall))
            .put("primeCompiled", primeRec?.compiled ?: 0)
            .put("compiled", compiledArr)
            .put("fresh", freshArr)
            .put("cargoMs", cargoArr)
    }

    /**
     * Release builds omit the demo libraries. Use the bundled triangle when present (debug
     * and test builds), otherwise build the internal graphics benchmark project once so
     * benchmark 3.7 keeps working in release too.
     */
    private suspend fun headlessBenchmarkProgram(): File {
        val bundled = File(app.applicationInfo.nativeLibraryDir, "libgfx_triangle.so")
        if (bundled.isFile) return bundled
        val tc = requireToolchain()
        val sdk = File(tc.prefix, "sdk")
        val manager = internalProjects()
        val project = manager.list().firstOrNull { it.name == "bench_gfx" }
            ?: manager.create("bench_gfx", ProjectManager.Template.GraphicsTriangle, sdk)
        WarmUp.awaitIdle()
        val result = runInterruptible(Dispatchers.IO) {
            ProjectBuilder.build(app, tc, project, onLine = null)
        }
        if (!result.success) {
            throw BenchmarkFailure("benchmark_failed", "Benchmark graphics build failed (exit ${result.exitCode})")
        }
        val lib = result.sharedLibrary
            ?: throw BenchmarkFailure("benchmark_failed", "Benchmark graphics build produced no library")
        if (!lib.isFile) {
            throw BenchmarkFailure("benchmark_failed", "Benchmark graphics library is missing")
        }
        return lib
    }

    private suspend fun runHeadlessPss(
        jobId: String,
        repeats: Int,
        samples: MutableList<Double>,
        extra: JSONObject,
    ) {
        val program = headlessBenchmarkProgram()
        for (i in 0 until repeats) {
            currentCoroutineContext().ensureActive()
            val requestId = "bench-$jobId-$i-${System.nanoTime()}"
            val dir = File(app.filesDir, "mcp/benchmarks/headless/$requestId").apply { mkdirs() }
            val payload = JSONObject()
                .put("requestId", requestId)
                .put("mode", "run")
                .put("project", "benchmark_3.7")
                .put("program", program.absolutePath)
                .put("width", 640)
                .put("height", 480)
                .put("measurementWindowMs", 3000)
                .put("timeoutMs", 24L * 3600 * 1000)
                .put("resultPath", File(dir, "result.txt").absolutePath)
                .put("statsPath", File(dir, "stats.json").absolutePath)
            val resultRef = AtomicReference<JSONObject?>()
            val done = CountDownLatch(1)
            val thread = Thread({
                val r = runCatching {
                    HeadlessGfxClient.request(app, payload, 24L * 3600 * 1000)
                }.getOrElse { t ->
                    JSONObject()
                        .put("ok", false)
                        .put("code", "gfx_unavailable")
                        .put("message", t.message ?: t.javaClass.simpleName)
                }
                resultRef.set(r)
                done.countDown()
            }, "m5-gfxshot-bench").apply { isDaemon = true }
            trackGfx(requestId)
            try {
                thread.start()
                val runDeadline = SystemClock.elapsedRealtime() + 25_000L
                var started = false
                var pss: Long? = null
                while (SystemClock.elapsedRealtime() < runDeadline) {
                    if (done.count == 0L) break
                    val st = GfxStatusStore.read(app).optJSONObject("headless")
                    if (st != null && st.optString("state") == "running" &&
                        st.optString("requestId") == requestId
                    ) {
                        started = true
                        pss = ResourceStats.gfxshotPssKb(app)
                        if (pss != null) break
                    }
                    delay(100L)
                }
                if (!started) {
                    val resp = resultRef.get()
                    val why = resp?.let { "${it.optString("code")}: ${it.optString("message")}" } ?: "no result"
                    throw BenchmarkFailure("benchmark_failed", "Headless graphics did not start ($why)")
                }
                val pssDeadline = SystemClock.elapsedRealtime() + 5000L
                while (pss == null && SystemClock.elapsedRealtime() < pssDeadline) {
                    currentCoroutineContext().ensureActive()
                    pss = ResourceStats.gfxshotPssKb(app)
                    if (pss == null) delay(100L)
                }
                if (pss == null) {
                    throw BenchmarkFailure("benchmark_failed", "Could not sample :gfxshot PSS")
                }
                val sampleStart = SystemClock.elapsedRealtime()
                while (SystemClock.elapsedRealtime() - sampleStart < 2000L) {
                    currentCoroutineContext().ensureActive()
                    delay(200L)
                }
                val endPss = ResourceStats.gfxshotPssKb(app) ?: pss
                samples.add(BenchmarkStats.round3(endPss / 1024.0))
            } finally {
                runCatching { HeadlessGfxClient.stop(app, requestId) }
                var waited = 0L
                while (done.count > 0L && waited < 6000L) {
                    Thread.sleep(100L)
                    waited += 100L
                }
                if (done.count > 0L) {
                    runCatching { HeadlessGfxClient.stop(app, requestId) }
                    runCatching { done.await(3000L, TimeUnit.MILLISECONDS) }
                }
                untrackGfx()
                if (done.count == 0L) runCatching { dir.deleteRecursively() }
            }
        }
        extra.put("process", ":gfxshot")
            .put("sampleWindowMs", 2000)
            .put("repeatsMeasured", repeats)
            .put("note", "Headless :gfxshot PSS; never compared with visible :gfx PSS.")
    }

    private fun sanitizeJson(value: Any?): Any? = when (value) {
        is JSONObject -> {
            val out = JSONObject()
            val keys = value.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out.put(k, sanitizeJson(value.opt(k)))
            }
            out
        }
        is JSONArray -> {
            val out = JSONArray()
            for (i in 0 until value.length()) out.put(sanitizeJson(value.opt(i)))
            out
        }
        is String -> sanitizeText(value)
        else -> value
    }

    private fun sanitizeText(text: String): String {
        var s = text
        val filesDir = app.filesDir.absolutePath
        s = s.replace("$filesDir/", "<app>/").replace(filesDir, "<app>")
        val nativeDir = app.applicationInfo.nativeLibraryDir
        s = s.replace("$nativeDir/", "<native>/").replace(nativeDir, "<native>")
        toolchain()?.let { tc ->
            val prefix = tc.prefix.absolutePath
            s = s.replace("$prefix/", "<toolchain>/").replace(prefix, "<toolchain>")
        }
        if (tokenText.isNotEmpty()) s = s.replace(tokenText, "<token>")
        return s
    }

    companion object {
        const val VARIANCE_THRESHOLD_PCT = 40.0
    }
}
