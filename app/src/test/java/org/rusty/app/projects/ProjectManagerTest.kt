package org.rusty.app.projects

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectManagerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun manager() = ProjectManager(tmp.root)

    @Test
    fun createWritesCargoProject() {
        val project = manager().create("My App")
        assertEquals("my_app", project.name)
        assertTrue(project.cargoToml.isFile)
        assertTrue(project.mainRs.isFile)
        assertTrue(project.libRs.isFile)
        assertTrue(project.cargoToml.readText().contains("crate-type = [\"cdylib\"]"))
        assertTrue(project.cargoToml.readText().contains("autobins = false"))
        assertTrue(project.libRs.readText().contains("rusty_entry"))
    }

    @Test
    fun listAndReadWriteMain() {
        val m = manager()
        val a = m.create("alpha")
        m.create("beta")
        assertEquals(listOf("alpha", "beta"), m.list().map { it.name })

        m.writeMain(a, "fn main() { println!(\"hi\"); }\n")
        assertTrue(m.readMain(a).contains("hi"))
    }

    @Test
    fun deleteRemovesProject() {
        val m = manager()
        val p = m.create("gone")
        m.delete(p)
        assertTrue(m.list().isEmpty())
        assertFalse(p.dir.exists())
    }


    @Test
    fun deleteRemovesPrivateTargetAndStandardWorkDir() {
        val filesDir = tmp.newFolder("cache-files")
        val projectsDir = File(tmp.root, "cached-projects").apply { mkdirs() }
        val manager = ProjectManager(projectsDir, filesDir)
        val dir = File(projectsDir, "std_project").apply { mkdirs() }
        File(dir, "src").mkdirs()
        File(dir, "Cargo.toml").writeText(
            "[package]\nname = \"app\"\nversion = \"0.1.0\"\nedition = \"2021\"\n" +
                "[lib]\ncrate-type = [\"cdylib\"]\n[dependencies]\nwinit = \"0.30\"\n",
        )
        File(dir, "src/lib.rs").writeText("pub extern \"C\" fn android_main() {}\n")
        val project = ProjectManager.Project("std_project", dir)
        val target = ProjectBuilder.privateTargetDir(filesDir, project)!!
        File(target, "aarch64-linux-android/debug/libapp.so").apply {
            parentFile?.mkdirs()
            writeText("SO")
        }
        val workDir = BuildCache.standardWorkDir(filesDir, project)
        File(workDir, "output.log").apply { parentFile?.mkdirs(); writeText("log") }
        val shared = File(BuildCache.sharedTargetDir(filesDir), "shared.rlib").apply {
            parentFile?.mkdirs()
            writeText("SHARED")
        }

        manager.delete(project)

        assertFalse(dir.exists())
        assertFalse("private target must be deleted with the project", target.exists())
        assertFalse("standard run work dir must be deleted with the project", workDir.exists())
        assertTrue("shared graphics cache must be preserved", shared.isFile)
    }
    @Test
    fun duplicateRejected() {
        val m = manager()
        m.create("dup")
        try {
            m.create("dup")
            throw AssertionError("expected failure")
        } catch (expected: IllegalArgumentException) {
            // ok
        }
    }

    @Test
    fun sanitizeNames() {
        assertEquals("my_app", ProjectManager.sanitize("My App"))
        assertEquals("hello-world", ProjectManager.sanitize("Hello-World"))
        assertEquals("p1app", ProjectManager.sanitize("1app"))
        assertEquals("a_b", ProjectManager.sanitize("a b!"))
    }

    @Test
    fun cargoTomlUsesName() {
        assertTrue(ProjectManager.cargoToml("x").contains("name = \"x\""))
    }

    @Test
    fun terminalProjectIsDefaultKind() {
        val project = manager().create("Plain")
        assertEquals(ProjectManager.Kind.Terminal, project.kind)
        assertTrue(project.mainRs.readText().contains("Hello from Rusty"))
    }

    @Test
    fun graphicsProjectDependsOnVendoredSdk() {
        val sdk = File(tmp.root, "sdk").apply { mkdirs() }
        val project = manager().create("Shader", ProjectManager.Template.GraphicsTriangle, sdk)

        assertEquals(ProjectManager.Kind.Graphics, project.kind)
        val toml = project.cargoToml.readText()
        assertTrue(toml.contains("features = [\"wgpu\"]"))
        assertTrue(toml.contains(sdk.absolutePath))
        assertTrue(project.libRs.readText().contains("rusty_graphics_program!"))
        assertTrue(project.mainRs.readText().contains("run_wgpu"))
    }

    @Test
    fun clearColorTemplateUsesClearProgram() {
        val sdk = File(tmp.root, "sdk").apply { mkdirs() }
        val project = manager().create("Clear", ProjectManager.Template.GraphicsClearColor, sdk)

        assertEquals(ProjectManager.Kind.Graphics, project.kind)
        val main = project.mainRs.readText()
        assertTrue(main.contains("ctx.render_clear("))
        assertTrue(main.contains("rusty::wgpu::Color"))
    }

    @Test
    fun graphics3DTemplateUsesDepthCameraAndTouchControls() {
        val sdk = File(tmp.root, "sdk").apply { mkdirs() }
        val project = manager().create("Scene3D", ProjectManager.Template.Graphics3D, sdk)
        val main = project.mainRs.readText()
        assertEquals(ProjectManager.Kind.Graphics, project.kind)
        assertTrue(main.contains("Depth24Plus"))
        assertTrue(main.contains("ctx.render("))
        assertTrue(main.contains("ctx.touches"))
        assertTrue(main.contains("look_at"))
        assertTrue(main.contains("perspective"))
        // wgpu clip depth is 0..1, with near/far mapped correctly in column-major form.
        assertTrue(main.contains("zfar / (znear - zfar), -1.0"))
        assertTrue(main.contains("(znear * zfar) / (znear - zfar), 0.0"))
        assertFalse(main.contains("(zfar + znear) / (znear - zfar)"))
    }

    @Test
    fun graphicsProjectRequiresSdk() {
        try {
            manager().create("Shader", ProjectManager.Template.GraphicsTriangle, null)
            throw AssertionError("expected failure")
        } catch (expected: IllegalArgumentException) {
            // ok
        }
    }

    @Test
    fun terminalWrapperCatchesPanics() {
        assertTrue(ProjectManager.WRAPPER.contains("catch_unwind"))
        val project = manager().create("Panicky")
        assertTrue(project.libRs.readText().contains("catch_unwind"))
    }

    @Test
    fun ensureWrapperMigratesOldGeneratedWrapper() {
        val project = manager().create("Legacy")
        // Simulate a project created by an older app (no panic catching).
        project.libRs.writeText(
            "mod user {\n    include!(\"main.rs\");\n\n" +
                "    #[no_mangle]\n    pub extern \"C\" fn rusty_entry() -> i32 { main(); 0 }\n}\n",
        )
        ProjectManager.ensureWrapper(project)
        assertTrue(project.libRs.readText().contains("catch_unwind"))
    }

    @Test
    fun ensureWrapperLeavesHandWrittenLibAlone() {
        val project = manager().create("Custom")
        project.libRs.writeText("// my own custom wrapper\n")
        ProjectManager.ensureWrapper(project)
        assertEquals("// my own custom wrapper\n", project.libRs.readText())
    }

    @Test
    fun standardProjectKindIsDetectedFromCargoTomlWithoutAMarker() {
        val dir = File(tmp.root, "standard").apply { mkdirs() }
        File(dir, "src").mkdirs()
        File(dir, "Cargo.toml").writeText(
            "[package]\nname = \"standard\"\n[dependencies]\nwinit = \"0.30\"\n",
        )
        File(dir, "src/main.rs").writeText("fn main() {}\n")
        File(dir, "src/lib.rs").writeText("pub extern \"C\" fn android_main() {}\n")
        val project = ProjectManager.Project("standard", dir)

        assertEquals(ProjectManager.Kind.Standard, project.kind)
        assertFalse(File(dir, ProjectManager.KIND_FILE).exists())
    }

    @Test
    fun ensureWrapperLeavesAStandardProjectLibAlone() {
        val dir = File(tmp.root, "standard-lib").apply { mkdirs() }
        File(dir, "src").mkdirs()
        File(dir, "Cargo.toml").writeText(
            "[package]\nname = \"standard_lib\"\n[dependencies]\nwinit = \"0.30\"\n",
        )
        val lib = "pub extern \"C\" fn android_main() {}\n"
        File(dir, "src/lib.rs").writeText(lib)
        val project = ProjectManager.Project("standard_lib", dir)
        ProjectManager.ensureWrapper(project)
        assertEquals(lib, project.libRs.readText())
    }

    // --- 2.4 file operations -----------------------------------------------------------

    @Test
    fun fileOpsRoundTripAndTraversalIsRejected() {
        val m = manager()
        val p = m.create("files")
        assertNull("parent traversal must be rejected", m.safeResolve(p, "../evil.rs"))
        assertNull("nested traversal must be rejected", m.safeResolve(p, "src/../../evil.rs"))
        assertNull("absolute paths must be rejected", m.safeResolve(p, "/etc/passwd"))
        assertNotNull(m.safeResolve(p, "src/util.rs"))

        m.writeFile(p, "src/util.rs", "pub fn v() -> u32 { 42 }\n")
        assertEquals("pub fn v() -> u32 { 42 }\n", m.readFile(p, "src/util.rs"))

        m.createFile(p, "src/helper.rs")
        assertTrue(File(p.dir, "src/helper.rs").isFile)
        assertEquals("", m.readFile(p, "src/helper.rs"))

        val renamed = m.renameFile(p, "src/helper.rs", "src/renamed.rs")
        assertEquals("src/renamed.rs", renamed)
        assertFalse(File(p.dir, "src/helper.rs").exists())
        assertTrue(File(p.dir, "src/renamed.rs").isFile)

        m.deleteFile(p, "src/renamed.rs")
        assertFalse(File(p.dir, "src/renamed.rs").exists())

        val listed = m.listFiles(p)
        assertTrue(listed.contains("Cargo.toml"))
        assertTrue(listed.contains("src/main.rs"))
        assertTrue(listed.contains("src/util.rs"))
        assertFalse("generated wrapper must stay hidden", listed.contains("src/lib.rs"))
    }

    @Test
    fun protectedAndNonEditableFilesCannotBeWrittenOrDeleted() {
        val m = manager()
        val p = m.create("guarded")
        assertThrows(IllegalArgumentException::class.java) { m.writeFile(p, "src/lib.rs", "x") }
        assertThrows(IllegalArgumentException::class.java) { m.deleteFile(p, "src/main.rs") }
        assertThrows(IllegalArgumentException::class.java) { m.deleteFile(p, "Cargo.toml") }
        assertThrows(IllegalArgumentException::class.java) { m.renameFile(p, "src/main.rs", "src/entry.rs") }
        assertThrows(IllegalArgumentException::class.java) { m.writeFile(p, "target/x.rs", "x") }
    }

    @Test
    fun diagnosticPathMapsProjectFilesOnly() {
        val m = manager()
        val p = m.create("diag")
        assertEquals("src/main.rs", m.diagnosticPath(p, "src/main.rs"))
        assertEquals("src/util.rs", m.diagnosticPath(p, "src/util.rs"))
        assertEquals("src/main.rs", m.diagnosticPath(p, "${p.dir.absolutePath}/src/main.rs"))
        assertNull(m.diagnosticPath(p, "src/lib.rs"))
        assertNull(m.diagnosticPath(p, "../escape.rs"))
    }

    @Test
    fun extraDependenciesAreDetectedInGraphicsManifest() {
        val sdk = File(tmp.root, "sdk").apply { mkdirs() }
        val g = manager().create("gfx", ProjectManager.Template.GraphicsTriangle, sdk)
        assertFalse(ProjectManager.graphicsTomlHasExtraDeps(g))

        g.cargoToml.writeText(
            g.cargoToml.readText().replace("[dependencies]\n", "[dependencies]\nserde = \"1\"\n"),
        )
        assertTrue(ProjectManager.graphicsTomlHasExtraDeps(g))
    }

    @Test
    fun recentOrdersByOpenTimeAndLimits() {
        val m = manager()
        val a = m.create("a")
        val b = m.create("b")
        val c = m.create("c")
        m.markOpened(a, 100)
        m.markOpened(b, 300)
        m.markOpened(c, 200)
        assertEquals(listOf("b", "c", "a"), m.recent(5).map { it.name })
        assertEquals(listOf("b", "c"), m.recent(2).map { it.name })
    }

    @Test
    fun renameProjectMovesItsRecentEntry() {
        val m = manager()
        val p = m.create("old")
        m.markOpened(p, 123)
        val renamed = m.renameProject(p, "New Name")
        assertEquals("new_name", renamed.name)
        assertTrue(File(tmp.root, "new_name").isDirectory)
        assertFalse(File(tmp.root, "old").exists())
        val recent = m.recent()
        assertEquals(listOf("new_name"), recent.map { it.name })
    }

    @Test
    fun deleteForgetsTheRecentEntry() {
        val m = manager()
        val p = m.create("gone")
        m.markOpened(p)
        m.delete(p)
        assertTrue(m.recent().isEmpty())
    }

    @Test
    fun recentSkipsProjectsWhoseDirectoryVanished() {
        val m = manager()
        val p = m.create("vanished")
        m.markOpened(p)
        p.dir.deleteRecursively()
        assertTrue(m.recent().isEmpty())
    }

    @Test
    fun renameRejectsAnExistingProjectName() {
        val m = manager()
        val a = m.create("alpha")
        m.create("beta")
        assertThrows(IllegalArgumentException::class.java) { m.renameProject(a, "beta") }
    }
}