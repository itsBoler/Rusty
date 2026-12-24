package org.rusty.app.mcp

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.rusty.app.RustyDomain
import org.rusty.app.benchmark.BenchmarkDefinitions
import org.rusty.app.benchmark.BenchmarkStore
import org.rusty.app.benchmark.ColdStartRecorder

/** M5 benchmark tools: list_benchmarks, run_benchmark, get_benchmark_result. */
class McpM5Tools(
    private val context: Context,
    private val domain: RustyDomain,
) : McpToolHandler {
    private val jobs: McpJobManager get() = domain.mcpJobs

    override fun definitions(): List<JSONObject> = listOf(
        tool(
            "list_benchmarks",
            "List M5 benchmark definitions 3.1-3.7 with units, mode (visible/headless), assisted flag, default repeats and report target.",
            emptyMap(),
        ),
        tool(
            "run_benchmark",
            "Start an asynchronous benchmark job by id or suite (fast/heavy/all). Results are labeled visible or headless and never compared across modes.",
            mapOf(
                "id" to prop("string", "Benchmark id 3.1..3.7 (mutually exclusive with suite)."),
                "suite" to JSONObject().put("type", "string")
                    .put("enum", JSONArray(listOf("fast", "heavy", "all")))
                    .put("description", "fast=3.4,3.5,3.6,3.7; heavy=3.2,3.3; all=3.1..3.7 (default all)."),
                "repeats" to prop("integer", "Repeat override 1..10 (3.1 ignores repeats; heavy defaults 1, fast defaults 3)."),
                "wait_for_idle" to prop("boolean", "Wait up to 45 s for clean idle criteria before measuring (default true)."),
            ),
        ),
        tool(
            "get_benchmark_result",
            "Get a benchmark job snapshot by jobId, or the latest persisted result for a benchmark id (3.1 returns live recorded cold-start samples).",
            mapOf(
                "jobId" to prop("string", "Benchmark job id."),
                "id" to prop("string", "Benchmark id 3.1..3.7."),
            ),
        ),
    )

    override fun callTool(name: String, arguments: JSONObject): McpToolResult {
        return try {
            val structured = when (name) {
                "list_benchmarks" -> BenchmarkDefinitions.listJson()
                "run_benchmark" -> runBenchmark(arguments)
                "get_benchmark_result" -> getResult(arguments)
                else -> throw McpToolException("unknown_tool", "Unknown tool: $name")
            }
            McpToolResult(structured.toString(), structured, isError = false)
        } catch (e: McpToolException) {
            val err = JSONObject().put("code", e.code).put("message", e.message ?: e.code)
            e.details?.let { err.put("details", it) }
            val structured = JSONObject().put("error", err)
            McpToolResult(e.message ?: e.code, structured, isError = true)
        } catch (t: Throwable) {
            val msg = t.message ?: t.javaClass.simpleName
            val structured = JSONObject().put("error", JSONObject().put("code", "internal_error").put("message", msg))
            McpToolResult(msg, structured, isError = true)
        }
    }

    private fun runBenchmark(args: JSONObject): JSONObject {
        val hasId = args.has("id") && !args.isNull("id")
        val hasSuite = args.has("suite") && !args.isNull("suite")
        if (hasId && hasSuite) {
            throw McpToolException("invalid_argument", "Provide either id or suite, not both")
        }
        val ids: List<String>
        val suite: String
        if (hasId) {
            val id = stringArg(args, "id")
            BenchmarkDefinitions.byId(id)
                ?: throw McpToolException("invalid_argument", "Unknown benchmark id: $id")
            ids = listOf(id)
            suite = "single"
        } else {
            suite = if (hasSuite) stringArg(args, "suite") else "all"
            ids = BenchmarkDefinitions.suites[suite]
                ?: throw McpToolException("invalid_argument", "Unknown suite: $suite (use fast|heavy|all)")
        }
        val repeats = if (args.has("repeats") && !args.isNull("repeats")) {
            intArg(args, "repeats", 1, 1, 10)
        } else {
            null
        }
        val waitForIdle = if (args.has("wait_for_idle") && !args.isNull("wait_for_idle")) {
            val v = args.opt("wait_for_idle")
            if (v !is Boolean) throw McpToolException("invalid_argument", "wait_for_idle must be a boolean")
            v
        } else {
            true
        }
        return jobs.startBenchmark(ids, suite, repeats, waitForIdle)
    }

    private fun getResult(args: JSONObject): JSONObject {
        val jobId = optionalString(args, "jobId")
        val id = optionalString(args, "id")
        if ((jobId == null) == (id == null)) {
            throw McpToolException("invalid_argument", "Provide exactly one of jobId or id")
        }
        if (jobId != null) {
            return jobs.getJobSnapshot(jobId)
                ?: throw McpToolException("job_not_found", "Job not found: $jobId")
        }
        val benchmarkId = id!!
        if (benchmarkId == "3.1") {
            val live = ColdStartRecorder.liveResult(context)
            val samples = live.optJSONArray("samples")
            if (samples != null && samples.length() > 0) return live
            return BenchmarkStore.get(context, "3.1")
                ?: throw McpToolException("benchmark_not_run", "Benchmark has not been run: $benchmarkId")
        }
        return BenchmarkStore.get(context, benchmarkId)
            ?: throw McpToolException("benchmark_not_run", "Benchmark has not been run: $benchmarkId")
    }

    private fun stringArg(args: JSONObject, name: String): String {
        val v = args.opt(name)
        if (v !is String) throw McpToolException("invalid_argument", "Missing or invalid string argument: $name")
        return v
    }

    private fun optionalString(args: JSONObject, name: String): String? {
        if (!args.has(name) || args.isNull(name)) return null
        val v = args.opt(name)
        if (v !is String) throw McpToolException("invalid_argument", "$name must be a string")
        return v
    }

    private fun intArg(args: JSONObject, name: String, default: Int, min: Int, max: Int): Int {
        val v = args.opt(name)
        val i = when (v) {
            is Number -> v.toInt()
            is String -> v.toIntOrNull() ?: throw McpToolException("invalid_argument", "$name must be an integer")
            else -> throw McpToolException("invalid_argument", "$name must be an integer")
        }
        if (i < min || i > max) throw McpToolException("invalid_argument", "$name out of range")
        return i
    }

    private fun prop(type: String, description: String): JSONObject =
        JSONObject().put("type", type).put("description", description)

    private fun tool(
        name: String,
        description: String,
        properties: Map<String, JSONObject>,
    ): JSONObject {
        val props = JSONObject()
        properties.forEach { (k, v) -> props.put(k, v) }
        val schema = JSONObject()
            .put("type", "object")
            .put("properties", props)
            .put("additionalProperties", false)
        return JSONObject().put("name", name).put("description", description).put("inputSchema", schema)
    }
}
