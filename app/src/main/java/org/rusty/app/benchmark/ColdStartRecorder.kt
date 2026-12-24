package org.rusty.app.benchmark

import android.content.Context
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject
import org.rusty.app.BuildConfig

/**
 * M5 assisted benchmark 3.1: records process-start -> Home-ready on launch into Home,
 * persisted under filesDir/mcp/benchmarks/cold_start.json (last 20 samples).
 */
object ColdStartRecorder {
    private const val MAX_SAMPLES = 20
    private val recorded = AtomicBoolean(false)

    @Volatile
    private var processStartUptimeMs: Long = -1L

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "mcp/benchmarks/cold_start.json")

    fun captureProcessStart() {
        val start = runCatching { Process.getStartUptimeMillis() }.getOrDefault(0L)
        processStartUptimeMs = if (start > 0L) start else SystemClock.uptimeMillis()
    }

    /** Called once per process when the Home/project list is first composed. */
    fun recordHomeReady(context: Context) {
        if (!recorded.compareAndSet(false, true)) return
        val app = context.applicationContext
        val start = processStartUptimeMs.takeIf { it > 0L } ?: SystemClock.uptimeMillis()
        val ms = (SystemClock.uptimeMillis() - start).coerceAtLeast(0L)
        val ctx = BenchmarkContext.toJson(BenchmarkContext.snapshot(app))
        val sample = JSONObject()
            .put("timestampMs", System.currentTimeMillis())
            .put("ms", ms)
            .put("assisted", true)
            .put("mode", "visible")
            .put("context", ctx)
        append(app, sample)
    }

    @Synchronized
    private fun append(context: Context, sample: JSONObject) {
        val f = file(context)
        f.parentFile?.mkdirs()
        val existing = readArray(f)
        val list = ArrayList<JSONObject>()
        for (i in 0 until existing.length()) existing.optJSONObject(i)?.let { list.add(it) }
        list.add(sample)
        val kept = list.takeLast(MAX_SAMPLES)
        val arr = JSONArray()
        kept.forEach { arr.put(it) }
        val tmp = File(f.parentFile, "cold_start.json.tmp")
        runCatching {
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(f)) {
                f.writeText(arr.toString())
                tmp.delete()
            }
        }
    }

    @Synchronized
    fun samples(context: Context): JSONArray = readArray(file(context))

    private fun readArray(f: File): JSONArray {
        if (!f.isFile) return JSONArray()
        return runCatching { JSONArray(f.readText()) }.getOrElse { JSONArray() }
    }

    /** Live assisted 3.1 result built from the recorded cold-start samples. */
    fun liveResult(context: Context): JSONObject {
        val app = context.applicationContext
        val arr = samples(app)
        val values = ArrayList<Double>()
        val sampleObjects = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            values.add(o.optDouble("ms", 0.0))
            sampleObjects.put(o)
        }
        val latest = arr.optJSONObject(arr.length() - 1)
        val latestCtx = latest?.optJSONObject("context")
        val currentState = BenchmarkContext.snapshot(app)
        val contextJson = latestCtx ?: BenchmarkContext.toJson(currentState)
        val failures = cleanFailures(currentState, latestCtx)
        val summary = BenchmarkStats.summarize(values)
        val target = 2000L
        val met = values.isNotEmpty() && summary.optDouble("avg", 0.0) <= target.toDouble()
        val samplesArr = JSONArray()
        values.forEach { samplesArr.put(BenchmarkStats.round3(it)) }
        val extra = JSONObject()
            .put("coldStartSamples", sampleObjects)
            .put("sampleCount", values.size)
            .put("note", "Assisted: disable AI access, swipe Rusty away, tap the icon, re-enable AI access; input-idle criterion is not applied.")
        return JSONObject()
            .put("id", "3.1")
            .put("name", BenchmarkDefinitions.byId("3.1")?.name ?: "Cold start (assisted)")
            .put("mode", "visible")
            .put("units", "ms")
            .put("repeats", maxOf(1, values.size))
            .put("samples", samplesArr)
            .put("summary", summary)
            .put("spreadPct", summary.optDouble("spreadPct", 0.0))
            .put("varianceThresholdPct", 40)
            .put("varianceOk", true)
            .put("target", JSONObject().put("value", target).put("met", met))
            .put("assisted", true)
            .put(
                "instructions",
                "Disable AI access (MCP), swipe Rusty away from recents, tap the Rusty icon, re-enable AI access, then call get_benchmark_result id 3.1.",
            )
            .put("clean", failures.isEmpty())
            .put("cleanFailed", JSONArray(failures))
            .put("context", JSONObject(contextJson.toString()))
            .put("contextEnd", JSONObject(contextJson.toString()))
            .put("extra", extra)
            .put("appVersion", BuildConfig.VERSION_NAME)
    }

    private fun cleanFailures(current: BenchmarkContext.State, sampleCtx: JSONObject?): List<String> {
        val out = LinkedHashSet<String>()
        fun add(s: String) {
            out.add(s)
        }
        val ctx = sampleCtx
        val screen = ctx?.optBoolean("screenInteractive", true) ?: current.screenInteractive
        val fg = ctx?.optBoolean("rustyForeground", current.rustyForeground) ?: current.rustyForeground
        val battery = ctx?.optInt("batteryLevelPct", current.batteryLevelPct) ?: current.batteryLevelPct
        val charging = ctx?.optBoolean("charging", current.charging) ?: current.charging
        val thermal = ctx?.optString("thermalStatus", current.thermalStatus) ?: current.thermalStatus
        val lowMem = ctx?.optBoolean("lowMemory", current.lowMemory) ?: current.lowMemory
        if (!screen) add("screen_off")
        if (!fg) add("rusty_not_foreground")
        if (battery in 0..29 && !charging) add("battery_low")
        if (BenchmarkContext.thermalRank(thermal) >= 2) add("thermal_moderate_plus")
        if (lowMem) add("low_memory")
        return out.toList()
    }
}
