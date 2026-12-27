package org.rusty.app.projects

import java.io.File
import java.nio.file.Files

/**
 * Manages user Cargo projects under `filesDir/projects/<name>/`.
 *
 * A **terminal** project is a normal `src/main.rs` the user edits, plus a generated
 * `src/lib.rs` that wraps `fn main()` with the Rusty ABI so it compiles to a `cdylib`
 * the runtime can load. A **graphics** project is the same shape but its `src/lib.rs`
 * uses the graphics wrapper macro and its `Cargo.toml` depends on the Rusty SDK with
 * the `wgpu` feature. `autobins = false` stops cargo treating `src/main.rs` as a binary.
 */
class ProjectManager(baseDir: File) {

    @Volatile
    private var base: File = baseDir

    /** The directory holding all projects (used by the importer). */
    val projectsDir: File get() = base

    /** Switch the active project root after shared-storage migration/permission grant. */
    @Synchronized
    fun switchBaseDir(dir: File) {
        base = dir
    }

    enum class Kind { Terminal, Graphics }

    /** Initial project contents offered when creating a project. */
    enum class Template(val label: String, val graphics: Boolean) {
        TerminalHello("Hello (terminal)", false),
        GraphicsTriangle("wgpu triangle", true),
        GraphicsClearColor("wgpu clear color", true),
    }

    data class Project(val name: String, val dir: File) {
        val cargoToml: File get() = File(dir, "Cargo.toml")
        val mainRs: File get() = File(dir, "src/main.rs")
        val libRs: File get() = File(dir, "src/lib.rs")

        val kind: Kind
            get() {
                val marker = File(dir, KIND_FILE)
                return if (marker.isFile && marker.readText().trim() == "graphics") {
                    Kind.Graphics
                } else {
                    Kind.Terminal
                }
            }
    }

    fun list(): List<Project> =
        base.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.map { Project(it.name, it) }
            ?.filter { it.cargoToml.isFile }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()

    fun create(name: String, template: Template = Template.TerminalHello, sdkDir: File? = null): Project {
        val sanitized = sanitize(name)
        val dir = File(base, sanitized)
        require(!dir.exists()) { "Project \"$sanitized\" already exists" }
        File(dir, "src").mkdirs()
        File(dir, "assets").mkdirs()
        if (template.graphics) {
            val sdk = requireNotNull(sdkDir) { "A graphics SDK directory is required" }
            File(dir, "Cargo.toml").writeText(graphicsCargoToml(sanitized, sdk))
            File(dir, "src/lib.rs").writeText(GRAPHICS_WRAPPER)
            File(dir, "src/main.rs").writeText(
                if (template == Template.GraphicsClearColor) DEFAULT_GRAPHICS_CLEAR_MAIN else DEFAULT_GRAPHICS_MAIN,
            )
        } else {
            File(dir, "Cargo.toml").writeText(cargoToml(sanitized))
            File(dir, "src/lib.rs").writeText(WRAPPER)
            File(dir, "src/main.rs").writeText(DEFAULT_MAIN)
        }
        File(dir, KIND_FILE).writeText(if (template.graphics) "graphics" else "terminal")
        return Project(sanitized, dir)
    }

    fun readMain(project: Project): String = project.mainRs.readText()

    fun writeMain(project: Project, source: String) {
        project.mainRs.parentFile?.mkdirs()
        AtomicFiles.writeText(project.mainRs, source)
    }

    fun delete(project: Project) {
        project.dir.deleteRecursively()
        forget(project.name)
    }

    // --- Recent projects ---------------------------------------------------------------
    // Stored as a small TSV next to the projects (ignored by list(), which only takes dirs).

    data class Recent(val name: String, val at: Long)

    private fun recentFile(): File = File(base, ".rusty-recent.tsv")

    private fun readRecent(): MutableMap<String, Long> {
        val file = recentFile()
        if (!file.isFile) return mutableMapOf()
        return file.readLines().mapNotNull { line ->
            val p = line.split('\t')
            val at = p.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
            p.getOrNull(0)?.takeIf { it.isNotEmpty() }?.let { it to at }
        }.toMap().toMutableMap()
    }

    private fun writeRecent(map: Map<String, Long>) {
        val file = recentFile()
        file.parentFile?.mkdirs()
        val lines = map.entries
            .sortedByDescending { it.value }
            .take(MAX_RECENT_ENTRIES)
            .joinToString("\n") { "${it.key}\t${it.value}" }
        file.writeText(if (lines.isEmpty()) "" else lines + "\n")
    }

    /** Record that [project] was opened (call on open/save/run). */
    fun markOpened(project: Project, at: Long = System.currentTimeMillis()) {
        val map = readRecent()
        map[project.name] = at
        writeRecent(map)
    }

    /** Most recently opened projects that still exist, newest first. */
    fun recent(limit: Int = 5): List<Project> {
        val map = readRecent()
        return list()
            .filter { it.name in map }
            .sortedByDescending { map.getValue(it.name) }
            .take(limit)
    }

    /** Remove a project from the recent list (used by delete). */
    fun forget(name: String) {
        val map = readRecent()
        if (map.remove(name) != null) writeRecent(map)
    }

    /** Rename a project directory and keep its recent timestamp under the new name. */
    fun renameProject(project: Project, newName: String): Project {
        val sanitized = sanitize(newName)
        val dir = File(base, sanitized)
        require(!dir.exists()) { "Project \"$sanitized\" already exists" }
        require(project.dir.renameTo(dir)) { "Rename failed" }
        val map = readRecent()
        val at = map.remove(project.name)
        if (at != null) {
            map[sanitized] = at
            writeRecent(map)
        }
        return Project(sanitized, dir)
    }

    // ---------------------------------------------------------------------------------
    // Editable-file operations (item 2.4). Every path is relative to the project dir and
    // rejected if it escapes it; only `Cargo.toml` and `src/<name>.rs` (except the generated
    // `src/lib.rs`) may be written.
    // ---------------------------------------------------------------------------------

    /** Editable files, relative paths: `Cargo.toml` plus `src/<name>.rs` minus the wrapper. */
    fun listFiles(project: Project): List<String> {
        val files = linkedSetOf("src/main.rs")
        if (project.cargoToml.isFile) files.add("Cargo.toml")
        val src = File(project.dir, "src")
        if (src.isDirectory) {
            src.walkTopDown()
                .filter { it.isFile && it.extension == "rs" }
                .forEach { f ->
                    val rel = f.relativeTo(project.dir).path.replace('\\', '/')
                    if (rel != "src/lib.rs") files.add(rel)
                }
        }
        return files.sorted()
    }

    /** Whether [relPath] may be edited/created (the generated wrapper is never editable). */
    fun isEditable(relPath: String?): Boolean {
        val rel = relPath ?: return false
        if (rel == "Cargo.toml") return true
        return rel.startsWith("src/") && rel.endsWith(".rs") && rel != "src/lib.rs"
    }

    /** Files that must not be renamed or deleted (the entry, manifest and generated wrapper). */
    fun isProtected(relPath: String): Boolean =
        relPath == "Cargo.toml" || relPath == "src/main.rs" || relPath == "src/lib.rs"

    /** Resolve a relative path under the project, rejecting traversal/symlink escapes. */
    fun safeResolve(project: Project, relPath: String): File? {
        val rel = normalizeRel(relPath) ?: return null
        val base = runCatching { project.dir.canonicalFile }.getOrNull() ?: return null
        val target = File(project.dir, rel)
        val canonical = runCatching { target.canonicalFile }.getOrNull() ?: return null
        if (!canonical.toPath().startsWith(base.toPath())) return null
        return target
    }

    /**
     * Path safety for MCP tools: same as [safeResolve], additionally refusing any
     * symlink component (never follow symlinks inside the project).
     */
    fun safeResolveNoSymlink(project: Project, relPath: String): File? {
        val rel = normalizeRel(relPath) ?: return null
        val base = runCatching { project.dir.canonicalFile }.getOrNull() ?: return null
        var current = project.dir
        for (part in rel.split('/')) {
            current = File(current, part)
            if (Files.isSymbolicLink(current.toPath())) return null
        }
        val target = File(project.dir, rel)
        val canonical = runCatching { target.canonicalFile }.getOrNull() ?: return null
        if (!canonical.toPath().startsWith(base.toPath())) return null
        return target
    }

    fun readFile(project: Project, relPath: String): String {
        val rel = requireEditable(relPath)
        val file = safeResolve(project, rel) ?: throw IllegalArgumentException("Path escapes the project")
        return if (file.isFile) file.readText() else ""
    }

    fun writeFile(project: Project, relPath: String, text: String) {
        val rel = requireEditable(relPath)
        val file = safeResolve(project, rel) ?: throw IllegalArgumentException("Path escapes the project")
        file.parentFile?.mkdirs()
        AtomicFiles.writeText(file, text)
    }

    /** Create an empty editable file and return its relative path. */
    fun createFile(project: Project, relPath: String): String {
        val rel = requireEditable(relPath)
        val file = safeResolve(project, rel) ?: throw IllegalArgumentException("Path escapes the project")
        require(!file.exists()) { "File already exists: $rel" }
        file.parentFile?.mkdirs()
        AtomicFiles.writeText(file, "")
        return rel
    }

    /** Rename an editable file (protected files can't be renamed); returns the new path. */
    fun renameFile(project: Project, from: String, to: String): String {
        val fromRel = requireEditable(from)
        val toRel = requireEditable(to)
        require(!isProtected(fromRel)) { "Cannot rename $fromRel" }
        require(fromRel != toRel) { "Same path" }
        val src = safeResolve(project, fromRel) ?: throw IllegalArgumentException("Path escapes the project")
        val dst = safeResolve(project, toRel) ?: throw IllegalArgumentException("Path escapes the project")
        require(src.isFile) { "No such file: $fromRel" }
        require(!dst.exists()) { "File already exists: $toRel" }
        dst.parentFile?.mkdirs()
        require(src.renameTo(dst)) { "Rename failed" }
        return toRel
    }

    fun deleteFile(project: Project, relPath: String) {
        val rel = requireEditable(relPath)
        require(!isProtected(rel)) { "Cannot delete $rel" }
        val file = safeResolve(project, rel) ?: throw IllegalArgumentException("Path escapes the project")
        require(file.isFile && file.delete()) { "Delete failed: $rel" }
    }

    // ---------------------------------------------------------------------------------
    // Explorer tree and general project-path operations (UI only; MCP keeps its stricter
    // editable-file contract above).
    // ---------------------------------------------------------------------------------

    data class TreeEntry(val path: String, val name: String, val isDirectory: Boolean)

    /** Visible tree entries, sorted folders first; hides target/, dotfiles and src/lib.rs. */
    fun listTree(project: Project): List<TreeEntry> {
        val out = ArrayList<TreeEntry>()
        fun visible(name: String, rel: String): Boolean {
            if (name == "target" || name == ".git" || name == ".cargo") return false
            if (name.startsWith(".rusty-")) return false
            if (name.startsWith(".")) return false
            if (rel == "src/lib.rs") return false
            return true
        }
        fun walk(dir: File, prefix: String) {
            val children = dir.listFiles()?.sortedWith(
                compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() },
            ) ?: return
            for (child in children) {
                val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                if (!visible(child.name, rel)) continue
                out += TreeEntry(rel, child.name, child.isDirectory)
                if (child.isDirectory) walk(child, rel)
            }
        }
        walk(project.dir, "")
        return out
    }

    private fun requireGeneralRel(relPath: String): String {
        val rel = normalizeRel(relPath) ?: throw IllegalArgumentException("Invalid path: $relPath")
        val parts = rel.split('/')
        require(parts.none { it == "target" || it == ".git" || it == ".rusty-kind" || it.startsWith(".rusty-") }) {
            "Protected path: $rel"
        }
        require(rel != "src/lib.rs") { "Cannot modify generated wrapper" }
        return rel
    }

    private fun isProtectedFolder(rel: String): Boolean =
        rel == "src" || rel == "src/main.rs" || rel == "Cargo.toml"

    fun createFolder(project: Project, relPath: String): String {
        val rel = requireGeneralRel(relPath)
        require(!isProtectedFolder(rel)) { "Protected path: $rel" }
        val dir = safeResolve(project, rel) ?: throw IllegalArgumentException("Path escapes the project")
        require(!dir.exists()) { "Already exists: $rel" }
        require(dir.mkdirs() || dir.isDirectory) { "Could not create folder: $rel" }
        return rel
    }

    fun createAnyFile(project: Project, relPath: String): String {
        val rel = requireGeneralRel(relPath)
        require(!isProtected(rel)) { "Protected path: $rel" }
        val file = safeResolve(project, rel) ?: throw IllegalArgumentException("Path escapes the project")
        require(!file.exists()) { "File already exists: $rel" }
        file.parentFile?.mkdirs()
        AtomicFiles.writeText(file, "")
        return rel
    }

    fun renamePath(project: Project, from: String, to: String): String {
        val fromRel = requireGeneralRel(from)
        val toRel = requireGeneralRel(to)
        require(!isProtected(fromRel) && !isProtectedFolder(fromRel)) { "Cannot rename $fromRel" }
        require(!isProtected(toRel) && !isProtectedFolder(toRel)) { "Cannot rename onto $toRel" }
        require(fromRel != toRel) { "Same path" }
        val src = safeResolve(project, fromRel) ?: throw IllegalArgumentException("Path escapes the project")
        val dst = safeResolve(project, toRel) ?: throw IllegalArgumentException("Path escapes the project")
        require(src.exists()) { "No such path: $fromRel" }
        require(!dst.exists()) { "Already exists: $toRel" }
        if (src.isDirectory) {
            val srcCanon = src.canonicalFile.toPath()
            val dstCanon = dst.canonicalFile.toPath()
            require(!dstCanon.startsWith(srcCanon)) { "Cannot move a folder inside itself" }
        }
        dst.parentFile?.mkdirs()
        if (!src.renameTo(dst)) {
            // Fall back to copy + delete for filesystems that refuse rename.
            copyRecursive(src, dst)
            require(deleteRecursive(src)) { "Rename failed" }
        }
        return toRel
    }

    fun movePath(project: Project, from: String, to: String): String = renamePath(project, from, to)

    fun duplicatePath(project: Project, from: String): String {
        val fromRel = requireGeneralRel(from)
        val src = safeResolve(project, fromRel) ?: throw IllegalArgumentException("Path escapes the project")
        require(src.exists()) { "No such path: $fromRel" }
        val parent = fromRel.substringBeforeLast('/', "")
        val name = fromRel.substringAfterLast('/')
        val dot = if (src.isFile) name.lastIndexOf('.') else -1
        val baseName = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 1
        var candidate = ""
        var dst = File(project.dir, "")
        while (true) {
            val suffix = if (n == 1) "_copy" else "_copy$n"
            val newName = "$baseName$suffix$ext"
            candidate = if (parent.isEmpty()) newName else "$parent/$newName"
            dst = safeResolve(project, candidate) ?: throw IllegalArgumentException("Path escapes the project")
            if (!dst.exists()) break
            n++
        }
        copyRecursive(src, dst)
        return candidate
    }

    /** Delete a project path; protected entry/manifest/wrapper paths are refused. */
    fun deletePath(project: Project, relPath: String) {
        val rel = requireGeneralRel(relPath)
        require(!isProtected(rel) && !isProtectedFolder(rel)) { "Cannot delete $rel" }
        val file = safeResolve(project, rel) ?: throw IllegalArgumentException("Path escapes the project")
        require(file.exists()) { "No such path: $rel" }
        require(deleteRecursive(file)) { "Delete failed: $rel" }
    }

    fun copyRecursive(src: File, dst: File) {
        if (src.isDirectory) {
            dst.mkdirs()
            src.listFiles()?.forEach { child -> copyRecursive(child, File(dst, child.name)) }
        } else if (src.isFile) {
            dst.parentFile?.mkdirs()
            src.inputStream().use { input ->
                dst.outputStream().use { output -> input.copyTo(output) }
            }
        }
    }

    fun deleteRecursive(file: File): Boolean {
        if (file.isDirectory) {
            file.listFiles()?.forEach { deleteRecursive(it) }
        }
        return file.delete()
    }

    /** Map a compiler diagnostic's file to an editable project-relative path, if any. */
    fun diagnosticPath(project: Project, file: String?): String? {
        val raw = (file ?: "src/main.rs").replace('\\', '/').trim()
        val prefix = project.dir.absolutePath.trimEnd('/') + "/"
        val rel = if (raw.startsWith(prefix)) raw.removePrefix(prefix) else raw
        val normalized = normalizeRel(rel) ?: return null
        return if (isEditable(normalized)) normalized else null
    }

    private fun requireEditable(relPath: String): String {
        val rel = normalizeRel(relPath) ?: throw IllegalArgumentException("Invalid path: $relPath")
        require(isEditable(rel)) { "Not an editable file: $rel" }
        return rel
    }

    private fun normalizeRel(relPath: String): String? {
        val rel = relPath.trim().replace('\\', '/')
        if (rel.isEmpty() || rel.startsWith("/") || rel.contains('\u0000')) return null
        val parts = rel.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        return parts.joinToString("/")
    }

    companion object {
        const val KIND_FILE = ".rusty-kind"

        /** How many recent-project entries to keep on disk. */
        const val MAX_RECENT_ENTRIES = 50

        /** Cache format version — bump when the shared target layout/invocation changes. */
        const val CACHE_FORMAT = "v2"

        /** Template profile/feature signature — bump when the generated profile or deps change. */
        const val CACHE_PROFILE_KEY = "profiles-v2;deps-debug=false;wgpu=31.0.1"

        const val DEFAULT_MAIN = "fn main() {\n    println!(\"Hello from Rusty!\");\n}\n"

        const val WRAPPER = "mod user {\n" +
            "    include!(\"main.rs\");\n\n" +
            "    #[no_mangle]\n" +
            "    pub extern \"C\" fn rusty_abi_version() -> u32 { 2 }\n\n" +
            "    #[no_mangle]\n" +
            "    pub extern \"C\" fn rusty_entry() -> i32 {\n" +
            "        match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| main())) {\n" +
            "            Ok(()) => 0,\n" +
            "            Err(_) => 2,\n" +
            "        }\n" +
            "    }\n" +
            "}\n"

        const val GRAPHICS_WRAPPER = "rusty_wrapper::rusty_graphics_program!(\"main.rs\");\n"

        const val DEFAULT_GRAPHICS_MAIN =
            "fn main() {\n" +
                "    // Runs until Stop — an animated triangle.\n" +
                "    let _ = rusty::gfx::run_wgpu(|ctx| {\n" +
                "        let _ = ctx.render_triangle();\n" +
                "        std::thread::sleep(std::time::Duration::from_millis(16));\n" +
                "    });\n" +
                "}\n"

        const val DEFAULT_GRAPHICS_CLEAR_MAIN =
            "fn main() {\n" +
                "    // Runs until Stop — clears the viewport to a colour.\n" +
                "    let _ = rusty::gfx::run_wgpu(|ctx| {\n" +
                "        let _ = ctx.render_clear(rusty::wgpu::Color { r: 0.10, g: 0.20, b: 0.45, a: 1.0 });\n" +
                "        std::thread::sleep(std::time::Duration::from_millis(16));\n" +
                "    });\n" +
                "}\n"

        fun cargoToml(name: String): String =
            "[package]\nname = \"$name\"\nversion = \"0.1.0\"\nedition = \"2021\"\nautobins = false\n\n" +
                "[lib]\ncrate-type = [\"cdylib\"]\npath = \"src/lib.rs\"\n" +
                PROFILE_BLOCK

        /**
         * Trim debug info: the user's own crate keeps line tables (useful backtraces),
         * dependencies get none. This noticeably cuts compile time and the produced
         * `.so` size for dependency-heavy (wgpu) builds.
         */
        const val PROFILE_BLOCK = "\n[profile.dev]\ndebug = \"line-tables-only\"\n\n" +
            "[profile.dev.package.\"*\"]\ndebug = false\n"

        /** A graphics project additionally depends on the vendored Rusty SDK with wgpu. */
        fun graphicsCargoToml(name: String, sdkDir: File): String {
            val sdk = sdkDir.absolutePath
            return "[package]\nname = \"$name\"\nversion = \"0.1.0\"\nedition = \"2021\"\nautobins = false\n\n" +
                "[lib]\ncrate-type = [\"cdylib\"]\npath = \"src/lib.rs\"\n\n" +
                "[dependencies]\n" +
                "rusty-wrapper = { path = \"$sdk/rusty-wrapper\" }\n" +
                "rusty = { path = \"$sdk/rusty\", features = [\"wgpu\"] }\n" +
                PROFILE_BLOCK
        }

        /**
         * True when the manifest declares dependencies beyond the two Rusty SDK path crates.
         * Such a project must keep **its own** lock; otherwise one user's extra crates would
         * change the canonical lock (and invalidate the shared wgpu cache for everyone).
         */
        fun graphicsTomlHasExtraDeps(project: Project): Boolean {
            val toml = project.cargoToml
            if (!toml.isFile) return false
            val sdk = setOf("rusty", "rusty-wrapper")
            var inDeps = false
            for (raw in toml.readLines()) {
                val line = raw.trim()
                if (line.startsWith("[") && line.endsWith("]")) {
                    inDeps = line == "[dependencies]"
                    if (line.startsWith("[dependencies.")) {
                        val name = line.removePrefix("[dependencies.").removeSuffix("]").trim()
                        if (name !in sdk) return true
                    }
                    continue
                }
                if (!inDeps || line.isEmpty() || line.startsWith("#")) continue
                val key = line.substringBefore('=').trim().trim('"', '\'')
                if (key.isNotEmpty() && key !in sdk) return true
            }
            return false
        }

        /**
         * Refresh the generated `src/lib.rs` wrapper when a project still carries an older
         * generated wrapper, so fixes (e.g. panic catching) reach existing projects without
         * recreating them. Hand-edited wrappers are left untouched.
         */
        fun ensureWrapper(project: Project) {
            val libRs = project.libRs
            if (!libRs.isFile) return
            val expected = if (project.kind == Kind.Graphics) GRAPHICS_WRAPPER else WRAPPER
            val current = libRs.readText()
            if (current == expected) return
            val generated = current.contains("include!(\"main.rs\")") &&
                current.contains("rusty_entry")
            if (generated) libRs.writeText(expected)
        }

        /** Turn a display name into a valid crate/package name. */
        fun sanitize(name: String): String {
            var s = name.trim().lowercase()
                .map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }
                .joinToString("")
                .trim('_')
            if (s.isEmpty()) throw IllegalArgumentException("Project name is empty")
            if (s.first().isDigit()) s = "p$s"
            return s
        }
    }
}
