package org.rusty.app.projects

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BuildCacheTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun file(dir: File, rel: String, bytes: Int): File {
        val out = File(dir, rel)
        out.parentFile?.mkdirs()
        out.writeBytes(ByteArray(bytes) { (it and 0x7f).toByte() })
        return out
    }

    private fun standardProject(base: File, name: String): ProjectManager.Project {
        val dir = File(base, name).apply { mkdirs() }
        File(dir, "src").mkdirs()
        File(dir, "Cargo.toml").writeText(
            "[package]\nname = \"app\"\nversion = \"0.1.0\"\nedition = \"2021\"\n\n" +
                "[lib]\ncrate-type = [\"cdylib\", \"rlib\"]\n\n[dependencies]\nwinit = \"0.30\"\n",
        )
        File(dir, "src/lib.rs").writeText("pub extern \"C\" fn android_main() {}\n")
        File(dir, "Cargo.lock").writeText("version = 4\n")
        return ProjectManager.Project(name, dir)
    }

    @Test
    fun breakdownCountsEveryBuildFolderAndMarksOrphans() {
        val filesDir = tmp.newFolder("files")
        val projectsDir = tmp.newFolder("projects")
        val p1 = standardProject(projectsDir, "one")
        val p2 = standardProject(projectsDir, "two")

        file(BuildCache.sharedTargetDir(filesDir), "shared.rlib", 101)
        file(ProjectBuilder.standardWarmDir(filesDir), "warm.rlib", 202)
        val t1 = ProjectBuilder.privateTargetDir(filesDir, p1)!!
        val t2 = ProjectBuilder.privateTargetDir(filesDir, p2)!!
        file(t1, "one.o", 303)
        file(t2, "two.o", 404)
        val orphan = File(BuildCache.projectTargetsDir(filesDir), "orphan-target")
        file(orphan, "orphan.o", 505)
        file(BuildCache.analyzerTargetDir(filesDir), "analyzer.o", 606)
        file(BuildCache.validationTargetDir(filesDir), "validation.o", 707)
        file(BuildCache.cargoHomeDir(filesDir), "registry.crate", 808)
        file(BuildCache.validationCargoDir(filesDir), "validation.crate", 909)

        val b = BuildCache.breakdown(filesDir, listOf(p1, p2))
        assertEquals(101L, b.sharedBytes)
        assertEquals(202L, b.standardWarmBytes)
        assertEquals(303L + 404L + 505L, b.projectTargetsBytes)
        assertEquals(606L, b.analyzerBytes)
        assertEquals(707L, b.validationTargetBytes)
        assertEquals(808L, b.cargoHomeBytes)
        assertEquals(909L, b.validationCargoBytes)
        assertEquals(101L + 202L + 303L + 404L + 505L + 606L + 707L, b.totalBytes)
        assertEquals(3, b.projectTargets.size)
        assertEquals(1, b.orphanTargets.size)
        assertTrue(b.projectTargets.any { it.projectName == "one" && !it.orphan && it.bytes == 303L })
        assertTrue(b.projectTargets.any { it.orphan && it.id == "orphan-target" && it.bytes == 505L })

        val cleaned = BuildCache.cleanOrphanProjectTargets(filesDir, listOf(p1, p2))
        assertEquals(1, cleaned.deletedTargets)
        assertEquals(505L, cleaned.freedBytes)
        assertFalse(orphan.exists())
        assertTrue(File(t1, "one.o").isFile)
        assertTrue(File(t2, "two.o").isFile)
        assertEquals(0, BuildCache.breakdown(filesDir, listOf(p1, p2)).orphanTargets.size)
    }

    @Test
    fun clearAllRemovesEveryBuildFolderButKeepsCargoRegistriesAndProjects() {
        val filesDir = tmp.newFolder("clear-files")
        val projectsDir = tmp.newFolder("clear-projects")
        val p = standardProject(projectsDir, "keep")
        val target = ProjectBuilder.privateTargetDir(filesDir, p)!!
        val dirs = listOf(
            BuildCache.sharedTargetDir(filesDir),
            ProjectBuilder.standardWarmDir(filesDir),
            BuildCache.standardWarmTempDir(filesDir),
            BuildCache.projectTargetsDir(filesDir),
            BuildCache.analyzerTargetDir(filesDir),
            BuildCache.validationTargetDir(filesDir),
        )
        dirs.forEachIndexed { i, d -> file(d, "f$i.o", 10 + i) }
        val cargo = file(BuildCache.cargoHomeDir(filesDir), "registry.crate", 50)
        val validationCargo = file(BuildCache.validationCargoDir(filesDir), "validation.crate", 60)
        val source = File(p.dir, "src/lib.rs")

        BuildCache.clearAll(filesDir)

        dirs.forEach { assertFalse("${it.name} must be deleted", it.exists()) }
        assertTrue("cargo registry kept for offline builds", cargo.isFile)
        assertTrue("validation cargo kept", validationCargo.isFile)
        assertTrue("project source untouched", source.isFile)
        assertFalse("private target removed", target.exists())
        assertEquals(0L, BuildCache.cacheSizeBytes(filesDir, listOf(p)))
    }

    @Test
    fun deleteProjectTargetNeverDeletesTheSharedGraphicsCache() {
        val filesDir = tmp.newFolder("delete-target-files")
        val projectsDir = tmp.newFolder("delete-target-projects")
        val standard = standardProject(projectsDir, "std")
        val privateTarget = ProjectBuilder.privateTargetDir(filesDir, standard)!!
        file(privateTarget, "libapp.so", 10)
        val sharedFile = file(BuildCache.sharedTargetDir(filesDir), "shared.rlib", 20)

        assertTrue(BuildCache.deleteProjectTarget(filesDir, standard))
        assertFalse(privateTarget.exists())
        assertTrue(sharedFile.isFile)

        val terminalDir = File(projectsDir, "plain").apply { mkdirs() }
        File(terminalDir, "src").mkdirs()
        File(terminalDir, "Cargo.toml").writeText("[package]\nname = \"plain\"\nversion = \"0.1.0\"\n")
        File(terminalDir, "src/lib.rs").writeText("pub extern \"C\" fn rusty_entry() -> i32 { 0 }\n")
        val terminal = ProjectManager.Project("plain", terminalDir)
        assertFalse("shared target must never be deleted with one project", BuildCache.deleteProjectTarget(filesDir, terminal))
        assertTrue(sharedFile.isFile)
    }
}
