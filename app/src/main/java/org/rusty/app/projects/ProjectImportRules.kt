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

    fun detectKind(cargoToml: String): ProjectManager.Kind {
        var section = ""
        var inRustyTable = false
        for (raw in cargoToml.lines()) {
            val line = raw.trim()
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line
                inRustyTable = line == "[dependencies.rusty]"
                continue
            }
            if (line.isEmpty() || line.startsWith("#")) continue
            if (section == "[dependencies]") {
                val key = line.substringBefore('=').trim().trim('"', '\'')
                if (key == "rusty" && line.contains("wgpu")) {
                    val features = Regex("features\\s*=\\s*\\[([^\\]]*)\\]")
                        .find(line)?.groupValues?.get(1).orEmpty()
                    if (features.contains("wgpu")) return ProjectManager.Kind.Graphics
                }
            } else if (inRustyTable && line.startsWith("features")) {
                val features = Regex("\\[([^\\]]*)\\]").find(line)?.groupValues?.get(1).orEmpty()
                if (features.contains("wgpu")) return ProjectManager.Kind.Graphics
            }
        }
        return ProjectManager.Kind.Terminal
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
            return ProjectManager.Project(name, dir)
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw if (e is ImportFailure) e else ImportFailure("import_invalid", e.message ?: "Import failed")
        }
    }
}
