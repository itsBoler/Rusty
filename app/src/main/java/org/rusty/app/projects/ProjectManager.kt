package org.rusty.app.projects

import java.io.File

/**
 * Manages user Cargo projects under `filesDir/projects/<name>/`.
 *
 * A **terminal** project is a normal `src/main.rs` the user edits, plus a generated
 * `src/lib.rs` that wraps `fn main()` with the Rusty ABI so it compiles to a `cdylib`
 * the runtime can load. A **graphics** project is the same shape but its `src/lib.rs`
 * uses the graphics wrapper macro and its `Cargo.toml` depends on the Rusty SDK with
 * the `wgpu` feature. `autobins = false` stops cargo treating `src/main.rs` as a binary.
 */
class ProjectManager(private val baseDir: File) {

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
        baseDir.listFiles()
            ?.filter { it.isDirectory }
            ?.map { Project(it.name, it) }
            ?.filter { it.cargoToml.isFile }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()

    fun create(name: String, template: Template = Template.TerminalHello, sdkDir: File? = null): Project {
        val sanitized = sanitize(name)
        val dir = File(baseDir, sanitized)
        require(!dir.exists()) { "Project \"$sanitized\" already exists" }
        File(dir, "src").mkdirs()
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
        project.mainRs.writeText(source)
    }

    fun delete(project: Project) {
        project.dir.deleteRecursively()
    }

    companion object {
        const val KIND_FILE = ".rusty-kind"

        /** Cache format version — bump when the shared target layout/invocation changes. */
        const val CACHE_FORMAT = "v1"

        /** Template profile/feature signature — bump when the generated profile or deps change. */
        const val CACHE_PROFILE_KEY = "profiles-v1;deps-debug=false;wgpu=default"

        const val DEFAULT_MAIN = "fn main() {\n    println!(\"Hello from Rusty!\");\n}\n"

        const val WRAPPER = "mod user {\n" +
            "    include!(\"main.rs\");\n\n" +
            "    #[no_mangle]\n" +
            "    pub extern \"C\" fn rusty_abi_version() -> u32 { 1 }\n\n" +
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
                "        let _ = ctx.clear(0.10, 0.20, 0.45);\n" +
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
