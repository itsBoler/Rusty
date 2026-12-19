package org.rusty.app.projects

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * Import an existing Cargo project by **copying** a folder picked with the Storage Access
 * Framework into `filesDir/projects/<name>` (never in place; never overwrites).
 *
 * Rules:
 * - Requires `Cargo.toml` and `src/main.rs` at the root.
 * - Skips `target/`, `.git/`, `.cargo/` (warned) and `.rusty-*` files; never follows
 *   symlinks (filesystem copy skips them; SAF does not expose symlinks as files).
 * - Rejects workspace-root manifests (`[workspace]` without `[package]`) and path
 *   dependencies that escape the project.
 * - Project type comes from `Cargo.toml`: **graphics** iff the `rusty` dependency enables
 *   the `wgpu` feature (`features = ["wgpu"]`); otherwise **terminal**.
 * - Ensures the Rusty `cdylib` layout (`autobins = false`, `[lib] crate-type = ["cdylib"]`,
 *   `src/lib.rs` wrapper) so the imported copy can be built and run.
 */
object ProjectImporter {

    const val MAX_IMPORT_BYTES = 50L * 1024 * 1024

    class ImportException(message: String) : Exception(message)

    data class ImportResult(val project: ProjectManager.Project, val warnings: List<String>)

    /** Suggested project name from the picked folder's display name. */
    fun suggestName(context: Context, uri: Uri): String {
        val raw = runCatching { DocumentFile.fromTreeUri(context, uri)?.name }.getOrNull() ?: "imported"
        return runCatching { ProjectManager.sanitize(raw) }.getOrDefault("imported")
    }

    // ---------------------------------------------------------------------------------
    // Pure rules (unit-tested)
    // ---------------------------------------------------------------------------------

    /**
     * Graphics iff the `rusty` dependency enables `wgpu`: either in `[dependencies]`
     * (`rusty = { …, features = ["wgpu"] }`) or in a `[dependencies.rusty]` table with a
     * `features` list containing `wgpu`. Everything else is a terminal project.
     */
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

    /** True when a relative path is absolute or climbs out of the project root. */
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

    /** Validate the manifest/tree; throws [ImportException] on a fatal problem. */
    fun validateManifest(
        cargoToml: String,
        files: Set<String>,
        hasCargoConfig: Boolean = false,
    ): List<String> {
        if ("Cargo.toml" !in files) throw ImportException("Cargo.toml is required at the project root.")
        if ("src/main.rs" !in files) throw ImportException("src/main.rs is required at the project root.")
        val hasPackage = Regex("(?m)^\\s*\\[package\\]").containsMatchIn(cargoToml)
        val hasWorkspace = Regex("(?m)^\\s*\\[workspace\\]").containsMatchIn(cargoToml)
        if (hasWorkspace && !hasPackage) {
            throw ImportException(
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
                throw ImportException(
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

    /** Ensure the Rusty `cdylib` layout without rewriting the user's dependencies. */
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

    // ---------------------------------------------------------------------------------
    // Filesystem copy (used by tests / future folder import). SAF has no symlinks.
    // ---------------------------------------------------------------------------------

    fun copyTree(source: File, dest: File, maxBytes: Long = MAX_IMPORT_BYTES): List<String> {
        val warnings = mutableListOf<String>()
        val srcRoot = source.toPath()
        val dstRoot = dest.toPath()
        var total = 0L
        Files.walkFileTree(
            srcRoot,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir == srcRoot) {
                        Files.createDirectories(dstRoot)
                        return FileVisitResult.CONTINUE
                    }
                    if (Files.isSymbolicLink(dir)) {
                        warnings.add("Skipped symlink ${srcRoot.relativize(dir)}")
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    val name = dir.fileName.toString()
                    if (name == "target" || name == ".git" || name == ".cargo") {
                        if (name == ".cargo") {
                            warnings.add("Ignored .cargo/ (it can override cargo's target/linker configuration).")
                        }
                        return FileVisitResult.SKIP_SUBTREE
                    }
                    val target = dstRoot.resolve(srcRoot.relativize(dir)).normalize()
                    if (!target.startsWith(dstRoot)) throw ImportException("Unsafe path: $dir")
                    Files.createDirectories(target)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val name = file.fileName.toString()
                    if (Files.isSymbolicLink(file)) {
                        warnings.add("Skipped symlink ${srcRoot.relativize(file)}")
                        return FileVisitResult.CONTINUE
                    }
                    if (name.startsWith(".rusty-")) return FileVisitResult.CONTINUE
                    total += Files.size(file)
                    if (total > maxBytes) {
                        throw ImportException("Project is larger than ${maxBytes / (1024 * 1024)} MB.")
                    }
                    val target = dstRoot.resolve(srcRoot.relativize(file)).normalize()
                    if (!target.startsWith(dstRoot)) throw ImportException("Unsafe path: $file")
                    Files.createDirectories(target.parent)
                    Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING)
                    return FileVisitResult.CONTINUE
                }
            },
        )
        return warnings
    }

    // ---------------------------------------------------------------------------------
    // SAF import
    // ---------------------------------------------------------------------------------

    fun importFromTree(
        context: Context,
        projectsDir: File,
        treeUri: Uri,
        requestedName: String,
    ): ImportResult {
        val name = runCatching { ProjectManager.sanitize(requestedName) }
            .getOrElse { throw ImportException("Enter a project name.") }
        val dir = File(projectsDir, name)
        if (dir.exists()) {
            throw ImportException("A project named \"$name\" already exists; choose another name.")
        }
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw ImportException("Could not read the selected folder.")

        val warnings = mutableListOf<String>()
        val entries = mutableListOf<Pair<String, DocumentFile>>()
        var knownBytes = 0L

        fun walk(doc: DocumentFile, prefix: String) {
            for (child in doc.listFiles()) {
                val n = child.name ?: continue
                if (n.startsWith(".rusty-")) continue
                val rel = if (prefix.isEmpty()) n else "$prefix/$n"
                when {
                    child.isDirectory -> {
                        if (n == "target" || n == ".git") continue
                        if (n == ".cargo") {
                            warnings.add("Ignored .cargo/ (it can override cargo's target/linker configuration).")
                            continue
                        }
                        walk(child, rel)
                    }
                    child.isFile -> {
                        knownBytes += child.length().coerceAtLeast(0)
                        if (knownBytes > MAX_IMPORT_BYTES) {
                            throw ImportException("Project is larger than ${MAX_IMPORT_BYTES / (1024 * 1024)} MB.")
                        }
                        entries.add(rel to child)
                    }
                }
            }
        }
        walk(root, "")

        val paths = entries.map { it.first }.toSet()
        val cargoDoc = entries.firstOrNull { it.first == "Cargo.toml" }?.second
            ?: throw ImportException("Cargo.toml is required at the project root.")
        val cargoText = context.contentResolver.openInputStream(cargoDoc.uri)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: throw ImportException("Could not read Cargo.toml.")
        warnings += validateManifest(cargoText, paths)
        val kind = detectKind(cargoText)

        dir.mkdirs()
        try {
            var copied = 0L
            for ((rel, doc) in entries) {
                val safeRel = rel.replace('\\', '/')
                if (pathEscapes(safeRel) || safeRel.startsWith("/")) {
                    throw ImportException("Unsafe path in project: $rel")
                }
                val target = File(dir, safeRel)
                val canon = target.canonicalFile
                if (!canon.toPath().startsWith(dir.canonicalFile.toPath())) {
                    throw ImportException("Unsafe path in project: $rel")
                }
                target.parentFile?.mkdirs()
                val input = context.contentResolver.openInputStream(doc.uri)
                    ?: throw ImportException("Could not read $rel")
                input.use { ins ->
                    target.outputStream().use { out ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = ins.read(buffer)
                            if (read < 0) break
                            copied += read
                            if (copied > MAX_IMPORT_BYTES) {
                                throw ImportException(
                                    "Project is larger than ${MAX_IMPORT_BYTES / (1024 * 1024)} MB.",
                                )
                            }
                            out.write(buffer, 0, read)
                        }
                    }
                }
            }

            File(dir, "Cargo.toml").writeText(ensureRustyLayout(cargoText))
            val libFile = File(dir, "src/lib.rs")
            val hasRustyLib = libFile.isFile && runCatching {
                val text = libFile.readText()
                text.contains("rusty_entry") || text.contains("rusty_graphics_program")
            }.getOrDefault(false)
            if (!hasRustyLib) {
                if (libFile.isFile) {
                    warnings.add("Replaced src/lib.rs with the Rusty wrapper (src/main.rs is the entry).")
                }
                libFile.writeText(
                    if (kind == ProjectManager.Kind.Graphics) {
                        ProjectManager.GRAPHICS_WRAPPER
                    } else {
                        ProjectManager.WRAPPER
                    },
                )
            }
            File(dir, ProjectManager.KIND_FILE).writeText(
                if (kind == ProjectManager.Kind.Graphics) "graphics" else "terminal",
            )
            return ImportResult(ProjectManager.Project(name, dir), warnings.distinct())
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw if (e is ImportException) e else ImportException(e.message ?: "Import failed")
        }
    }
}