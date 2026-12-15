package org.rusty.app.projects

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        assertTrue(project.mainRs.readText().contains("ctx.clear("))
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
}