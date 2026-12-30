package org.rusty.app.mcp

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import org.rusty.app.projects.ProjectBusyRegistry
import org.rusty.app.projects.ProjectImportRules
import org.rusty.app.projects.ProjectManager

data class McpToolResult(
    val text: String,
    val structured: JSONObject,
    val isError: Boolean = false,
    /** Extra MCP content blocks (e.g. image/png for screenshot_graphics). */
    val extraContent: List<JSONObject> = emptyList(),
)

interface McpToolHandler {
    fun definitions(): List<JSONObject>
    fun callTool(name: String, arguments: JSONObject): McpToolResult
}

class McpToolException(
    val code: String,
    message: String,
    val details: JSONObject? = null,
) : Exception(message)

/**
 * Pure JVM implementation of all M2a project/file tools. Every path goes through the
 * shared ProjectManager and project-relative path safety; no Android dependencies.
 */
class McpTools(
    private val manager: ProjectManager,
    private val busy: ProjectBusyRegistry,
    private val sdkDir: () -> File? = { null },
    private val maxFileBytes: Long = ProjectImportRules.MAX_FILE_BYTES,
    private val maxResponseBytes: Int = 256 * 1024,
    private val guideText: () -> String = { "" },
) : McpToolHandler {

    override fun definitions(): List<JSONObject> = listOf(
        tool(
            "get_guide",
            "Read rusty-guide.md: rules, project layout, wrapper rules and the Rusty API. Read before writing or editing code.",
            emptyMap(),
        ),
        tool("list_projects", "List Rusty projects stored on this device.", emptyMap()),
        tool(
            "create_project",
            "Create a Rusty project (use a graphics template only when the toolchain SDK is installed).",
            mapOf(
                "name" to prop("string", "Project name (short names like g, i, o are valid)."),
                "template" to JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray(listOf("terminal", "graphics_triangle", "graphics_clear", "graphics_3d")))
                    .put("description", "Template; defaults to terminal."),
            ),
            required = listOf("name"),
        ),
        tool(
            "open_project",
            "Mark a project as most recently opened and return its metadata.",
            mapOf("name" to prop("string", "Project name.")),
            required = listOf("name"),
        ),
        tool(
            "import_project",
            "Import a Cargo project from a JSON file map as a copy (same validation as SAF import).",
            mapOf(
                "name" to prop("string", "New project name."),
                "files" to JSONObject()
                    .put("type", "object")
                    .put("additionalProperties", JSONObject().put("type", "string"))
                    .put("description", "Map of project-relative path to UTF-8 text content."),
            ),
            required = listOf("name", "files"),
        ),
        tool(
            "delete_project",
            "Delete a project and its files. No confirmation; fails with project_busy while building/running.",
            mapOf("name" to prop("string", "Project name.")),
            required = listOf("name"),
        ),
        tool(
            "file_tree",
            "List editable project files (Cargo.toml and src/*.rs except src/lib.rs), paginated.",
            mapOf(
                "project" to prop("string", "Project name."),
                "offset" to prop("integer", "Start offset (default 0)."),
                "limit" to prop("integer", "Page size (default 200, max 1000)."),
            ),
            required = listOf("project"),
        ),
        tool(
            "read_file",
            "Read an editable file from disk (never unsaved editor text), with line pagination.",
            mapOf(
                "project" to prop("string", "Project name."),
                "path" to prop("string", "Project-relative path."),
                "offsetLine" to prop("integer", "1-based start line (default 1)."),
                "limitLines" to prop("integer", "Max lines (default 400, max 2000)."),
            ),
            required = listOf("project", "path"),
        ),
        tool(
            "write_file",
            "Atomically replace an existing editable file with UTF-8 content.",
            mapOf(
                "project" to prop("string", "Project name."),
                "path" to prop("string", "Project-relative path."),
                "content" to prop("string", "Full UTF-8 content."),
            ),
            required = listOf("project", "path", "content"),
        ),
        tool(
            "patch_file",
            "Exact-match replace in an existing editable file; ambiguous matches fail unless replaceAll is true.",
            mapOf(
                "project" to prop("string", "Project name."),
                "path" to prop("string", "Project-relative path."),
                "old" to prop("string", "Exact non-empty text to find."),
                "new" to prop("string", "Replacement text."),
                "replaceAll" to prop("boolean", "Replace every match (default false)."),
            ),
            required = listOf("project", "path", "old", "new"),
        ),
        tool(
            "create_file",
            "Atomically create a new editable file (fails if it already exists).",
            mapOf(
                "project" to prop("string", "Project name."),
                "path" to prop("string", "Project-relative path."),
                "content" to prop("string", "Optional initial UTF-8 content."),
            ),
            required = listOf("project", "path"),
        ),
        tool(
            "rename_file",
            "Rename an editable file; protected files are rejected; project_busy while building/running.",
            mapOf(
                "project" to prop("string", "Project name."),
                "from" to prop("string", "Existing project-relative path."),
                "to" to prop("string", "New project-relative path."),
            ),
            required = listOf("project", "from", "to"),
        ),
        tool(
            "delete_file",
            "Delete an editable file. No confirmation; protected files rejected; project_busy while building/running.",
            mapOf(
                "project" to prop("string", "Project name."),
                "path" to prop("string", "Project-relative path."),
            ),
            required = listOf("project", "path"),
        ),
    )

    override fun callTool(name: String, arguments: JSONObject): McpToolResult {
        return try {
            val structured = when (name) {
                "get_guide" -> getGuide()
                "list_projects" -> listProjects()
                "create_project" -> createProject(arguments)
                "open_project" -> openProject(arguments)
                "import_project" -> importProject(arguments)
                "delete_project" -> deleteProject(arguments)
                "file_tree" -> fileTree(arguments)
                "read_file" -> readFile(arguments)
                "write_file" -> writeFile(arguments)
                "patch_file" -> patchFile(arguments)
                "create_file" -> createFile(arguments)
                "rename_file" -> renameFile(arguments)
                "delete_file" -> deleteFile(arguments)
                else -> throw McpToolException("unknown_tool", "Unknown tool: $name")
            }
            McpToolResult(structured.toString(), structured, isError = false)
        } catch (e: McpToolException) {
            errorResult(e)
        } catch (t: Throwable) {
            errorResult(McpToolException("internal_error", t.message ?: t.javaClass.simpleName))
        }
    }

    private fun errorResult(e: McpToolException): McpToolResult = McpErrors.result(e)

    private fun getGuide(): JSONObject {
        val text = guideText()
        if (text.isBlank()) {
            throw McpToolException("internal_error", "Rusty guide is not bundled in this build.")
        }
        return JSONObject().put("format", "markdown").put("guide", text)
    }

    private fun listProjects(): JSONObject {
        val arr = JSONArray()
        for (p in manager.list()) {
            arr.put(JSONObject().put("name", p.name).put("kind", p.kind.name.lowercase()))
        }
        return JSONObject().put("projects", arr)
    }

    private fun createProject(args: JSONObject): JSONObject {
        val name = stringArg(args, "name")
        val templateArg = args.optString("template", "terminal")
        val template = when (templateArg) {
            "", "terminal" -> ProjectManager.Template.TerminalHello
            "graphics_triangle" -> ProjectManager.Template.GraphicsTriangle
            "graphics_clear" -> ProjectManager.Template.GraphicsClearColor
            "graphics_3d" -> ProjectManager.Template.Graphics3D
            else -> throw McpToolException("invalid_argument", "Unknown template: $templateArg")
        }
        val sdk = if (template.graphics) {
            sdkDir() ?: throw McpToolException("toolchain_not_installed", "Graphics template requires an installed toolchain SDK.")
        } else null
        val sanitized = try {
            ProjectImportRules.sanitizeName(name)
        } catch (e: ProjectImportRules.ImportFailure) {
            throw McpToolException(e.code, e.message ?: "Invalid project name")
        }
        val dir = File(manager.projectsDir, sanitized)
        if (dir.exists()) {
            throw McpToolException("project_exists", "Project \"$sanitized\" already exists")
        }
        val project = try {
            manager.create(name, template, sdk)
        } catch (e: IllegalArgumentException) {
            val msg = e.message ?: "Invalid project"
            throw McpToolException(if (msg.contains("already exists")) "project_exists" else "invalid_argument", msg)
        }
        return projectJson(project)
    }

    private fun openProject(args: JSONObject): JSONObject {
        val project = projectArg(args)
        manager.markOpened(project)
        return projectJson(project)
    }

    private fun importProject(args: JSONObject): JSONObject {
        val name = stringArg(args, "name")
        val filesObj = args.optJSONObject("files")
            ?: throw McpToolException("invalid_argument", "files must be an object mapping paths to text")
        val files = LinkedHashMap<String, String>()
        for (key in filesObj.keys()) {
            val value = filesObj.opt(key)
            if (value !is String) throw McpToolException("invalid_argument", "files[$key] must be a string")
            files[key] = value
        }
        val project = try {
            ProjectImportRules.importFromFiles(manager.projectsDir, name, files)
        } catch (e: ProjectImportRules.ImportFailure) {
            throw McpToolException(e.code, e.message ?: "Import failed")
        }
        return projectJson(project)
    }

    private fun deleteProject(args: JSONObject): JSONObject {
        val project = projectArg(args)
        ensureNotBusy(project)
        manager.delete(project)
        return JSONObject().put("deleted", project.name)
    }

    private fun fileTree(args: JSONObject): JSONObject {
        val project = projectArg(args)
        val offset = intArg(args, "offset", 0, 0, Int.MAX_VALUE)
        val limit = intArg(args, "limit", 200, 1, 1000)
        val all = manager.listFiles(project)
            .mapNotNull { rel ->
                val file = manager.safeResolveNoSymlink(project, rel) ?: return@mapNotNull null
                if (!file.isFile) return@mapNotNull null
                JSONObject().put("path", rel).put("sizeBytes", file.length()).put("kind", "file")
            }
            .sortedBy { it.getString("path") }
        val total = all.size
        val end = minOf(total, offset + limit)
        val entries = JSONArray()
        if (offset < total) {
            for (i in offset until end) entries.put(all[i])
        }
        val truncated = end < total
        val result = JSONObject()
            .put("entries", entries)
            .put("total", total)
            .put("offset", offset)
            .put("limit", limit)
            .put("truncated", truncated)
        if (truncated) result.put("nextOffset", end)
        return result
    }

    private fun readFile(args: JSONObject): JSONObject {
        val project = projectArg(args)
        val path = stringArg(args, "path")
        val file = editableFile(project, path, mustExist = true)
        val text = readTextForTool(file, path)
        val totalLines = lineCount(text)
        val offsetLine = intArg(args, "offsetLine", 1, 1, Int.MAX_VALUE)
        val limitLines = intArg(args, "limitLines", 400, 1, 2000)
        if (totalLines == 0) {
            return JSONObject()
                .put("path", path)
                .put("content", "")
                .put("startLine", 0)
                .put("endLine", 0)
                .put("totalLines", 0)
                .put("eol", eolName(text))
                .put("truncated", false)
        }
        if (offsetLine > totalLines) {
            throw McpToolException("invalid_argument", "offsetLine $offsetLine is beyond totalLines $totalLines")
        }
        val starts = lineStarts(text)
        var startIndex = offsetLine - 1
        var endIndex = minOf(totalLines, startIndex + limitLines)
        var truncated = endIndex < totalLines
        var content = sliceLines(text, starts, startIndex, endIndex)
        while (content.toByteArray(Charsets.UTF_8).size > maxResponseBytes && endIndex > startIndex + 1) {
            endIndex--
            truncated = true
            content = sliceLines(text, starts, startIndex, endIndex)
        }
        if (content.toByteArray(Charsets.UTF_8).size > maxResponseBytes) {
            // A single very long line: return a byte-bounded prefix and mark truncated.
            val prefix = StringBuilder()
            var used = 0
            for (ch in content) {
                val bytes = ch.toString().toByteArray(Charsets.UTF_8).size
                if (used + bytes > maxResponseBytes) break
                prefix.append(ch)
                used += bytes
            }
            content = prefix.toString()
            truncated = true
        }
        val result = JSONObject()
            .put("path", path)
            .put("content", content)
            .put("startLine", startIndex + 1)
            .put("endLine", endIndex)
            .put("totalLines", totalLines)
            .put("eol", eolName(text))
            .put("truncated", truncated)
        if (truncated) result.put("nextOffsetLine", endIndex + 1)
        return result
    }

    private fun writeFile(args: JSONObject): JSONObject {
        val project = projectArg(args)
        val path = stringArg(args, "path")
        val content = stringArg(args, "content")
        val file = editableFile(project, path, mustExist = true)
        validateContentSize(content, path)
        try {
            manager.writeFile(project, path, content)
        } catch (e: Exception) {
            throw McpToolException("write_failed", e.message ?: "Write failed")
        }
        return fileResult(path, file)
    }

    private fun patchFile(args: JSONObject): JSONObject {
        val project = projectArg(args)
        val path = stringArg(args, "path")
        val old = stringArg(args, "old")
        val new = stringArg(args, "new")
        if (old.isEmpty()) throw McpToolException("invalid_argument", "old must not be empty")
        val replaceAll = args.optBoolean("replaceAll", false)
        val file = editableFile(project, path, mustExist = true)
        val content = readTextForTool(file, path)
        val matches = countMatches(content, old)
        if (matches == 0) {
            throw McpToolException("no_match", "No exact match for old text in $path")
        }
        if (matches > 1 && !replaceAll) {
            throw McpToolException(
                "ambiguous_match",
                "old text matches $matches times in $path; add context or set replaceAll:true",
                JSONObject().put("matches", matches),
            )
        }
        val updated = if (replaceAll) content.replace(old, new) else content.replaceFirst(old, new)
        validateContentSize(updated, path)
        try {
            manager.writeFile(project, path, updated)
        } catch (e: Exception) {
            throw McpToolException("write_failed", e.message ?: "Write failed")
        }
        return fileResult(path, file)
            .put("replacements", if (replaceAll) matches else 1)
    }

    private fun createFile(args: JSONObject): JSONObject {
        val project = projectArg(args)
        val path = stringArg(args, "path")
        val content = if (args.has("content") && !args.isNull("content")) stringArg(args, "content") else ""
        val file = editableFile(project, path, mustExist = false)
        if (file.exists()) throw McpToolException("file_exists", "File already exists: $path")
        validateContentSize(content, path)
        file.parentFile?.mkdirs()
        try {
            manager.writeFile(project, path, content)
        } catch (e: Exception) {
            throw McpToolException("write_failed", e.message ?: "Write failed")
        }
        return fileResult(path, file)
    }

    private fun renameFile(args: JSONObject): JSONObject {
        val project = projectArg(args)
        val from = stringArg(args, "from")
        val to = stringArg(args, "to")
        if (from == to) throw McpToolException("invalid_argument", "Source and destination are the same: $from")
        ensureNotBusy(project)
        val src = editableFile(project, from, mustExist = true)
        if (isMcpProtected(from)) throw McpToolException("protected_file", "Cannot rename $from")
        if (isMcpProtected(to)) throw McpToolException("protected_file", "Cannot rename onto protected path $to")
        val dst = editableFile(project, to, mustExist = false)
        if (dst.exists()) throw McpToolException("file_exists", "File already exists: $to")
        dst.parentFile?.mkdirs()
        if (!src.renameTo(dst)) throw McpToolException("write_failed", "Rename failed")
        return JSONObject().put("from", from).put("to", to)
    }

    private fun deleteFile(args: JSONObject): JSONObject {
        val project = projectArg(args)
        val path = stringArg(args, "path")
        ensureNotBusy(project)
        val file = editableFile(project, path, mustExist = true)
        if (isMcpProtected(path)) throw McpToolException("protected_file", "Cannot delete $path")
        if (!file.delete()) throw McpToolException("write_failed", "Delete failed: $path")
        return JSONObject().put("deleted", path)
    }

    private fun isMcpProtected(path: String): Boolean =
        manager.isProtected(path) || path == "src/main.rs"

    private fun projectArg(args: JSONObject): ProjectManager.Project {
        val name = if (args.has("project")) stringArg(args, "project") else stringArg(args, "name")
        return manager.list().firstOrNull { it.name == name }
            ?: throw McpToolException("project_not_found", "Project not found: $name")
    }

    private fun projectJson(project: ProjectManager.Project): JSONObject =
        JSONObject().put("project", JSONObject().put("name", project.name).put("kind", project.kind.name.lowercase()))

    private fun editableFile(project: ProjectManager.Project, rawPath: String, mustExist: Boolean): File {
        val rel = normalizeToolPath(rawPath)
        if (!manager.isEditable(rel)) throw McpToolException("not_editable", "Not an editable file: $rel")
        val symlink = hasSymlinkComponent(project, rel)
        if (symlink) throw McpToolException("symlink_not_allowed", "Symlink path is not allowed: $rel")
        val file = manager.safeResolve(project, rel)
            ?: throw McpToolException("path_escape", "Path escapes the project: $rel")
        if (mustExist) {
            if (!file.exists()) throw McpToolException("file_not_found", "File not found: $rel")
            if (!file.isFile) throw McpToolException("not_a_file", "Not a file: $rel")
        }
        return file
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

    private fun hasSymlinkComponent(project: ProjectManager.Project, rel: String): Boolean {
        var cur = project.dir
        for (part in rel.split('/')) {
            cur = File(cur, part)
            if (Files.isSymbolicLink(cur.toPath())) return true
        }
        return false
    }

    private fun readTextForTool(file: File, path: String): String {
        if (file.length() > maxFileBytes) throw McpToolException("file_too_large", "File exceeds 1 MiB: $path")
        val bytes = file.readBytes()
        if (bytes.size > maxFileBytes) throw McpToolException("file_too_large", "File exceeds 1 MiB: $path")
        if (bytes.any { it == 0.toByte() }) throw McpToolException("binary_file", "Binary file is not supported: $path")
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: Exception) {
            throw McpToolException("invalid_utf8", "File is not valid UTF-8: $path")
        }
    }

    private fun validateContentSize(content: String, path: String) {
        if (content.contains('\u0000')) throw McpToolException("binary_file", "NUL bytes are not supported: $path")
        if (content.toByteArray(Charsets.UTF_8).size > maxFileBytes) {
            throw McpToolException("file_too_large", "File exceeds 1 MiB: $path")
        }
    }

    private fun fileResult(path: String, file: File): JSONObject =
        JSONObject().put("path", path).put("sizeBytes", file.length()).put("mtimeMs", file.lastModified())

    private fun ensureNotBusy(project: ProjectManager.Project) {
        val kind = busy.kindOf(project.name)
        if (kind != null) {
            throw McpToolException(
                "project_busy",
                "Project ${project.name} is busy ($kind); stop the build/run first",
                JSONObject().put("active", kind),
            )
        }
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

    private fun lineCount(text: String): Int {
        if (text.isEmpty()) return 0
        val nl = text.count { it == '\n' }
        return if (text.endsWith('\n')) nl else nl + 1
    }

    private fun lineStarts(text: String): IntArray {
        val starts = ArrayList<Int>()
        starts.add(0)
        for (i in text.indices) {
            if (text[i] == '\n' && i + 1 < text.length) starts.add(i + 1)
        }
        return starts.toIntArray()
    }

    private fun sliceLines(text: String, starts: IntArray, startIndex: Int, endIndex: Int): String {
        val start = if (startIndex < starts.size) starts[startIndex] else text.length
        val end = if (endIndex < starts.size) starts[endIndex] else text.length
        return if (start >= end) "" else text.substring(start, end)
    }

    private fun eolName(text: String): String = when {
        text.contains("\r\n") -> "crlf"
        text.contains('\n') -> "lf"
        text.contains('\r') -> "cr"
        else -> "none"
    }

    private fun countMatches(text: String, needle: String): Int {
        var count = 0
        var from = 0
        while (true) {
            val idx = text.indexOf(needle, from)
            if (idx < 0) break
            count++
            from = idx + needle.length
        }
        return count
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
