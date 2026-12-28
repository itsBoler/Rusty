package org.rusty.app.projects

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectImporterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // --- project type detection --------------------------------------------------------

    @Test
    fun detectKindUsesTheRustyWgpuFeature() {
        assertEquals(
            ProjectManager.Kind.Terminal,
            ProjectImporter.detectKind("[package]\nname = \"plain\"\n"),
        )
        assertEquals(
            ProjectManager.Kind.Graphics,
            ProjectImporter.detectKind(
                "[dependencies]\nrusty = { path = \"/sdk/rusty\", features = [\"wgpu\"] }\n",
            ),
        )
        assertEquals(
            ProjectManager.Kind.Graphics,
            ProjectImporter.detectKind(
                "[dependencies.rusty]\npath = \"/sdk/rusty\"\nfeatures = [\"wgpu\"]\n",
            ),
        )
        assertEquals(
            ProjectManager.Kind.Terminal,
            ProjectImporter.detectKind(
                "[dependencies]\nrusty = { path = \"/sdk/rusty\" }\n",
            ),
        )
    }

    @Test
    fun detectKindRecognisesStandardWinitProjects() {
        val contract = """
            [package]
            name = "app"

            [lib]
            crate-type = ["cdylib", "rlib"]

            [dependencies]
            winit = "0.30"
            wgpu = "=31.0.1"
            pollster = "0.3"

            [target.'cfg(target_os = "android")'.dependencies]
            winit = { version = "0.30", features = ["android-native-activity"] }
        """.trimIndent()
        assertEquals(ProjectManager.Kind.Standard, ProjectImporter.detectKind(contract))
        assertEquals(
            ProjectManager.Kind.Standard,
            ProjectImporter.detectKind(
                "[package]\nname = \"x\"\n[target.'cfg(target_os = \"android\")'.dependencies]\n" +
                    "winit = \"0.30\"\n",
            ),
        )
        // A project that also depends on the Rusty SDK is not a standard project.
        assertEquals(
            ProjectManager.Kind.Graphics,
            ProjectImporter.detectKind(
                "[dependencies]\nwinit = \"0.30\"\nrusty = { path = \"/sdk/rusty\", features = [\"wgpu\"] }\n",
            ),
        )
        assertEquals(
            ProjectManager.Kind.Terminal,
            ProjectImporter.detectKind("[dependencies]\n# winit = \"0.30\"\nserde = \"1\"\n"),
        )
    }

    @Test
    fun importFromFilesKeepsStandardProjectFilesUnchanged() {
        val manifest = """
            [package]
            name = "app"
            version = "0.1.0"
            edition = "2021"

            [lib]
            crate-type = ["cdylib", "rlib"]

            [dependencies]
            winit = "0.30"
        """.trimIndent() + "\n"
        val main = "fn main() {\n    app::run();\n}\n"
        val lib = "pub fn run() {}\n#[no_mangle]\npub extern \"C\" fn android_main() {}\n"
        val lock = "version = 4\n"
        val project = ProjectImportRules.importFromFiles(
            tmp.root,
            "standard_app",
            mapOf(
                "Cargo.toml" to manifest,
                "src/main.rs" to main,
                "src/lib.rs" to lib,
                "Cargo.lock" to lock,
            ),
        )
        assertEquals(ProjectManager.Kind.Standard, project.kind)
        assertEquals(manifest, project.cargoToml.readText())
        assertEquals(main, project.mainRs.readText())
        assertEquals(lib, project.libRs.readText())
        assertEquals(lock, File(project.dir, "Cargo.lock").readText())
        assertFalse("standard imports need no marker file", File(project.dir, ProjectManager.KIND_FILE).exists())
    }

    // --- path safety -------------------------------------------------------------------

    @Test
    fun pathEscapesRejectsTraversalAndAbsolutePaths() {
        assertTrue(ProjectImporter.pathEscapes("../foo"))
        assertTrue(ProjectImporter.pathEscapes("a/../../foo"))
        assertTrue(ProjectImporter.pathEscapes("/abs/foo"))
        assertFalse(ProjectImporter.pathEscapes("crates/foo"))
        assertFalse(ProjectImporter.pathEscapes("a/../b"))
        assertFalse(ProjectImporter.pathEscapes("."))
    }

    // --- manifest validation -----------------------------------------------------------

    @Test
    fun validateRequiresManifestAndMain() {
        assertThrows(ProjectImporter.ImportException::class.java) {
            ProjectImporter.validateManifest("[package]\nname=\"x\"\n", setOf("src/main.rs"))
        }
        assertThrows(ProjectImporter.ImportException::class.java) {
            ProjectImporter.validateManifest("[package]\nname=\"x\"\n", setOf("Cargo.toml"))
        }
    }

    @Test
    fun validateRejectsWorkspaceRoots() {
        val manifest = "[workspace]\nmembers = [\"a\"]\n"
        val error = assertThrows(ProjectImporter.ImportException::class.java) {
            ProjectImporter.validateManifest(manifest, setOf("Cargo.toml", "src/main.rs"))
        }
        assertTrue(error.message!!.contains("Workspace roots"))
    }

    @Test
    fun validateRejectsPathDependenciesOutsideTheProject() {
        val manifest = "[package]\nname=\"x\"\n[dependencies]\nfoo = { path = \"../foo\" }\n"
        val error = assertThrows(ProjectImporter.ImportException::class.java) {
            ProjectImporter.validateManifest(manifest, setOf("Cargo.toml", "src/main.rs"))
        }
        assertTrue(error.message!!.contains("outside the project"))
    }

    @Test
    fun validateAllowsPathDependenciesInsideTheProject() {
        val manifest = "[package]\nname=\"x\"\n[dependencies]\nfoo = { path = \"crates/foo\" }\n"
        val warnings = ProjectImporter.validateManifest(
            manifest,
            setOf("Cargo.toml", "src/main.rs"),
            hasCargoConfig = true,
        )
        assertTrue(warnings.any { it.contains(".cargo") })
    }

    // --- layout ------------------------------------------------------------------------

    @Test
    fun ensureRustyLayoutAddsAutobinsAndLibOnce() {
        val manifest = "[package]\nname = \"x\"\nversion = \"0.1.0\"\n"
        val once = ProjectImporter.ensureRustyLayout(manifest)
        assertTrue(once.contains("autobins = false"))
        assertTrue(once.contains("[lib]"))
        assertTrue(once.contains("crate-type = [\"cdylib\"]"))
        assertTrue(once.contains("path = \"src/lib.rs\""))
        // Idempotent-ish: an existing [lib] is not duplicated.
        val twice = ProjectImporter.ensureRustyLayout(once)
        assertEquals(1, Regex("(?m)^\\[lib\\]").findAll(twice).count())
    }

    // --- filesystem copy ---------------------------------------------------------------

    private fun sourceTree(): File {
        val src = File(tmp.root, "source").apply { mkdirs() }
        File(src, "src").mkdirs()
        File(src, "Cargo.toml").writeText("[package]\nname=\"x\"\n")
        File(src, "src/main.rs").writeText("fn main() {}\n")
        File(src, "notes.txt").writeText("keep me\n")
        File(src, ".rusty-kind").writeText("terminal")
        File(src, ".git").mkdirs(); File(src, ".git/config").writeText("secret")
        File(src, ".cargo").mkdirs(); File(src, ".cargo/config.toml").writeText("[target.x]\n")
        File(src, "target").mkdirs(); File(src, "target/out").writeText("build")
        return src
    }

    @Test
    fun copyTreeSkipsBuildVcsCargoAndRustyFiles() {
        val src = sourceTree()
        val dst = File(tmp.root, "dest")
        val warnings = ProjectImporter.copyTree(src, dst)

        assertTrue(File(dst, "Cargo.toml").isFile)
        assertTrue(File(dst, "src/main.rs").isFile)
        assertTrue(File(dst, "notes.txt").isFile)
        assertFalse(File(dst, "target").exists())
        assertFalse(File(dst, ".git").exists())
        assertFalse(File(dst, ".cargo").exists())
        assertFalse(File(dst, ".rusty-kind").exists())
        assertTrue(warnings.any { it.contains(".cargo") })
    }

    @Test
    fun copyTreeDoesNotFollowSymlinks() {
        val src = sourceTree()
        val outside = File(tmp.root, "outside.txt").apply { writeText("outside") }
        val link = File(src, "link.txt").toPath()
        val created = runCatching { Files.createSymbolicLink(link, outside.toPath()) }.isSuccess
        assumeTrue("symlinks not supported on this filesystem", created)

        val dst = File(tmp.root, "dest-link")
        val warnings = ProjectImporter.copyTree(src, dst)
        assertFalse("symlink target must not be copied", File(dst, "link.txt").exists())
        assertTrue(warnings.any { it.contains("symlink") })
    }

    @Test
    fun copyTreeEnforcesTheSizeCap() {
        val src = File(tmp.root, "big").apply { mkdirs() }
        File(src, "Cargo.toml").writeText("x".repeat(100))
        assertThrows(ProjectImporter.ImportException::class.java) {
            ProjectImporter.copyTree(src, File(tmp.root, "big-dest"), maxBytes = 10)
        }
    }
}