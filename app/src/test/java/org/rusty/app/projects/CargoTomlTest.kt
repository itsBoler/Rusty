package org.rusty.app.projects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CargoTomlTest {

    private val manifest = """
        [package]
        name = "g"
        version = "0.1.0"
        edition = "2021"

        [dependencies]
        rusty = { path = "sdk/rusty", features = ["wgpu"] }

        [profile.dev]
        debug = 1
    """.trimIndent() + "\n"

    @Test
    fun addsDependencyInsideDependenciesSectionPreservingRest() {
        val out = CargoToml.addDependency(manifest, "cfg-if", "1")
        assertTrue(out.contains("[dependencies]\nrusty = { path = \"sdk/rusty\", features = [\"wgpu\"] }\ncfg-if = \"1\"\n"))
        assertTrue(out.contains("[profile.dev]\ndebug = 1"))
        assertTrue(out.endsWith("\n"))
        assertTrue(CargoToml.hasDependency(out, "cfg-if"))
    }

    @Test
    fun addsFeaturesAndCreatesMissingSection() {
        val out = CargoToml.addDependency("[package]\nname = \"x\"\n", "serde", "1.0", listOf("derive", "std"))
        assertTrue(out.contains("[dependencies]\nserde = { version = \"1.0\", features = [\"derive\", \"std\"] }"))
    }

    @Test
    fun rejectsExistingInvalidAndUnsafeValues() {
        val existing = assertThrows(CargoToml.Failure::class.java) {
            CargoToml.addDependency(manifest, "rusty", "1")
        }
        assertEquals("dependency_exists", existing.code)
        assertThrows(CargoToml.Failure::class.java) { CargoToml.addDependency(manifest, "../evil", "1") }
        assertThrows(CargoToml.Failure::class.java) { CargoToml.addDependency(manifest, "x", "1\"\n[bad]") }
        assertThrows(CargoToml.Failure::class.java) { CargoToml.addDependency(manifest, "x", "1", listOf("bad feature")) }
        assertFalse(CargoToml.hasDependency(manifest, "cfg-if"))
    }
}
