package org.rusty.app.projects

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.rusty.app.toolchain.ToolchainManager

class ProjectBuilderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun installed(): ToolchainManager.Installed {
        val prefix = File(tmp.root, "tc")
        for (crate in listOf("rusty-abi", "rusty-wrapper", "rusty")) {
            File(prefix, "sdk/$crate/src").mkdirs()
            File(prefix, "sdk/$crate/Cargo.toml").writeText("[package]\nname = \"$crate\"\n")
            File(prefix, "sdk/$crate/src/lib.rs").writeText("// $crate\n")
        }
        return ToolchainManager.Installed(prefix, "x86_64", "1.100.1")
    }

    @Test
    fun sdkFingerprintIsStableForUnchangedSources() {
        val toolchain = installed()
        assertEquals(
            ProjectBuilder.sdkFingerprint(toolchain),
            ProjectBuilder.sdkFingerprint(toolchain),
        )
    }

    @Test
    fun sdkFingerprintChangesWhenSdkSourceChanges() {
        val toolchain = installed()
        val before = ProjectBuilder.sdkFingerprint(toolchain)
        File(toolchain.prefix, "sdk/rusty/src/lib.rs").appendText("\npub fn guarded() {}\n")
        val after = ProjectBuilder.sdkFingerprint(toolchain)
        assertNotEquals("an SDK source change must change the cache key input", before, after)
    }

    @Test
    fun sdkFingerprintChangesWhenManifestChanges() {
        val toolchain = installed()
        val before = ProjectBuilder.sdkFingerprint(toolchain)
        File(toolchain.prefix, "sdk/rusty/Cargo.toml").appendText("\n[features]\nwgpu = []\n")
        assertNotEquals(before, ProjectBuilder.sdkFingerprint(toolchain))
    }

    private fun lock(rootName: String, wgpuVersion: String): String = """
        version = 4

        [[package]]
        name = "$rootName"
        version = "0.1.0"
        dependencies = ["rusty", "wgpu"]

        [[package]]
        name = "rusty"
        version = "0.1.0"

        [[package]]
        name = "wgpu"
        version = "$wgpuVersion"
        source = "registry+https://github.com/rust-lang/crates.io-index"
        checksum = "deadbeef"
    """.trimIndent()

    @Test
    fun lockFingerprintIgnoresRootPackageName() {
        // A project's own name is in Cargo.lock; it must not change the dependency-set key.
        assertEquals(
            ProjectBuilder.lockFingerprintOf(lock("warmup", "0.20.1")),
            ProjectBuilder.lockFingerprintOf(lock("throwaway", "0.20.1")),
        )
    }

    @Test
    fun lockFingerprintChangesWithDependencyVersions() {
        assertNotEquals(
            ProjectBuilder.lockFingerprintOf(lock("a", "0.20.1")),
            ProjectBuilder.lockFingerprintOf(lock("a", "0.20.2")),
        )
    }
}