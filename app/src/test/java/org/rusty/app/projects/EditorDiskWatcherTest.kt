package org.rusty.app.projects

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EditorDiskWatcherTest {
    @Test
    fun steadyStatePollsDoNoContentReadsOrFileListings() {
        val dir = Files.createTempDirectory("editor-watch").toFile()
        try {
            File(dir, "src").mkdirs()
            val main = File(dir, "src/main.rs")
            main.writeText("fn main() {}\n")
            var lists = 0
            var reads = 0
            val watcher = EditorDiskWatcher(
                projectDir = dir,
                listFiles = { lists++; listOf("src/main.rs") },
                resolve = { rel -> File(dir, rel) },
                readText = { f -> reads++; f.readText() },
            )
            // First poll seeds the cache (1 list + 1 read).
            val initial = watcher.poll("src/main.rs")
            assertNotNull(initial)
            val seeded = initial!!
            assertEquals(listOf("src/main.rs"), seeded.files)
            assertEquals("fn main() {}\n", seeded.file!!.text)
            assertEquals(1, lists)
            assertEquals(1, reads)

            // 50 idle polls: old watcher would do 50 listings + 50 full reads.
            var updates = 0
            repeat(50) {
                if (watcher.poll("src/main.rs") != null) updates++
            }
            assertEquals(0, updates)
            assertEquals(1, lists)
            assertEquals(1, reads)

            // One content edit (same byte length) is detected with one read.
            val later = FileTime.fromMillis(System.currentTimeMillis() + 2_000)
            main.writeText("fn main() {}\n".replace("{}", "{ }")) // one char longer
            Files.setLastModifiedTime(main.toPath(), later)
            val changed = watcher.poll("src/main.rs")
            assertNotNull(changed)
            assertEquals("fn main() { }\n", changed!!.file!!.text)
            assertEquals(2, reads)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun newFileInsideSrcUpdatesFileListEvenIfRootMtimeIsUnchanged() {
        val dir = Files.createTempDirectory("editor-watch-src").toFile()
        try {
            File(dir, "src").mkdirs()
            File(dir, "src/main.rs").writeText("fn main() {}\n")
            val watcher = EditorDiskWatcher(
                projectDir = dir,
                listFiles = {
                    listOf("src/main.rs") + File(dir, "src").listFiles()
                        ?.filter { it.isFile && it.extension == "rs" && it.name != "main.rs" }
                        ?.map { "src/${it.name}" }
                        ?.sorted()
                        .orEmpty()
                },
                resolve = { rel -> File(dir, rel) },
            )
            assertNotNull(watcher.poll("src/main.rs"))
            assertNull(watcher.poll("src/main.rs"))

            // Creating a file changes src/ mtime, not the project root's recorded mtime.
            val before = File(dir, "src/extra.rs")
            before.writeText("fn extra() {}\n")
            val created = watcher.poll("src/main.rs")
            assertNotNull("creating src/extra.rs should relist files", created)
            val createdUpdate = created!!
            assertEquals(listOf("src/main.rs", "src/extra.rs"), createdUpdate.files)
            assertNull("content file is unchanged", createdUpdate.file)
            assertNull(watcher.poll("src/main.rs"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun atomicReplaceWithSameSizeAndMtimeIsDetected() {
        val dir = Files.createTempDirectory("editor-watch-atomic").toFile()
        try {
            File(dir, "src").mkdirs()
            val main = File(dir, "src/main.rs")
            main.writeText("aaa")
            val watcher = EditorDiskWatcher(
                projectDir = dir,
                listFiles = { listOf("src/main.rs") },
                resolve = { rel -> File(dir, rel) },
            )
            assertNotNull(watcher.poll("src/main.rs"))
            assertNull(watcher.poll("src/main.rs"))

            val originalTime = Files.getLastModifiedTime(main.toPath())
            val temp = File(dir, "src/.replace")
            temp.writeText("bbb")
            Files.setLastModifiedTime(temp.toPath(), originalTime)
            Files.move(
                temp.toPath(),
                main.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            )
            // Same length and same mtime: only the inode/fileKey change reveals it.
            val replaced = watcher.poll("src/main.rs")
            assertNotNull("atomic replace with same size+mtime must be detected", replaced)
            assertEquals("bbb", replaced!!.file!!.text)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fileDeletionAndRecreationAreDetected() {
        val dir = Files.createTempDirectory("editor-watch-del").toFile()
        try {
            File(dir, "src").mkdirs()
            val main = File(dir, "src/main.rs")
            main.writeText("a")
            val watcher = EditorDiskWatcher(
                projectDir = dir,
                listFiles = { listOf("src/main.rs") },
                resolve = { rel -> File(dir, rel) },
            )
            assertNotNull(watcher.poll("src/main.rs"))
            assertNull(watcher.poll("src/main.rs"))
            main.delete()
            val deleted = watcher.poll("src/main.rs")
            assertNotNull(deleted)
            assertEquals(false, deleted!!.file!!.exists)
            Thread.sleep(20)
            main.writeText("b")
            Files.setLastModifiedTime(main.toPath(), FileTime.fromMillis(System.currentTimeMillis() + 2_000))
            val recreated = watcher.poll("src/main.rs")
            assertNotNull(recreated)
            assertEquals(true, recreated!!.file!!.exists)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun directoryShapeChangeSignalsTreeRefreshWithoutContentRead() {
        val dir = Files.createTempDirectory("editor-watch-shape").toFile()
        try {
            File(dir, "src").mkdirs()
            File(dir, "src/main.rs").writeText("fn main() {}\n")
            var reads = 0
            val watcher = EditorDiskWatcher(
                projectDir = dir,
                listFiles = { listOf("src/main.rs") },
                resolve = { rel -> File(dir, rel) },
                readText = { f -> reads++; f.readText() },
            )
            assertNotNull(watcher.poll("src/main.rs"))
            assertNull(watcher.poll("src/main.rs"))
            assertEquals(1, reads)

            File(dir, "assets").mkdirs()
            File(dir, "assets/note.txt").writeText("hi")
            val changed = watcher.poll("src/main.rs")
            assertNotNull("new asset should notify the explorer", changed)
            assertEquals(listOf("src/main.rs"), changed!!.files)
            assertNull("active file content did not change", changed.file)
            assertEquals(1, reads)
        } finally {
            dir.deleteRecursively()
        }
    }
}
