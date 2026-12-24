package org.rusty.app.mcp

import android.app.ActivityManager
import android.content.Context
import android.util.Base64
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.rusty.app.HeadlessGfxClient
import org.rusty.app.HeadlessGraphicsService
import org.rusty.app.RustyDomain
import org.rusty.app.graphics.GfxStatusStore
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainManager

/** M4 headless graphics tools: screenshot_graphics, get_frame_stats, get_gfx_status. */
class McpM4Tools(
    private val context: Context,
    private val domain: RustyDomain,
) : McpToolHandler {
    private val tokenText: String by lazy {
        runCatching {
            val f = McpTokenStore.tokenFile(context)
            if (f.isFile) f.readText().trim() else ""
        }.getOrDefault("")
    }

    override fun definitions(): List<JSONObject> = listOf(
        tool(
            "screenshot_graphics",
            "Render a built graphics project offscreen in :gfx and return a PNG image plus metadata.",
            mapOf(
                "project" to prop("string", "Graphics project name."),
                "width" to prop("integer", "Width (16..2048, default 640; max 4 MP total)."),
                "height" to prop("integer", "Height (16..2048, default 480; max 4 MP total)."),
                "time_offset_ms" to prop("integer", "Capture at/after this offset from start (default 0)."),
                "frame_index" to prop("integer", "Capture the Nth delivered frame (0-based); mutually exclusive with non-zero time offset."),
                "timeoutMs" to prop("integer", "Optional timeout ms (1000..30000, default 10000)."),
            ),
            required = listOf("project"),
        ),
        tool(
            "get_frame_stats",
            "Run a bounded headless graphics run over a fixed measurement window and return FPS + frame-interval stats.",
            mapOf(
                "project" to prop("string", "Graphics project name."),
                "width" to prop("integer", "Width (16..2048, default 640; max 4 MP total)."),
                "height" to prop("integer", "Height (16..2048, default 480; max 4 MP total)."),
                "measurement_window_ms" to prop("integer", "Fixed equal measurement window ms (500..10000, default 3000)."),
            ),
            required = listOf("project"),
        ),
        tool(
            "get_gfx_status",
            "Report visible :gfx and headless :gfxshot states, last outcomes, crash reasons and last stats/screenshot.",
            mapOf("project" to prop("string", "Optional project name to summarize.")),
        ),
    )

    override fun callTool(name: String, arguments: JSONObject): McpToolResult {
        return try {
            val structured = when (name) {
                "screenshot_graphics" -> screenshot(arguments)
                "get_frame_stats" -> frameStats(arguments)
                "get_gfx_status" -> gfxStatus(arguments)
                else -> throw McpToolException("unknown_tool", "Unknown tool: $name")
            }
            McpToolResult(structured.first.toString(), structured.second, isError = false, extraContent = structured.third)
        } catch (e: McpToolException) {
            errorResult(McpToolException(e.code, sanitizeText(e.message ?: e.code)))
        } catch (t: Throwable) {
            errorResult(McpToolException("internal_error", sanitizeText(t.message ?: t.javaClass.simpleName)))
        }
    }

    private fun screenshot(args: JSONObject): Triple<JSONObject, JSONObject, List<JSONObject>> {
        val project = projectArg(args)
        val lib = requireBuiltGraphics(project)
        val width = intArg(args, "width", 640, 16, 16384)
        val height = intArg(args, "height", 480, 16, 16384)
        if (width.toLong() * height.toLong() > MAX_PIXELS) {
            throw McpToolException("size_too_large", "Requested ${width}x${height} exceeds the 4 MP limit ($MAX_PIXELS pixels)")
        }
        val timeoutMs = longArg(args, "timeoutMs", 10_000L, 1000L, 30_000L)
        val timeOffset = longArg(args, "time_offset_ms", 0L, 0L, timeoutMs)
        val frameIndex = intArg(args, "frame_index", 0, 0, 100_000)
        if (frameIndex > 0 && timeOffset > 0) {
            throw McpToolException("invalid_argument", "Use either frame_index or time_offset_ms, not both")
        }
        val requestId = "shot-${System.nanoTime()}"
        val dir = File(context.filesDir, "mcp/gfx/$requestId").apply { mkdirs() }
        val payload = JSONObject()
            .put("requestId", requestId)
            .put("mode", "screenshot")
            .put("project", project.name)
            .put("program", lib.absolutePath)
            .put("width", width)
            .put("height", height)
            .put("timeoutMs", timeoutMs)
            .put("timeOffsetMs", timeOffset)
            .put("frameIndex", frameIndex)
            .put("resultPath", File(dir, "result.txt").absolutePath)
        val resp = HeadlessGfxClient.request(context, payload, timeoutMs + 5000)
        if (!resp.optBoolean("ok")) throw errorFromResponse(resp)
        val meta = resp.optJSONObject("metadata") ?: throw McpToolException("internal_error", "Missing screenshot metadata")
        val pngPrivate = File(resp.optString("pngPrivate"))
        if (!pngPrivate.isFile) throw McpToolException("internal_error", "Headless screenshot file missing")
        val png = runCatching { pngPrivate.readBytes() }.getOrElse {
            throw McpToolException("internal_error", "Could not read headless screenshot")
        }
        runCatching { pngPrivate.delete() }
        if (png.size > HeadlessGraphicsService.MAX_PNG_BYTES) {
            throw McpToolException("screenshot_too_large", "PNG exceeds 8 MiB; reduce width/height")
        }
        val clean = sanitizeJson(meta) as JSONObject
        val imageBlock = JSONObject()
            .put("type", "image")
            .put("mimeType", "image/png")
            .put("data", Base64.encodeToString(png, Base64.NO_WRAP))
        return Triple(clean, clean, listOf(imageBlock))
    }

    private fun frameStats(args: JSONObject): Triple<JSONObject, JSONObject, List<JSONObject>> {
        val project = projectArg(args)
        val lib = requireBuiltGraphics(project)
        val width = intArg(args, "width", 640, 16, 16384)
        val height = intArg(args, "height", 480, 16, 16384)
        if (width.toLong() * height.toLong() > MAX_PIXELS) {
            throw McpToolException("size_too_large", "Requested ${width}x${height} exceeds the 4 MP limit")
        }
        val window = intArg(args, "measurement_window_ms", 3000, 500, 10_000)
        val requestId = "stats-${System.nanoTime()}"
        val dir = File(context.filesDir, "mcp/gfx/$requestId").apply { mkdirs() }
        val statsPath = File(dir, "stats.json").absolutePath
        val payload = JSONObject()
            .put("requestId", requestId)
            .put("mode", "frame_stats")
            .put("project", project.name)
            .put("program", lib.absolutePath)
            .put("width", width)
            .put("height", height)
            .put("measurementWindowMs", window)
            .put("timeoutMs", 15_000L)
            .put("resultPath", File(dir, "result.txt").absolutePath)
            .put("statsPath", statsPath)
        val resp = HeadlessGfxClient.request(context, payload, window + 20_000L)
        if (!resp.optBoolean("ok")) throw errorFromResponse(resp)
        val stats = resp.optJSONObject("stats") ?: throw McpToolException("stats_unavailable", "No frame stats produced")
        val clean = sanitizeJson(stats) as JSONObject
        return Triple(clean, clean, emptyList())
    }

    private fun gfxStatus(args: JSONObject): Triple<JSONObject, JSONObject, List<JSONObject>> {
        val root = GfxStatusStore.read(context)
        val am = context.getSystemService(ActivityManager::class.java)
        val processes = am?.runningAppProcesses?.map { it.processName }?.toSet() ?: emptySet()
        val gfxAlive = processes.contains("${context.packageName}:gfx")
        val shotAlive = processes.contains("${context.packageName}:gfxshot")
        val visible = root.getJSONObject("visible")
        val headless = root.getJSONObject("headless")
        visible.put("processAlive", gfxAlive)
        headless.put("processAlive", shotAlive)
        if (!gfxAlive && visible.optString("state") == "running") {
            visible.put("state", "crashed").put("lastCrashReason", "process exited without an outcome")
        }
        if (!shotAlive && headless.optString("state") == "running") {
            headless.put("state", "crashed").put("lastCrashReason", "headless process exited without an outcome")
        }
        val out = JSONObject()
            .put("visible", visible)
            .put("headless", headless)
            .put("processes", JSONObject().put("gfx", gfxAlive).put("gfxshot", shotAlive))
        if (args.has("project") && !args.isNull("project")) {
            val name = args.optString("project")
            out.put(
                "project",
                JSONObject()
                    .put("name", name)
                    .put("visibleRunning", gfxAlive && visible.optString("project") == name && visible.optString("state") == "running")
                    .put("headlessRunning", shotAlive && headless.optString("project") == name && headless.optString("state") == "running"),
            )
        }
        val clean = sanitizeJson(out) as JSONObject
        return Triple(clean, clean, emptyList())
    }

    private fun requireBuiltGraphics(project: ProjectManager.Project): File {
        if (project.kind != ProjectManager.Kind.Graphics) {
            throw McpToolException("project_not_graphics", "Project \"${project.name}\" is not a graphics project")
        }
        val tc = toolchain() ?: throw McpToolException("toolchain_not_installed", "Rust toolchain is not installed")
        val lib = File(
            ProjectBuilder.targetDir(context),
            "${tc.triple}/debug/lib${project.name.replace('-', '_')}.so",
        )
        if (!lib.isFile) throw McpToolException("build_required", "Graphics project is not built yet; call build first")
        val newestSource = project.dir.walkTopDown()
            .filter { it.isFile && (it.name == "Cargo.toml" || it.name == "Cargo.lock" || it.extension == "rs") }
            .maxOfOrNull { it.lastModified() } ?: 0L
        if (newestSource > lib.lastModified()) {
            throw McpToolException("build_required", "Graphics project sources changed since the last build; call build first")
        }
        val busy = domain.busy.kindOf(project.name)
        if (busy != null && busy != "graphics") {
            throw McpToolException("project_busy", "Project is busy ($busy)")
        }
        val cacheBusy = domain.busy.kindOf(McpJobManager.CACHE_BUSY_KEY)
        if (cacheBusy != null) {
            throw McpToolException("project_busy", "Build cache is busy ($cacheBusy)")
        }
        return lib
    }

    private fun toolchain(): ToolchainManager.Installed? {
        val abi = ToolchainManager.abiFor(android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "") ?: return null
        return ToolchainManager(context.filesDir, abi).installedOrNull()
            ?: ToolchainManager(File(context.filesDir, "validation"), abi).installedOrNull()
    }

    private fun projectArg(args: JSONObject): ProjectManager.Project {
        val name = stringArg(args, "project")
        return domain.projects.list().firstOrNull { it.name == name }
            ?: throw McpToolException("project_not_found", "Project not found: $name")
    }

    private fun errorFromResponse(resp: JSONObject): McpToolException {
        val code = resp.optString("code").ifEmpty { "internal_error" }
        var msg = resp.optString("message").ifEmpty { code }
        resp.optString("outcome").takeIf { it.isNotEmpty() && !msg.contains(it) }?.let { msg = "$msg ($it)" }
        return McpToolException(code, sanitizeText(msg))
    }

    private fun sanitizeJson(value: Any?): Any? = when (value) {
        is JSONObject -> {
            val out = JSONObject()
            val keys = value.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out.put(k, if (k == "data" && value.optString("type") == "image") value.opt(k) else sanitizeJson(value.opt(k)))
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
        val filesDir = context.filesDir.absolutePath
        s = s.replace("$filesDir/", "<app>/").replace(filesDir, "<app>")
        val nativeDir = context.applicationInfo.nativeLibraryDir
        s = s.replace("$nativeDir/", "<native>/").replace(nativeDir, "<native>")
        if (tokenText.isNotEmpty()) s = s.replace(tokenText, "<token>")
        return s
    }

    private fun stringArg(args: JSONObject, name: String): String {
        val v = args.opt(name)
        if (v !is String) throw McpToolException("invalid_argument", "Missing or invalid string argument: $name")
        return v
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

    private fun longArg(args: JSONObject, name: String, default: Long, min: Long, max: Long): Long {
        if (!args.has(name) || args.isNull(name)) return default
        val v = args.opt(name)
        val l = when (v) {
            is Number -> v.toLong()
            is String -> v.toLongOrNull() ?: throw McpToolException("invalid_argument", "$name must be an integer")
            else -> throw McpToolException("invalid_argument", "$name must be an integer")
        }
        if (l < min || l > max) throw McpToolException("invalid_argument", "$name out of range")
        return l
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

    private fun errorResult(e: McpToolException): McpToolResult {
        val err = JSONObject().put("code", e.code).put("message", e.message ?: e.code)
        e.details?.let { err.put("details", it) }
        val structured = JSONObject().put("error", err)
        return McpToolResult(e.message ?: e.code, structured, isError = true)
    }

    companion object {
        const val MAX_PIXELS = 4_194_304L
    }
}
