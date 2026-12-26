package org.rusty.app.storage

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StorageMigrationTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun write(file: File, text: String) {
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    @Test
    fun copiesVerifiesKeepsOriginalsAndSkipsTarget() {
        val internal = File(tmp.root, "internal")
        val external = File(tmp.root, "external")
        val src = File(internal, "hello")
        write(File(src, "Cargo.toml"), "[package]\nname=\"hello\"\n")
        write(File(src, "src/main.rs"), "fn main() {}\n")
        write(File(src, "Cargo.lock"), "# lock\n")
        write(File(src, ".rusty-kind"), "terminal\n")
        write(File(src, "target/debug/huge.so"), "not copied")
        write(File(internal, ".rusty-recent.tsv"), "hello\t123\n")

        val result = StorageMigration.migrateAll(internal, external)
        assertEquals(listOf("hello"), result.migrated)
        assertTrue(result.errors.isEmpty())

        val dst = File(external, "hello")
        assertEquals("fn main() {}\n", File(dst, "src/main.rs").readText())
        assertEquals("terminal\n", File(dst, ".rusty-kind").readText())
        assertFalse("target must stay app-private/not migrated", File(dst, "target").exists())
        assertTrue("originals are kept until the user confirms", File(src, "src/main.rs").isFile)
        assertTrue(File(external, ".rusty-recent.tsv").isFile)

        // Second run skips existing projects without overwriting user changes.
        write(File(dst, "src/main.rs"), "fn main() { /* new */ }\n")
        val again = StorageMigration.migrateAll(internal, external)
        assertEquals(listOf("hello"), again.skipped)
        assertTrue(again.migrated.isEmpty())
        assertEquals("fn main() { /* new */ }\n", File(dst, "src/main.rs").readText())
    }

    @Test
    fun verifyTreeDetectsContentMismatch() {
        val a = File(tmp.root, "a")
        val b = File(tmp.root, "b")
        write(File(a, "src/main.rs"), "one")
        write(File(b, "src/main.rs"), "two")
        assertFalse(StorageMigration.verifyTree(a, b))
        write(File(b, "src/main.rs"), "one")
        assertTrue(StorageMigration.verifyTree(a, b))
    }
}
