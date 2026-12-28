package org.rusty.app.projects

import java.io.File

/**
 * Pure project-import rules shared by the SAF importer and MCP file-map import.
 * No Android imports; unit-tested on the JVM.
 */
object ProjectImportRules {
    const val MAX_IMPORT_BYTES = 50L * 1024 * 1024
    const val MAX_FILE_BYTES = 1024L * 1024

    class ImportFailure(val code: String, message: String) : Exception(message)

    fun sanitizeName(raw: String): String {
        val name = try {
            ProjectManager.sanitize(raw)
        } catch (e: Exception) {
            throw ImportFailure("invalid_argument", e.message ?: "Invalid project name")
        }
        if (name.isEmpty()) throw ImportFailure("invalid_argument", "Project name is empty")
        return name
    }

    /** Relative path normalized with `/`; null if empty/absolute/traversal/NUL. */
    fun safeRelativePath(raw: String): String? {
        val rel = raw.trim().replace('\\', '/')
        if (rel.isEmpty() || rel.startsWith("/") || rel.contains('\u0000')) return null
        val parts = rel.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        return parts.joinToString("/")
    }

    fun pathEscapes(relative: String): Boolean {
        val p = relative.replace('\\', '/')
        if (p.startsWith("/")) return true
        var depth = 0
        for (segment in p.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> {
                    depth--
                    if (depth < 0) return true
                }
                else -> depth++
            }
        }
        return false
    }

    private data class DepSpec(val name: String, val features: MutableSet<String> = LinkedHashSet())

    data class StandardProjectProblem(val file: String, val message: String)

    private fun stripTomlComment(line: String): String {
        var quote: Char? = null
        var escaped = false
        for (i in line.indices) {
            val c = line[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (quote != null) {
                if (c == '\\' && quote == '"') escaped = true
                else if (c == quote) quote = null
            } else {
                when (c) {
                    '"', '\'' -> quote = c
                    '#' -> return line.substring(0, i)
                }
            }
        }
        return line
    }

    private fun dependencyFromTableHeader(table: String): String? {
        for (kind in listOf("dependencies", "dev-dependencies", "build-dependencies")) {
            val start = when {
                table.startsWith("$kind.") -> kind.length + 1
                else -> {
                    val marker = ".$kind."
                    val idx = table.indexOf(marker)
                    if (idx < 0) continue
                    idx + marker.length
                }
            }
            val rest = table.substring(start)
            if (rest.isNotEmpty() && !rest.contains('.')) return rest.trim('"', '\'')
        }
        return null
    }

    private fun isDependencyTable(table: String): Boolean {
        if (table.isEmpty()) return false
        val kinds = listOf("dependencies", "dev-dependencies", "build-dependencies")
        for (kind in kinds) {
            if (table == kind) return true
            if (table.startsWith("$kind.")) return true
            if (table.endsWith(".$kind")) return true
            if (table.contains(".$kind.")) return true
        }
        return false
    }

    private fun parseQuotedValues(text: String): List<String> =
        Regex("\"([^\"]*)\"|'([^']*)'").findAll(text).mapNotNull { m ->
            m.groupValues[1].ifEmpty { m.groupValues[2] }
        }.toList()

    private fun parseInlineFeatures(value: String): List<String> {
        val group = Regex("features\\s*=\\s*\\[([^\\]]*)\\]").find(value)
            ?.groupValues?.get(1) ?: return emptyList()
        return parseQuotedValues(group)
    }

    private fun parseDependencies(cargoToml: String): List<DepSpec> {
        val deps = ArrayList<DepSpec>()
        var table = ""
        var tableDep: String? = null
        var currentTableDep: DepSpec? = null
        fun addDep(key: String, value: String): DepSpec {
            val packageName = Regex("(?:^|[,{\\s])package\\s*=\\s*\"([^\"]+)\"")
                .find(value)?.groupValues?.get(1)
            val spec = DepSpec(packageName ?: key)
            spec.features.addAll(parseInlineFeatures(value))
            deps.add(spec)
            return spec
        }
        for (raw in cargoToml.lines()) {
            val line = stripTomlComment(raw).trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                table = line.substring(1, line.length - 1).trim()
                tableDep = dependencyFromTableHeader(table)
                currentTableDep = tableDep?.let { addDep(it, "") }
                continue
            }
            if (tableDep != null) {
                val key = line.substringBefore('=').trim().trim('"', '\'')
                val value = line.substringAfter('=', "")
                if (key == "features") {
                    currentTableDep?.features?.addAll(parseQuotedValues(value))
                } else if (key == "package") {
                    val pkg = parseQuotedValues(value).firstOrNull()
                    if (pkg != null && currentTableDep != null) {
                        val idx = deps.indexOf(currentTableDep)
                        if (idx >= 0) deps[idx] = DepSpec(pkg, currentTableDep.features)
                        currentTableDep = deps.getOrNull(idx)
                    }
                }
                continue
            }
            if (!isDependencyTable(table)) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().substringBefore('.').trim().trim('"', '\'')
            if (key.isEmpty()) continue
            addDep(key, line.substring(eq + 1))
        }
        return deps
    }

    fun detectKind(cargoToml: String): ProjectManager.Kind {
        val deps = parseDependencies(cargoToml)
        val names = deps.map { it.name }.toSet()
        val hasWinit = "winit" in names
        val hasRusty = names.any { it == "rusty" || it == "rusty-wrapper" || it == "rusty-abi" }
        if (hasWinit && !hasRusty) return ProjectManager.Kind.Standard
        if (deps.any { it.name == "rusty" && "wgpu" in it.features }) {
            return ProjectManager.Kind.Graphics
        }
        return ProjectManager.Kind.Terminal
    }

    private fun hasCdylibCrateType(cargoToml: String): Boolean {
        var inLib = false
        val libBody = StringBuilder()
        for (raw in cargoToml.lines()) {
            val line = stripTomlComment(raw).trim()
            if (line.startsWith("[") && line.endsWith("]")) {
                inLib = line == "[lib]"
                continue
            }
            if (inLib) libBody.append(line).append('\n')
        }
        val body = libBody.toString()
        Regex("(?s)crate-type\\s*=\\s*\\[([^\\]]*)\\]").find(body)?.let { match ->
            if (parseQuotedValues(match.groupValues[1]).contains("cdylib")) return true
        }
        Regex("crate-type\\s*=\\s*\"([^\"]+)\"").find(body)?.let { match ->
            if (match.groupValues[1] == "cdylib") return true
        }
        return false
    }

    /** Missing pieces that make a standard winit project unbuildable. */
    fun standardProjectProblems(projectDir: File): List<StandardProjectProblem> {
        val problems = ArrayList<StandardProjectProblem>()
        val manifest = File(projectDir, "Cargo.toml")
        if (!manifest.isFile) {
            problems.add(StandardProjectProblem("Cargo.toml", "Standard project is missing Cargo.toml (cdylib)"))
        } else {
            val text = runCatching { manifest.readText() }.getOrDefault("")
            if (!hasCdylibCrateType(text)) {
                problems.add(
                    StandardProjectProblem(
                        "Cargo.toml",
                        "Standard project is missing cdylib: add [lib] crate-type = [\"cdylib\"] to Cargo.toml",
                    ),
                )
            }
        }
        val lib = File(projectDir, "src/lib.rs")
        if (!lib.isFile) {
            problems.add(
                StandardProjectProblem(
                    "src/lib.rs",
                    "Standard project is missing android_main: src/lib.rs does not exist",
                ),
            )
        } else {
            val text = runCatching { lib.readText() }.getOrDefault("")
            if (!Regex("\\bfn\\s+android_main\\b").containsMatchIn(text)) {
                problems.add(
                    StandardProjectProblem(
                        "src/lib.rs",
                        "Standard project is missing android_main in src/lib.rs",
                    ),
                )
            }
        }
        return problems
    }

    fun validateManifest(
        cargoToml: String,
        files: Set<String>,
        hasCargoConfig: Boolean = false,
    ): List<String> {
        if ("Cargo.toml" !in files) {
            throw ImportFailure("import_invalid", "Cargo.toml is required at the project root.")
        }
        if ("src/main.rs" !in files) {
            throw ImportFailure("import_invalid", "src/main.rs is required at the project root.")
        }
        val hasPackage = Regex("(?m)^\\s*\\[package\\]").containsMatchIn(cargoToml)
        val hasWorkspace = Regex("(?m)^\\s*\\[workspace\\]").containsMatchIn(cargoToml)
        if (hasWorkspace && !hasPackage) {
            throw ImportFailure(
                "import_invalid",
                "Workspace roots aren't supported; import a member package (the folder with " +
                    "the [package] Cargo.toml) instead.",
            )
        }
        val warnings = mutableListOf<String>()
        if (hasWorkspace) {
            warnings.add("The manifest also defines [workspace]; only this package was imported.")
        }
        for (raw in cargoToml.lines()) {
            val line = raw.trim()
            if (line.startsWith("#")) continue
            val match = Regex("path\\s*=\\s*\"([^\"]+)\"").find(line) ?: continue
            val path = match.groupValues[1]
            if (path.startsWith("/") || pathEscapes(path)) {
                throw ImportFailure(
                    "import_invalid",
                    "Path dependency outside the project: $path. Move it inside the project " +
                        "folder before importing.",
                )
            }
        }
        if (hasCargoConfig) {
            warnings.add("Ignored .cargo/ (it can override cargo's target/linker configuration).")
        }
        return warnings
    }

    fun ensureRustyLayout(cargoToml: String): String {
        val lines = cargoToml.lines().toMutableList()
        val pkgIdx = lines.indexOfFirst { it.trim() == "[package]" }
        if (pkgIdx >= 0) {
            val nextHeader = ((pkgIdx + 1) until lines.size).firstOrNull { lines[it].trim().startsWith("[") }
                ?: lines.size
            val hasAutobins = (pkgIdx + 1 until nextHeader).any {
                lines[it].trim().startsWith("autobins")
            }
            if (!hasAutobins) lines.add(pkgIdx + 1, "autobins = false")
        }
        var text = lines.joinToString("\n")
        if (!Regex("(?m)^\\s*\\[lib\\]").containsMatchIn(text)) {
            if (!text.endsWith("\n")) text += "\n"
            text += "\n[lib]\ncrate-type = [\"cdylib\"]\npath = \"src/lib.rs\"\n"
        }
        return text
    }

    /**
     * Import a JSON/file-map project into `projectsDir/<name>` without SAF. Copy semantics,
     * same validation/layout rules as the SAF importer; never overwrites an existing project.
     */
    fun importFromFiles(
        projectsDir: File,
        requestedName: String,
        files: Map<String, String>,
        maxBytes: Long = MAX_IMPORT_BYTES,
    ): ProjectManager.Project {
        val name = sanitizeName(requestedName)
        val dir = File(projectsDir, name)
        if (dir.exists()) {
            throw ImportFailure("project_exists", "A project named \"$name\" already exists; choose another name.")
        }
        val normalized = LinkedHashMap<String, String>()
        var total = 0L
        var hasCargoConfig = false
        for ((rawPath, content) in files) {
            val rel = safeRelativePath(rawPath)
                ?: throw ImportFailure("path_escape", "Unsafe path in project: $rawPath")
            if (pathEscapes(rel)) throw ImportFailure("path_escape", "Unsafe path in project: $rawPath")
            val first = rel.substringBefore('/')
            when {
                first == "target" || first == ".git" -> continue
                first == ".cargo" -> {
                    hasCargoConfig = true
                    continue
                }
                rel.startsWith(".rusty-") || rel.contains("/.rusty-") -> continue
            }
            val bytes = content.toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_FILE_BYTES) {
                throw ImportFailure("file_too_large", "File too large: $rel")
            }
            total += bytes.size
            if (total > maxBytes) {
                throw ImportFailure("file_too_large", "Project is larger than ${maxBytes / (1024 * 1024)} MB.")
            }
            normalized[rel] = content
        }
        val cargoToml = normalized["Cargo.toml"]
            ?: throw ImportFailure("import_invalid", "Cargo.toml is required at the project root.")
        val warnings = validateManifest(cargoToml, normalized.keys, hasCargoConfig).toMutableList()
        val kind = detectKind(cargoToml)
        try {
            dir.mkdirs()
            for ((rel, content) in normalized) {
                val target = File(dir, rel)
                val canon = target.canonicalFile
                if (!canon.toPath().startsWith(dir.canonicalFile.toPath())) {
                    throw ImportFailure("path_escape", "Unsafe path in project: $rel")
                }
                target.parentFile?.mkdirs()
                AtomicFiles.writeText(target, content)
            }
            if (kind != ProjectManager.Kind.Standard) {
                AtomicFiles.writeText(File(dir, "Cargo.toml"), ensureRustyLayout(cargoToml))
                val libFile = File(dir, "src/lib.rs")
                val hasRustyLib = libFile.isFile && runCatching {
                    val text = libFile.readText()
                    text.contains("rusty_entry") || text.contains("rusty_graphics_program")
                }.getOrDefault(false)
                if (!hasRustyLib) {
                    if (libFile.isFile) {
                        warnings.add("Replaced src/lib.rs with the Rusty wrapper (src/main.rs is the entry).")
                    }
                    libFile.parentFile?.mkdirs()
                    AtomicFiles.writeText(
                        libFile,
                        if (kind == ProjectManager.Kind.Graphics) ProjectManager.GRAPHICS_WRAPPER else ProjectManager.WRAPPER,
                    )
                }
                AtomicFiles.writeText(
                    File(dir, ProjectManager.KIND_FILE),
                    if (kind == ProjectManager.Kind.Graphics) "graphics" else "terminal",
                )
            }
            return ProjectManager.Project(name, dir)
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw if (e is ImportFailure) e else ImportFailure("import_invalid", e.message ?: "Import failed")
        }
    }
}
