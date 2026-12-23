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

    private fun manifest(rust: String = "1.100.1", abi: String = "x86_64") =
        """{"rustVersion":"$rust","abi":"$abi"}"""

    private fun makeZip(name: String = "bundle", vararg entries: Pair<String, String>): File {
        val zip = File(tmp.root, "$name-${System.nanoTime()}.zip")
        ZipOutputStream(zip.outputStream()).use { zos ->
            for ((n, content) in entries) {
                zos.putNextEntry(ZipEntry(n))
                zos.write(content.toByteArray())
                zos.closeEntry()
            }
        }
        return zip
    }

    private fun validZip(rust: String = "1.100.1", abi: String = "x86_64"): File =
        makeZip(
            "valid",
            "bin/rustc" to "fake-rustc",
            "bin/cargo" to "fake-cargo",
            "bin/rust-analyzer" to "fake-ra",
            "lib/rustlib/src/rust/library/" to "",
            "rusty-manifest.json" to manifest(rust, abi),
        )

    private fun manager(abi: String = "x86_64") =
        ToolchainManager(tmp.root, abi).also { it.uninstall() }

    @Test
    fun installsCompatibleBundle() {
        val zip = validZip()
        val m = manager()
        m.installFromZip(zip, ToolchainManager.sha256(zip))
        assertTrue(m.isInstalled())
        assertTrue(File(m.prefix, "bin/rustc").isFile)
        assertTrue(File(m.prefix, "bin/rust-analyzer").isFile)
        assertTrue(m.installedSizeBytes() > 0)
    }

    @Test
    fun importsLocalBundleWithoutExpectedHashAfterManifestChecks() {
        val zip = validZip()
        val m = manager()
        m.installFromZip(zip, null)
        assertTrue(m.isInstalled())
        assertTrue(m.installedOrNull()!!.hasAnalyzer)
    }

    @Test
    fun rejectsBundleMissingAnalyzer() {
        val zip = makeZip(
            "nora",
            "bin/rustc" to "fake-rustc",
            "bin/cargo" to "fake-cargo",
            "lib/rustlib/src/rust/library/" to "",
            "rusty-manifest.json" to manifest(),
        )
        val m = manager()
        try {
            m.installFromZip(zip, null)
            throw AssertionError("expected ToolchainException")
        } catch (expected: ToolchainException) {
            assertTrue(expected.message!!.contains("rust-analyzer"))
            assertFalse(m.isInstalled())
        }
    }

    @Test
    fun rejectsChecksumMismatch() {
        val zip = validZip()
        val m = manager()
        try {
            m.installFromZip(zip, "deadbeef")
            throw AssertionError("expected ToolchainException")
        } catch (expected: ToolchainException) {
            assertFalse(m.isInstalled())
        }
    }

    @Test
    fun rejectsBundleMissingRustc() {
        val zip = makeZip("norustc", "bin/cargo" to "x", "rusty-manifest.json" to manifest())
        val m = manager()
        try {
            m.installFromZip(zip, ToolchainManager.sha256(zip))
            throw AssertionError("expected ToolchainException")
        } catch (expected: ToolchainException) {
            assertFalse(m.isInstalled())
        }
    }

    @Test
    fun rejectsRustVersionMismatch() {
        val zip = validZip(rust = "9.9.9")
        val m = manager()
        try {
            m.installFromZip(zip, ToolchainManager.sha256(zip))
            throw AssertionError("expected ToolchainException")
        } catch (expected: ToolchainException) {
            assertTrue(expected.message!!.contains("Rust version"))
            assertFalse(m.isInstalled())
        }
    }

    @Test
    fun rejectsAbiMismatch() {
        val zip = validZip(abi = "aarch64")
        val m = manager(abi = "x86_64")
        try {
            m.installFromZip(zip, ToolchainManager.sha256(zip))
            throw AssertionError("expected ToolchainException")
        } catch (expected: ToolchainException) {
            assertTrue(expected.message!!.contains("ABI"))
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