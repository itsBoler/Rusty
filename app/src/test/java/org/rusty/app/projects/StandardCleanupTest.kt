package org.rusty.app.projects

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StandardCleanupTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun removesStandardFoldersOnceAndKeepsOtherData() {
        val filesDir = tmp.newFolder("files")
        val projectTargets = File(filesDir, "rusty/project-target/abc").apply {
            parentFile?.mkdirs()
            writeText("old")
        }
        val standardWarm = File(filesDir, "rusty/standard-warm/deps/libdep.rlib").apply {
            parentFile?.mkdirs()
            writeText("old")
        }
        val sharedCache = File(filesDir, "rusty/target/keep.rlib").apply {
            parentFile?.mkdirs()
            writeText("keep")
        }
        val projectSource = File(filesDir, "projects/keep/src/lib.rs").apply {
            parentFile?.mkdirs()
            writeText("source")
        }

        assertTrue(StandardCleanup.runIfNeeded(filesDir))
        assertFalse(projectTargets.exists())
        assertFalse(standardWarm.exists())
        assertFalse(File(filesDir, "rusty/project-target").exists())
        assertFalse(File(filesDir, "rusty/standard-warm").exists())
        assertTrue(sharedCache.isFile)
        assertTrue(projectSource.isFile)
        assertTrue(File(filesDir, "rusty/.standard-cleanup-done").isFile)

        // One-time marker: folders created later are not touched by a later startup.
        val recreated = File(filesDir, "rusty/standard-warm/new").apply {
            parentFile?.mkdirs()
            writeText("new")
        }
        assertFalse(StandardCleanup.runIfNeeded(filesDir))
        assertTrue(recreated.isFile)
    }

    @Test
    fun missingFoldersStillMarkCleanupDone() {
        val filesDir = tmp.newFolder("empty-files")
        assertTrue(StandardCleanup.runIfNeeded(filesDir))
        assertTrue(File(filesDir, "rusty/.standard-cleanup-done").isFile)
    }
}
