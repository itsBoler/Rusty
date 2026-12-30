package org.rusty.app

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseConfigTest {
    private fun repoFile(rel: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, rel)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("$rel not found")
    }

    @Test
    fun releaseBuildEnablesR8AndHasJniKeepRules() {
        val gradle = repoFile("app/build.gradle.kts").readText()
        assertTrue(gradle.contains("isMinifyEnabled = true"))
        assertTrue(gradle.contains("isShrinkResources = true"))
        val rules = repoFile("app/proguard-rules.pro").readText()
        assertTrue(rules.contains("GraphicsHost"))
        assertTrue(rules.contains("com.termux.**"))
        assertFalse(rules.contains("no keep rules are required"))
    }

    @Test
    fun releaseWorkflowTestsAndShipsShrunkBuild() {
        val release = repoFile(".github/workflows/release.yml").readText()
        assertTrue(release.contains("assembleRelease"))
        assertTrue(release.contains("-PexcludeDemoLibs=true"))
        val ci = repoFile(".github/workflows/android-ci.yml").readText()
        assertTrue(ci.contains("-PexcludeDemoLibs=true"))
        val gradle = repoFile("app/build.gradle.kts").readText()
        assertTrue(gradle.contains("libgfx_triangle.so"))
        assertTrue(gradle.contains("libgfx_clear.so"))
        assertTrue(gradle.contains("libgfx_probe.so"))
        assertTrue(gradle.contains("libspin.so"))
        assertTrue(gradle.contains("libhello.so"))
    }
}
