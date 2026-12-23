package org.rusty.app.mcp

import android.content.Context
import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import org.rusty.app.RustyDomain
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainManager

/** M3b rust-analyzer tools: get_diagnostics, complete, goto_definition. */
class McpM3bTools(
    private val context: Context,
    private val domain: RustyDomain,
) : McpToolHandler {
    private val analyzer: RustAnalyzerClient get() = domain.analyzer
    private val projects: ProjectManager get() = domain.projects

    private val tokenText: String by lazy {
        runCatching {
            val f = McpTokenStore.tokenFile(context)
            if (f.isFile) f.readText().trim() else ""
        }.getOrDefault("")
    }

    override fun definitions(): List<JSONObject> = listOf(
        tool(
            "get_diagnostics",
            "Get rust-analyzer diagnostics for a project (or one file), normalized to project-relative file:line:column.",
            mapOf(
                "project" to prop("string", "Project name."),
                "path" to prop("string", "Optional project-relative .rs file; defaults to all editable .rs files."),
                "timeoutMs" to prop("integer", "Optional bounded timeout in ms (1000-120000, default 60000)."),
            ),
            required = listOf("project"),
        ),
        tool(
            "complete",
            "Get rust-analyzer completions at a file position (1-based line/column).",
            mapOf(
                "project" to prop("string", "Project name."),
                "path" to prop("string", "Project-relative editable .rs file."),
                "line" to prop("integer", "1-based line."),
                "column" to prop("integer", "1-based UTF-16 column."),
                "limit" to prop("integer", "Max items (default 50, max 100)."),
                "timeoutMs" to prop("integer", "Optional bounded timeout in ms (1000-120000, default 60000)."),
            ),
            required = listOf("project", "path", "line", "column"),
        ),
        tool(
            "goto_definition",
            "Get the definition location(s) for the symbol at a file position (1-based line/column).",
            mapOf(
                "project" to prop("string", "Project name."),
                "path" to prop("string", "Project-relative editable .rs file."),
                "line" to prop("integer", "1-based line."),
                "column" to prop("integer", "1-based UTF-16 column."),
                "timeoutMs" to prop("integer", "Optional bounded timeout in ms (1000-120000, default 60000)."),
            ),
            required = listOf("project", "path", "line", "column"),
        ),
    )

    override fun callTool(name: String, arguments: JSONObject): McpToolResult {
        return try {
            val structured = when (name) {
                "get_diagnostics" -> getDiagnostics(arguments)
                "complete" -> complete(arguments)
                "goto_definition" -> gotoDefinition(arguments)
                else -> throw McpToolException("unknown_tool", "Unknown tool: $name")
            }
            McpToolResult(structured.toString(), structured, isError = false)
        } catch (e: McpToolException) {
            errorResult(e)
        } catch (e: AnalyzerException) {
            errorResult(McpToolException(e.code, sanitizeText(e.message ?: e.code, null, null)))
        } catch (t: Throwable) {
            errorResult(McpToolException("internal_error", sanitizeText(t.message ?: t.javaClass.simpleName, null, null)))
        }
    }

    private fun getDiagnostics(args: JSONObject): JSONObject {
        val project = projectArg(args)
        val toolchain = requireAnalyzer()
        val timeoutMs = longArg(args, "timeoutMs", RustAnalyzerClient.DEFAULT_TIMEOUT_MS, 1000, RustAnalyzerClient.MAX_TIMEOUT_MS)
        val path = optionalString(args, "path")
        val paths = if (path != null) {
            listOf(validateSourceFile(project, path))
        } else {
            val all = projects.listFiles(project).filter { it.endsWith(".rs") }
            if (all.isEmpty()) listOf("src/main.rs") else all
        }
        val result = sanitizeJson(analyzer.diagnostics(project, toolchain, paths, timeoutMs), project, toolchain) as JSONObject
        if (path != null) result.put("path", paths.first())
        return result
    }

    private fun complete(args: JSONObject): JSONObject {
        val project = projectArg(args)
        val toolchain = requireAnalyzer()
        val path = validateSourceFile(project, stringArg(args, "path"))
        val line = requiredIntArg(args, "line", 1, Int.MAX_VALUE)
        val column = requiredIntArg(args, "column", 1, Int.MAX_VALUE)
        val limit = intArg(args, "limit", 50, 1, 100)
        val timeoutMs = longArg(args, "timeoutMs", RustAnalyzerClient.DEFAULT_TIMEOUT_MS, 1000, RustAnalyzerClient.MAX_TIMEOUT_MS)
        validatePosition(project, path, line, column)
        val result = analyzer.complete(project, toolchain, path, line, column, limit, timeoutMs)
        return sanitizeJson(result, project, toolchain) as JSONObject
    }

    private fun gotoDefinition(args: JSONObject): JSONObject {
        val project = projectArg(args)
        val toolchain = requireAnalyzer()
        val path = validateSourceFile(project, stringArg(args, "path"))
        val line = requiredIntArg(args, "line", 1, Int.MAX_VALUE)
        val column = requiredIntArg(args, "column", 1, Int.MAX_VALUE)
        val timeoutMs = longArg(args, "timeoutMs", RustAnalyzerClient.DEFAULT_TIMEOUT_MS, 1000, RustAnalyzerClient.MAX_TIMEOUT_MS)
        validatePosition(project, path, line, column)
        val result = analyzer.gotoDefinition(project, toolchain, path, line, column, timeoutMs)
        return sanitizeJson(result, project, toolchain) as JSONObject
    }

    private fun requireAnalyzer(): ToolchainManager.Installed {
        val abi = ToolchainManager.abiFor(android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "")
            ?: throw McpToolException("toolchain_not_installed", "Unsupported device ABI")
        val production = ToolchainManager(context.filesDir, abi).installedOrNull()
        val validation = ToolchainManager(File(context.filesDir, "validation"), abi).installedOrNull()
        // Prefer whichever installed toolchain actually ships rust-analyzer (an older
        // production install may coexist with an imported validation toolchain).
        val tc = listOfNotNull(production, validation).firstOrNull { it.hasAnalyzer }
            ?: production ?: validation
            ?: throw McpToolException("toolchain_not_installed", "Rust toolchain is not installed; install it in Rusty first.")
        if (!analyzer.isAvailable(tc)) {
            throw McpToolException("analyzer_unavailable", sanitizeText(analyzer.unavailableMessage(tc), null, tc))
        }
        return tc
    }

    private fun projectArg(args: JSONObject): ProjectManager.Project {
        val name = stringArg(args, "project")
        return projects.list().firstOrNull { it.name == name }
            ?: throw McpToolException("project_not_found", "Project not found: $name")
    }

    private fun validateSourceFile(project: ProjectManager.Project, rawPath: String): String {
        val rel = normalizeToolPath(rawPath)
        if (!projects.isEditable(rel) || !rel.endsWith(".rs")) {
            throw McpToolException("not_editable", "Not an editable Rust source file: $rel")
        }
        var cur = project.dir
        for (part in rel.split('/')) {
            cur = File(cur, part)
            if (Files.isSymbolicLink(cur.toPath())) {
                throw McpToolException("symlink_not_allowed", "Symlink path is not allowed: $rel")
            }
        }
        val file = projects.safeResolve(project, rel)
            ?: throw McpToolException("path_escape", "Path escapes the project: $rel")
        if (!file.exists()) throw McpToolException("file_not_found", "File not found: $rel")
        if (!file.isFile) throw McpToolException("not_a_file", "Not a file: $rel")
        return rel
    }

    private fun normalizeToolPath(raw: String): String {
        val p = raw.trim().replace('\\', '/')
        if (p.isEmpty() || p.contains('\u0000')) throw McpToolException("invalid_path", "Invalid path")
        if (p.startsWith("/")) throw McpToolException("path_escape", "Absolute paths are not allowed: $p")
        val parts = p.split('/')
        if (parts.any { it == ".." }) throw McpToolException("path_escape", "Path traversal is not allowed: $p")
        if (parts.any { it.isEmpty() || it == "." }) throw McpToolException("invalid_path", "Invalid path: $p")
        return parts.joinToString("/")
    }

    private fun validatePosition(project: ProjectManager.Project, rel: String, line: Int, column: Int) {
        val text = projects.readFile(project, rel)
        val lines = text.split('\n')
        val logical = if (lines.isNotEmpty() && lines.last().isEmpty()) lines.dropLast(1) else lines
        if (line > logical.size) {
            throw McpToolException("invalid_argument", "line $line is beyond the file's ${logical.size} lines")
        }
        val lineLength = logical[line - 1].removeSuffix("\r").length
        if (column > lineLength + 1) {
            throw McpToolException(
                "invalid_argument",
                "column $column is beyond line $line (length $lineLength; max ${lineLength + 1})",
            )
        }
    }

    private fun sanitizeJson(value: Any?, project: ProjectManager.Project?, toolchain: ToolchainManager.Installed?): Any? =
        when (value) {
            is JSONObject -> {
                val out = JSONObject()
                val keys = value.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    out.put(k, sanitizeJson(value.opt(k), project, toolchain))
                }
                out
            }
            is JSONArray -> {
                val out = JSONArray()
                for (i in 0 until value.length()) out.put(sanitizeJson(value.opt(i), project, toolchain))
                out
            }
            is String -> sanitizeText(value, project, toolchain)
            else -> value
        }

    private fun sanitizeText(text: String, project: ProjectManager.Project?, toolchain: ToolchainManager.Installed?): String {
        var s = text
        project?.let { p ->
            val dir = p.dir.absolutePath
            s = s.replace("$dir/", "").replace(dir, "")
        }
        val filesDir = context.filesDir.absolutePath
        s = s.replace("$filesDir/", "<app>/").replace(filesDir, "<app>")
        toolchain?.let { tc ->
            val prefix = tc.prefix.absolutePath
            s = s.replace("$prefix/", "<toolchain>/").replace(prefix, "<toolchain>")
        }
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

    private fun optionalString(args: JSONObject, name: String): String? {
        if (!args.has(name) || args.isNull(name)) return null
        val v = args.opt(name)
        if (v !is String) throw McpToolException("invalid_argument", "$name must be a string")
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

    private fun requiredIntArg(args: JSONObject, name: String, min: Int, max: Int): Int {
        if (!args.has(name) || args.isNull(name)) {
            throw McpToolException("invalid_argument", "Missing integer argument: $name")
        }
        return intArg(args, name, min, min, max)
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
}
