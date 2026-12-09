package org.rusty.app.toolchain

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ToolchainManagerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun makeZip(vararg entries: Pair<String, String>): File {
        val zip = File(tmp.root, "bundle-${System.nanoTime()}.zip")
        ZipOutputStream(zip.outputStream()).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray())
                zos.closeEntry()
            }
        }
        return zip
    }

    private fun manager(abi: String = "x86_64") =
        ToolchainManager(tmp.root, abi).also { it.uninstall() }

    @Test
    fun installsValidBundle() {
        val zip = makeZip("bin/rustc" to "fake-rustc", "bin/cargo" to "fake-cargo")
        val sha = ToolchainManager.sha256(zip)
        val m = manager()

        m.installFromZip(zip, sha)

        assertTrue(m.isInstalled())
        assertTrue(File(m.prefix, "bin/rustc").isFile)
        assertEquals("fake-cargo", File(m.prefix, "bin/cargo").readText())
        assertTrue(m.installedSizeBytes() > 0)
    }

    @Test
    fun rejectsChecksumMismatch() {
        val zip = makeZip("bin/rustc" to "x")
        val m = manager()
        try {
            m.installFromZip(zip, "deadbeef")
            throw AssertionError("expected ToolchainException")
        } catch (expected: ToolchainException) {
            assertFalse(m.isInstalled())
            assertFalse(m.prefix.exists())
        }
    }

    @Test
    fun rejectsBundleMissingRustc() {
        val zip = makeZip("bin/cargo" to "x")
        val m = manager()
        try {
            m.installFromZip(zip, ToolchainManager.sha256(zip))
            throw AssertionError("expected ToolchainException")
        } catch (expected: ToolchainException) {
            assertFalse(m.isInstalled())
        }
    }

    @Test
    fun mapsAndroidAbis() {
        assertEquals("aarch64", ToolchainManager.abiFor("arm64-v8a"))
        assertEquals("x86_64", ToolchainManager.abiFor("x86_64"))
        assertNull(ToolchainManager.abiFor("armeabi-v7a"))
    }
}