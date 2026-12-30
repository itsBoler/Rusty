package org.rusty.app.projects

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectTreeOpsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun manager() = ProjectManager(File(tmp.root, "projects"))

    @Test
    fun treeHidesGeneratedAndBuildPathsAndShowsFolders() {
        val m = manager()
        val p = m.create("tree")
        File(p.dir, "src/util.rs").writeText("fn u() {}\n")
        File(p.dir, "src/sub").mkdirs()
        File(p.dir, "src/sub/deep.rs").writeText("fn d() {}\n")
        File(p.dir, "Cargo.lock").writeText("# lock\n")
        File(p.dir, "target/debug").mkdirs()
        File(p.dir, "target/debug/x").writeText("x")
        val paths = m.listTree(p).map { it.path }
        assertTrue("src" in paths)
        assertTrue("src/main.rs" in paths)
        assertTrue("src/util.rs" in paths)
        assertTrue("src/sub" in paths)
        assertTrue("src/sub/deep.rs" in paths)
        assertTrue("Cargo.lock" in paths)
        assertFalse("src/lib.rs" in paths)
        assertFalse(paths.any { it.startsWith("target") })
        assertFalse(paths.any { it.startsWith(".rusty-") })
        assertTrue(m.listTree(p).first { it.path == "src" }.isDirectory)
    }

    @Test
    fun createRenameDuplicateMoveDeleteAndProtection() {
        val m = manager()
        val p = m.create("ops")
        assertEquals("src/helpers", m.createFolder(p, "src/helpers"))
        assertEquals("src/helpers/a.rs", m.createAnyFile(p, "src/helpers/a.rs"))
        m.writeFile(p, "src/helpers/a.rs", "fn a() {}\n")

        val dup = m.duplicatePath(p, "src/helpers/a.rs")
        assertEquals("src/helpers/a_copy.rs", dup)
        assertTrue(File(p.dir, dup).isFile)

        val moved = m.movePath(p, dup, "src/b.rs")
        assertEquals("src/b.rs", moved)
        assertFalse(File(p.dir, dup).exists())
        assertTrue(File(p.dir, "src/b.rs").isFile)

        val renamedFolder = m.renamePath(p, "src/helpers", "src/utils")
        assertEquals("src/utils", renamedFolder)
        assertTrue(File(p.dir, "src/utils/a.rs").isFile)

        m.deletePath(p, "src/utils")
        assertFalse(File(p.dir, "src/utils").exists())

        assertThrows(IllegalArgumentException::class.java) { m.deletePath(p, "src") }
        assertThrows(IllegalArgumentException::class.java) { m.deletePath(p, "Cargo.toml") }
        // The entry file can be renamed/moved; the generated wrapper follows it.
        val entryRenamed = m.renamePath(p, "src/main.rs", "src/entry.rs")
        assertEquals("src/entry.rs", entryRenamed)
        assertTrue(File(p.dir, "src/entry.rs").isFile)
        assertTrue(p.libRs.readText().contains("include!(\"entry.rs\")"))
        val entryMoved = m.movePath(p, "src/entry.rs", "src/app/start.rs")
        assertEquals("src/app/start.rs", entryMoved)
        assertTrue(p.libRs.readText().contains("include!(\"app/start.rs\")"))
        m.deletePath(p, "src/app/start.rs")
        assertFalse(File(p.dir, "src/app/start.rs").exists())
        assertThrows(IllegalArgumentException::class.java) { m.createAnyFile(p, "../escape.rs") }
    }
}
