package org.rusty.app.mcp

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.rusty.app.RustyDomain
import org.rusty.app.diagnostics.AppDiagnostics

/** M3a headless build/run/job + app diagnostics MCP tools. */
class McpM3Tools(
    private val context: Context,
    private val domain: RustyDomain,
) : McpToolHandler {
    private val jobs: McpJobManager get() = domain.mcpJobs

    override fun definitions(): List<JSONObject> = listOf(
        tool(
            "build",
            "Start an asynchronous headless build job for a project (graphics projects are build-only in M3).",
            mapOf("project" to prop("string", "Project name.")),
            required = listOf("project"),
        ),
        tool(
            "run",
            "Start an asynchronous build+run job for a terminal project. Graphics run is unsupported in M3.",
            mapOf("project" to prop("string", "Project name.")),
            required = listOf("project"),
        ),
        tool(
            "stop",
            "Stop/cancel an active MCP job by jobId, or the active job for a project.",
            mapOf(
                "jobId" to prop("string", "Job id returned by build/run/add_dependency/warm_up/clear_build_cache."),
                "project" to prop("string", "Project name (stops its active MCP job)."),
            ),
        ),
        tool(
            "get_logs",
            "Poll a job's status/result and read paginated log lines.",
            mapOf(
                "jobId" to prop("string", "Job id."),
                "offset" to prop("integer", "Line offset (default 0)."),
                "limit" to prop("integer", "Lines per page (default 200, max 1000)."),
                "stream" to JSONObject().put("type", "string")
                    .put("enum", JSONArray(listOf("all", "stdout", "stderr", "info")))
                    .put("description", "Optional stream filter."),
            ),
            required = listOf("jobId"),
        ),
        tool(
            "add_dependency",
            "Atomically add a dependency to Cargo.toml and start a build job (validates name/version/features).",
            mapOf(
                "project" to prop("string", "Project name."),
                "name" to prop("string", "Crate name."),
                "version" to prop("string", "Version requirement (default \"*\")."),
                "features" to JSONObject().put("type", "array")
                    .put("items", JSONObject().put("type", "string"))
                    .put("description", "Optional feature list."),
            ),
            required = listOf("project", "name"),
        ),
        tool("get_diagnostics_screen", "Read the Diagnostics screen contents (same values as the UI).", emptyMap()),
        tool("get_cache_status", "Read cache keys/size/warm-up state/decisions/slow builds.", emptyMap()),
        tool("get_last_exits", "Read previous process exits and uncaught exceptions.", emptyMap()),
        tool("get_toolchain_info", "Read installed toolchain/ABI/triple/size/presence.", emptyMap()),
        tool("get_settings", "Read-only app/MCP/build settings (never the token).", emptyMap()),
        tool("clear_build_cache", "Start an asynchronous job that deletes the shared build cache.", emptyMap()),
        tool(
            "warm_up",
            "Start an asynchronous shared graphics warm-up job (requires toolchain).",
            mapOf("force" to prop("boolean", "Force warm-up even if cache is ready (default false).")),
        ),
    )

    override fun callTool(name: String, arguments: JSONObject): McpToolResult {
        return try {
            val structured = when (name) {
                "build" -> jobs.startBuild(stringArg(arguments, "project"))
                "run" -> jobs.startRun(stringArg(arguments, "project"))
                "stop" -> jobs.stop(
                    optionalString(arguments, "jobId"),
                    optionalString(arguments, "project"),
                )
                "get_logs" -> jobs.getLogs(
                    jobId = stringArg(arguments, "jobId"),
                    offset = intArg(arguments, "offset", 0, 0, Int.MAX_VALUE),
                    limit = intArg(arguments, "limit", 200, 1, 1000),
                    stream = optionalString(arguments, "stream") ?: "all",
                )
                "add_dependency" -> jobs.startAddDependency(
                    projectName = stringArg(arguments, "project"),
                    name = stringArg(arguments, "name"),
                    version = optionalString(arguments, "version") ?: "*",
                    features = stringArray(arguments, "features"),
                )
                "get_diagnostics_screen" -> AppDiagnostics.diagnosticsScreen(context)
                "get_cache_status" -> AppDiagnostics.cacheStatus(context)
                "get_last_exits" -> AppDiagnostics.lastExits(context)
                "get_toolchain_info" -> AppDiagnostics.toolchainInfo(context)
                "get_settings" -> AppDiagnostics.settings(context)
                "clear_build_cache" -> jobs.startClearCache()
                "warm_up" -> jobs.startWarmUp(arguments.optBoolean("force", false))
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

    private fun stringArray(args: JSONObject, name: String): List<String> {
        if (!args.has(name) || args.isNull(name)) return emptyList()
        val arr = args.optJSONArray(name)
            ?: throw McpToolException("invalid_argument", "$name must be an array of strings")
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val v = arr.opt(i)
            if (v !is String) throw McpToolException("invalid_argument", "$name[$i] must be a string")
            out.add(v)
        }
        return out
    }

    private fun intArg(args: JSONObject, name: String, default: Int, min: Int, max: Int): Int {
        if (!args.has(name) || args.isNull(name)) return default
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
        required: List<String> = emptyList(),
    ): JSONObject {
        val props = JSONObject()
        properties.forEach { (k, v) -> props.put(k, v) }
        val schema = JSONObject()
            .put("type", "object")
            .put("properties", props)
            .put("additionalProperties", false)
        if (required.isNotEmpty()) {
            val reqArray = JSONArray()
            required.forEach { reqArray.put(it) }
            schema.put("required", reqArray)
        }
        return JSONObject().put("name", name).put("description", description).put("inputSchema", schema)
    }
}

/** Compose the M2a base tool handler with the M3a extra tools. */
class McpCombinedTools(
    private val base: McpToolHandler,
    private val extra: McpToolHandler,
) : McpToolHandler {
    override fun definitions(): List<JSONObject> = base.definitions() + extra.definitions()

    override fun callTool(name: String, arguments: JSONObject): McpToolResult {
        if (extra.definitions().any { it.optString("name") == name }) {
            return extra.callTool(name, arguments)
        }
        return base.callTool(name, arguments)
    }
}
