package org.rusty.app.projects

import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
        Graphics3D("wgpu 3D scene", true),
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
                when (template) {
                    Template.GraphicsClearColor -> DEFAULT_GRAPHICS_CLEAR_MAIN
                    Template.Graphics3D -> DEFAULT_GRAPHICS_3D_MAIN
                    else -> DEFAULT_GRAPHICS_MAIN
                },
            )
        } else {
            File(dir, "Cargo.toml").writeText(cargoToml(sanitized))
            File(dir, "src/lib.rs").writeText(WRAPPER)
            File(dir, "src/main.rs").writeText(DEFAULT_MAIN)
        }
        File(dir, KIND_FILE).writeText(if (template.graphics) "graphics" else "terminal")
        File(dir, "AGENTS.md").writeText(AGENTS_MD)
        return Project(sanitized, dir)
    }

    private fun entryFile(project: Project): File = File(project.dir, ENTRY_FILE)

    /** Relative path of the project's entry source file (defaults to `src/main.rs`). */
    fun entryPath(project: Project): String = entryPathOf(project)

    private fun setEntryPath(project: Project, path: String) {
        val file = entryFile(project)
        if (path == "src/main.rs") {
            file.delete()
        } else {
            file.parentFile?.mkdirs()
            AtomicFiles.writeText(file, path)
        }
    }

    /** Update entry metadata + generated wrapper when a file/folder containing it moves. */
    private fun afterPathMoved(project: Project, fromRel: String, toRel: String, isDirectory: Boolean) {
        val entry = entryPath(project)
        val movedEntry = when {
            entry == fromRel -> toRel
            isDirectory && entry.startsWith("$fromRel/") -> toRel + entry.removePrefix(fromRel)
            else -> entry
        }
        if (movedEntry != entry) {
            setEntryPath(project, movedEntry)
            ensureWrapper(project)
        }
    }

    private fun afterPathDeleted(project: Project, relPath: String, isDirectory: Boolean) {
        val entry = entryPath(project)
        if (entry == relPath || (isDirectory && entry.startsWith("$relPath/"))) {
            setEntryPath(project, "src/main.rs")
            ensureWrapper(project)
        }
    }

    fun readMain(project: Project): String = project.mainRs.readText()

    fun writeMain(project: Project, source: String) {
        project.mainRs.parentFile?.mkdirs()
        AtomicFiles.writeText(project.mainRs, source)
    }

    fun delete(project: Project) {
        project.dir.deleteRecursively()
        EditorBufferStore.clear(project.name)
        forget(project.name)
    }

    // --- Recent projects ---------------------------------------------------------------
    // Stored as a small TSV next to the projects (ignored by list(), which only takes dirs).

    data class Recent(val name: String, val at: Long)

    internal fun recentFile(): File = File(base, ".rusty-recent.tsv")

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
    /** Copy [project] to a new project folder, skipping build/VCS caches. */
    fun duplicateProject(project: Project, newName: String): Project {
        val sanitized = sanitize(newName)
        val dir = File(base, sanitized)
        require(!dir.exists()) { "Project \"$sanitized\" already exists" }
        copyProjectContents(project.dir, dir)
        return Project(sanitized, dir)
    }

    /** Suggest an unused duplicate name such as `name_copy`, `name_copy2`. */
    fun defaultDuplicateName(project: Project): String {
        val existing = list().map { it.name }.toSet()
        val first = sanitize("${project.name}_copy")
        if (first !in existing) return first
        var i = 2
        while (true) {
            val candidate = sanitize("${project.name}_copy$i")
            if (candidate !in existing) return candidate
            i++
        }
    }

    /** Write a zip of [project] (root folder = project name), skipping target/.git caches. */
    fun writeProjectZip(project: Project, output: OutputStream) {
        ZipOutputStream(output).use { zip ->
            val root = project.dir
            fun addDir(dir: File) {
                val children = dir.listFiles()?.sortedBy { it.name } ?: return
                for (child in children) {
                    if (child.name == "target" || child.name == ".git") continue
                    val rel = child.relativeTo(root).path.replace('\\', '/')
                    if (child.isDirectory) {
                        addDir(child)
                    } else {
                        zip.putNextEntry(ZipEntry("${project.name}/$rel"))
                        child.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            addDir(root)
        }
    }

    private fun copyProjectContents(from: File, to: File) {
        to.mkdirs()
        val children = from.listFiles() ?: return
        for (child in children) {
            if (child.name == "target" || child.name == ".git") continue
            val dst = File(to, child.name)
            if (child.isDirectory) copyProjectContents(child, dst) else child.copyTo(dst, overwrite = true)
        }
    }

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
        val entry = entryPath(project)
        val files = linkedSetOf(entry)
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
        relPath == "Cargo.toml" || relPath == "src/lib.rs" || relPath == ENTRY_FILE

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
        afterPathMoved(project, fromRel, toRel, isDirectory = false)
        return toRel
    }

    fun deleteFile(project: Project, relPath: String) {
        val rel = requireEditable(relPath)
        require(!isProtected(rel)) { "Cannot delete $rel" }
        val file = safeResolve(project, rel) ?: throw IllegalArgumentException("Path escapes the project")
        require(file.isFile && file.delete()) { "Delete failed: $rel" }
        afterPathDeleted(project, rel, isDirectory = false)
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
        rel == "src" || rel == "Cargo.toml"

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
        val wasDirectory = src.isDirectory
        dst.parentFile?.mkdirs()
        if (!src.renameTo(dst)) {
            // Fall back to copy + delete for filesystems that refuse rename.
            copyRecursive(src, dst)
            require(deleteRecursive(src)) { "Rename failed" }
        }
        afterPathMoved(project, fromRel, toRel, isDirectory = wasDirectory)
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
        val isDirectory = file.isDirectory
        require(deleteRecursive(file)) { "Delete failed: $rel" }
        afterPathDeleted(project, rel, isDirectory)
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

        const val AGENTS_MD = """# AGENTS.md

This is a Rusty project for Android. Read the Rusty programming guide before editing code:
use the MCP tool `get_guide` (the app bundles `rusty-guide.md`).

Key rules:
- Edit only `Cargo.toml` and `src/*.rs` (never edit `src/lib.rs`).
- Do not add `winit`, `android-activity`, or your own `wgpu` dependency.
- Graphics projects use `use rusty::wgpu;` and `rusty::gfx::run_wgpu`.
- Build and run with Rusty after every change.
"""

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

        val DEFAULT_GRAPHICS_3D_MAIN = """use std::collections::HashMap;

use rusty::wgpu;

const SHADER: &str = r#"
struct Uniforms {
    view_proj: mat4x4<f32>,
};
@group(0) @binding(0) var<uniform> u: Uniforms;

struct VertexIn {
    @location(0) position: vec3<f32>,
    @location(1) color: vec3<f32>,
};

struct VertexOut {
    @builtin(position) clip_position: vec4<f32>,
    @location(0) color: vec3<f32>,
};

@vertex
fn vs_main(in: VertexIn) -> VertexOut {
    var out: VertexOut;
    out.clip_position = u.view_proj * vec4<f32>(in.position, 1.0);
    out.color = in.color;
    return out;
}

@fragment
fn fs_main(in: VertexOut) -> @location(0) vec4<f32> {
    return vec4<f32>(in.color, 1.0);
}
"#;

const CUBE: &[[f32; 6]] = &[
    // front (+z), red
    [-0.5, -0.5,  0.5, 0.90, 0.22, 0.22], [ 0.5, -0.5,  0.5, 0.90, 0.22, 0.22], [ 0.5,  0.5,  0.5, 0.90, 0.22, 0.22],
    [-0.5, -0.5,  0.5, 0.90, 0.22, 0.22], [ 0.5,  0.5,  0.5, 0.90, 0.22, 0.22], [-0.5,  0.5,  0.5, 0.90, 0.22, 0.22],
    // back (-z), green
    [ 0.5, -0.5, -0.5, 0.25, 0.80, 0.35], [-0.5, -0.5, -0.5, 0.25, 0.80, 0.35], [-0.5,  0.5, -0.5, 0.25, 0.80, 0.35],
    [ 0.5, -0.5, -0.5, 0.25, 0.80, 0.35], [-0.5,  0.5, -0.5, 0.25, 0.80, 0.35], [ 0.5,  0.5, -0.5, 0.25, 0.80, 0.35],
    // left (-x), blue
    [-0.5, -0.5, -0.5, 0.25, 0.45, 0.90], [-0.5, -0.5,  0.5, 0.25, 0.45, 0.90], [-0.5,  0.5,  0.5, 0.25, 0.45, 0.90],
    [-0.5, -0.5, -0.5, 0.25, 0.45, 0.90], [-0.5,  0.5,  0.5, 0.25, 0.45, 0.90], [-0.5,  0.5, -0.5, 0.25, 0.45, 0.90],
    // right (+x), yellow
    [ 0.5, -0.5,  0.5, 0.95, 0.80, 0.25], [ 0.5, -0.5, -0.5, 0.95, 0.80, 0.25], [ 0.5,  0.5, -0.5, 0.95, 0.80, 0.25],
    [ 0.5, -0.5,  0.5, 0.95, 0.80, 0.25], [ 0.5,  0.5, -0.5, 0.95, 0.80, 0.25], [ 0.5,  0.5,  0.5, 0.95, 0.80, 0.25],
    // top (+y), cyan
    [-0.5,  0.5,  0.5, 0.25, 0.85, 0.90], [ 0.5,  0.5,  0.5, 0.25, 0.85, 0.90], [ 0.5,  0.5, -0.5, 0.25, 0.85, 0.90],
    [-0.5,  0.5,  0.5, 0.25, 0.85, 0.90], [ 0.5,  0.5, -0.5, 0.25, 0.85, 0.90], [-0.5,  0.5, -0.5, 0.25, 0.85, 0.90],
    // bottom (-y), magenta
    [-0.5, -0.5, -0.5, 0.80, 0.30, 0.85], [ 0.5, -0.5, -0.5, 0.80, 0.30, 0.85], [ 0.5, -0.5,  0.5, 0.80, 0.30, 0.85],
    [-0.5, -0.5, -0.5, 0.80, 0.30, 0.85], [ 0.5, -0.5,  0.5, 0.80, 0.30, 0.85], [-0.5, -0.5,  0.5, 0.80, 0.30, 0.85],
];

fn create_depth(device: &wgpu::Device, width: u32, height: u32, format: wgpu::TextureFormat) -> wgpu::TextureView {
    let texture = device.create_texture(&wgpu::TextureDescriptor {
        label: Some("rusty-3d-depth"),
        size: wgpu::Extent3d { width: width.max(1), height: height.max(1), depth_or_array_layers: 1 },
        mip_level_count: 1,
        sample_count: 1,
        dimension: wgpu::TextureDimension::D2,
        format,
        usage: wgpu::TextureUsages::RENDER_ATTACHMENT,
        texture_binding_view_dimension: None,
        view_formats: &[],
    });
    texture.create_view(&wgpu::TextureViewDescriptor::default())
}

// Column-major matrix (m[column][row]), depth 0..1 as wgpu expects.
fn perspective(aspect: f32, fov_y: f32, znear: f32, zfar: f32) -> [[f32; 4]; 4] {
    let f = 1.0 / (fov_y / 2.0).tan();
    [
        [f / aspect, 0.0, 0.0, 0.0],
        [0.0, f, 0.0, 0.0],
        [0.0, 0.0, zfar / (znear - zfar), -1.0],
        [0.0, 0.0, (znear * zfar) / (znear - zfar), 0.0],
    ]
}

fn look_at(eye: [f32; 3], target: [f32; 3], up: [f32; 3]) -> [[f32; 4]; 4] {
    let sub = |a: [f32; 3], b: [f32; 3]| [a[0] - b[0], a[1] - b[1], a[2] - b[2]];
    let dot = |a: [f32; 3], b: [f32; 3]| a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    let cross = |a: [f32; 3], b: [f32; 3]| [
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    ];
    let norm = |a: [f32; 3]| {
        let l = dot(a, a).sqrt().max(1e-6);
        [a[0] / l, a[1] / l, a[2] / l]
    };
    let f = norm(sub(target, eye));
    let s = norm(cross(f, up));
    let u = cross(s, f);
    [
        [s[0], u[0], -f[0], 0.0],
        [s[1], u[1], -f[1], 0.0],
        [s[2], u[2], -f[2], 0.0],
        [-dot(s, eye), -dot(u, eye), dot(f, eye), 1.0],
    ]
}

fn mul(a: [[f32; 4]; 4], b: [[f32; 4]; 4]) -> [[f32; 4]; 4] {
    let mut out = [[0.0f32; 4]; 4];
    for c in 0..4 {
        for r in 0..4 {
            out[c][r] = (0..4).map(|k| a[k][r] * b[c][k]).sum();
        }
    }
    out
}

fn flat(m: [[f32; 4]; 4]) -> [f32; 16] {
    let mut out = [0.0f32; 16];
    for c in 0..4 {
        for r in 0..4 {
            out[c * 4 + r] = m[c][r];
        }
    }
    out
}

struct Scene {
    pipeline: wgpu::RenderPipeline,
    bind_group: wgpu::BindGroup,
    uniform: wgpu::Buffer,
    vertex_buffer: wgpu::Buffer,
    depth_format: wgpu::TextureFormat,
    depth_size: (u32, u32),
    depth_view: wgpu::TextureView,
    yaw: f32,
    pitch: f32,
    distance: f32,
    active: HashMap<u32, (f32, f32)>,
    pinch: Option<f32>,
}

fn main() {
    let mut scene: Option<Scene> = None;
    let code = rusty::gfx::run_wgpu(|ctx| {
        if scene.is_none() {
            let shader = ctx.device.create_shader_module(wgpu::ShaderModuleDescriptor {
                label: Some("rusty-3d-shader"),
                source: wgpu::ShaderSource::Wgsl(SHADER.into()),
            });
            let uniform = ctx.device.create_buffer(&wgpu::BufferDescriptor {
                label: Some("rusty-3d-uniform"),
                size: 64,
                usage: wgpu::BufferUsages::UNIFORM | wgpu::BufferUsages::COPY_DST,
                mapped_at_creation: false,
            });
            let vertex_buffer = ctx.device.create_buffer(&wgpu::BufferDescriptor {
                label: Some("rusty-3d-vertices"),
                size: (CUBE.len() * 6 * 4) as u64,
                usage: wgpu::BufferUsages::VERTEX | wgpu::BufferUsages::COPY_DST,
                mapped_at_creation: false,
            });
            let bytes: Vec<u8> = CUBE.iter().flat_map(|v| v.iter()).flat_map(|f| f.to_ne_bytes()).collect();
            ctx.queue.write_buffer(&vertex_buffer, 0, &bytes);
            let bgl = ctx.device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
                label: Some("rusty-3d-bgl"),
                entries: &[wgpu::BindGroupLayoutEntry {
                    binding: 0,
                    visibility: wgpu::ShaderStages::VERTEX,
                    ty: wgpu::BindingType::Buffer {
                        ty: wgpu::BufferBindingType::Uniform,
                        has_dynamic_offset: false,
                        min_binding_size: None,
                    },
                    count: None,
                }],
            });
            let bind_group = ctx.device.create_bind_group(&wgpu::BindGroupDescriptor {
                label: Some("rusty-3d-bg"),
                layout: &bgl,
                entries: &[wgpu::BindGroupEntry { binding: 0, resource: uniform.as_entire_binding() }],
            });
            let layout = ctx.device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
                label: Some("rusty-3d-layout"),
                bind_group_layouts: &[Some(&bgl)],
                immediate_size: 0,
            });
            let attributes = [
                wgpu::VertexAttribute { offset: 0, shader_location: 0, format: wgpu::VertexFormat::Float32x3 },
                wgpu::VertexAttribute { offset: 12, shader_location: 1, format: wgpu::VertexFormat::Float32x3 },
            ];
            let pipeline = ctx.device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
                label: Some("rusty-3d-pipeline"),
                layout: Some(&layout),
                vertex: wgpu::VertexState {
                    module: &shader,
                    entry_point: Some("vs_main"),
                    compilation_options: Default::default(),
                    buffers: &[Some(wgpu::VertexBufferLayout {
                        array_stride: 24,
                        step_mode: wgpu::VertexStepMode::Vertex,
                        attributes: &attributes,
                    })],
                },
                fragment: Some(wgpu::FragmentState {
                    module: &shader,
                    entry_point: Some("fs_main"),
                    compilation_options: Default::default(),
                    targets: &[Some(ctx.format().into())],
                }),
                primitive: wgpu::PrimitiveState {
                    cull_mode: Some(wgpu::Face::Back),
                    ..Default::default()
                },
                depth_stencil: Some(wgpu::DepthStencilState {
                    format: wgpu::TextureFormat::Depth24Plus,
                    depth_write_enabled: Some(true),
                    depth_compare: Some(wgpu::CompareFunction::Less),
                    stencil: wgpu::StencilState::default(),
                    bias: wgpu::DepthBiasState::default(),
                }),
                multisample: wgpu::MultisampleState::default(),
                multiview_mask: None,
                cache: None,
            });
            let cfg = ctx.config();
            let depth_format = wgpu::TextureFormat::Depth24Plus;
            let depth_view = create_depth(&ctx.device, cfg.width, cfg.height, depth_format);
            scene = Some(Scene {
                pipeline, bind_group, uniform, vertex_buffer, depth_format,
                depth_size: (cfg.width, cfg.height), depth_view,
                yaw: 0.6, pitch: 0.45, distance: 4.5,
                active: HashMap::new(), pinch: None,
            });
        }
        let s = scene.as_mut().unwrap();
        // Touch controls: one finger orbits, two fingers pinch to zoom.
        for touch in &ctx.touches {
            match touch.phase {
                rusty::TouchPhase::Down => {
                    s.active.insert(touch.pointer_id, (touch.x, touch.y));
                    s.pinch = None;
                }
                rusty::TouchPhase::Move => {
                    let single = s.active.len() == 1;
                    if let Some((px, py)) = s.active.get_mut(&touch.pointer_id) {
                        let dx = touch.x - *px;
                        let dy = touch.y - *py;
                        if single {
                            s.yaw -= dx * 0.01;
                            s.pitch = (s.pitch + dy * 0.01).clamp(-1.35, 1.35);
                        }
                        *px = touch.x;
                        *py = touch.y;
                    }
                }
                rusty::TouchPhase::Up | rusty::TouchPhase::Cancel => {
                    s.active.remove(&touch.pointer_id);
                    s.pinch = None;
                }
            }
        }
        if s.active.len() >= 2 {
            let pts: Vec<(f32, f32)> = s.active.values().copied().collect();
            let d = ((pts[0].0 - pts[1].0).powi(2) + (pts[0].1 - pts[1].1).powi(2)).sqrt();
            if let Some(prev) = s.pinch {
                s.distance = (s.distance * prev / d.max(1.0)).clamp(2.2, 12.0);
            }
            s.pinch = Some(d);
        } else {
            s.yaw += ctx.dt * 0.15;
        }
        let cfg = ctx.config();
        if s.depth_size != (cfg.width, cfg.height) {
            s.depth_view = create_depth(&ctx.device, cfg.width, cfg.height, s.depth_format);
            s.depth_size = (cfg.width, cfg.height);
        }
        let aspect = cfg.width as f32 / cfg.height.max(1) as f32;
        let eye = [
            s.distance * s.pitch.cos() * s.yaw.sin(),
            s.distance * s.pitch.sin(),
            s.distance * s.pitch.cos() * s.yaw.cos(),
        ];
        let view = look_at(eye, [0.0, 0.0, 0.0], [0.0, 1.0, 0.0]);
        let proj = perspective(aspect, 60.0f32.to_radians(), 0.1, 100.0);
        let data = flat(mul(proj, view));
        let uniform_bytes: Vec<u8> = data.iter().flat_map(|f| f.to_ne_bytes()).collect();
        ctx.queue.write_buffer(&s.uniform, 0, &uniform_bytes);
        let depth_view = s.depth_view.clone();
        let pipeline = s.pipeline.clone();
        let bind_group = s.bind_group.clone();
        let vertex_buffer = s.vertex_buffer.clone();
        let _ = ctx.render(move |view, encoder| {
            let mut pass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("rusty-3d-pass"),
                color_attachments: &[Some(wgpu::RenderPassColorAttachment {
                    view,
                    depth_slice: None,
                    resolve_target: None,
                    ops: wgpu::Operations {
                        load: wgpu::LoadOp::Clear(wgpu::Color { r: 0.05, g: 0.06, b: 0.09, a: 1.0 }),
                        store: wgpu::StoreOp::Store,
                    },
                })],
                depth_stencil_attachment: Some(wgpu::RenderPassDepthStencilAttachment {
                    view: &depth_view,
                    depth_ops: Some(wgpu::Operations {
                        load: wgpu::LoadOp::Clear(1.0),
                        store: wgpu::StoreOp::Store,
                    }),
                    stencil_ops: None,
                }),
                timestamp_writes: None,
                occlusion_query_set: None,
                multiview_mask: None,
            });
            pass.set_pipeline(&pipeline);
            pass.set_bind_group(0, &bind_group, &[]);
            pass.set_vertex_buffer(0, vertex_buffer.slice(..));
            pass.draw(0..CUBE.len() as u32, 0..1);
        });
        std::thread::sleep(std::time::Duration::from_millis(16));
    });
    if let Ok(path) = std::env::var("RUSTY_RESULT_PATH") {
        let _ = std::fs::write(&path, format!("code={code} frames={}\n", rusty::frames_rendered()));
    }
}

""".trimIndent() + "\n"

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
            val expected = expectedWrapper(project)
            val current = libRs.readText()
            if (current == expected) return
            val generated = if (project.kind == Kind.Graphics) {
                current.trim().startsWith("rusty_wrapper::rusty_graphics_program!(") &&
                    current.trim().endsWith(");")
            } else {
                current.contains("rusty_entry") &&
                    Regex("include!\\(\"[^\"]+\"\\)").containsMatchIn(current)
            }
            if (generated) libRs.writeText(expected)
        }

        private const val ENTRY_FILE = ".rusty-entry"

        private fun entryPathOf(project: Project): String {
            val file = File(project.dir, ENTRY_FILE)
            if (!file.isFile) return "src/main.rs"
            val raw = runCatching { file.readText().trim() }.getOrNull().orEmpty().replace('\\', '/')
            if (raw.isEmpty() || raw.startsWith("/") || raw.split('/').any { it == ".." || it == "." }) {
                return "src/main.rs"
            }
            return raw
        }

        /** Relative path the generated wrapper includes for the project's entry source. */
        private fun wrapperIncludePath(project: Project): String {
            val entry = entryPathOf(project)
            val src = File(project.dir, "src").toPath()
            val target = File(project.dir, entry).toPath()
            return runCatching { src.relativize(target).toString().replace('\\', '/') }
                .getOrDefault(entry.substringAfter("src/"))
        }

        private fun expectedWrapper(project: Project): String {
            val include = wrapperIncludePath(project)
            return if (project.kind == Kind.Graphics) {
                "rusty_wrapper::rusty_graphics_program!(\"$include\");\n"
            } else {
                WRAPPER.replace("include!(\"main.rs\")", "include!(\"$include\")")
            }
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
