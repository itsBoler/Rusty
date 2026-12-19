package org.rusty.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.exec.ExecutionController
import org.rusty.app.exec.ExecutionState
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.projects.ProjectManager

/**
 * Item 2.4 end-to-end checks: multiple source files build, and adding unrelated crates to
 * a graphics project keeps the wgpu units cached and never changes the shared lock.
 */
@RunWith(AndroidJUnit4::class)
class MultiFileTest {

    private fun manager(name: String): ProjectManager {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val base = File(context.cacheDir, name).apply { deleteRecursively() }
        return ProjectManager(base)
    }

    @Test
    fun multiFileTerminalProjectBuildsAndRuns() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tc = TestToolchain.ensure(context)
        assumeTrue("no toolchain installed", tc != null)
        val toolchain = tc!!

        val p = manager("multi-test").create("multi_${System.currentTimeMillis()}")
        File(p.dir, "src/util.rs").apply { parentFile?.mkdirs() }
            .writeText("pub fn value() -> u32 { 42 }\n")
        p.mainRs.writeText("mod util;\n\nfn main() {\n    println!(\"{}\", util::value());\n}\n")

        val result = ProjectBuilder.build(context, toolchain, p)
        assertTrue("multi-file build failed:\n${result.output.takeLast(2000)}", result.success)
        val so = result.sharedLibrary ?: error("no library produced")

        val controller = ExecutionController(
            File(context.applicationInfo.nativeLibraryDir, "librusty_runtime.so"),
            so,
        )
        controller.runSample()
        withTimeout(60_000) {
            controller.state.first { it is ExecutionState.Finished || it is ExecutionState.Failed }
        }
        assertTrue("program output missing:\n${controller.output.value}", controller.output.value.contains("42"))
    }

    @Test
    fun addingADependencyKeepsWgpuCachedAndTheCanonicalLockUnchanged() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tc = TestToolchain.ensure(context)
        assumeTrue("no toolchain installed", tc != null)
        val toolchain = tc!!
        assumeTrue("cache not warm; skipping", TestToolchain.isWarm(context, toolchain))

        val sdk = File(toolchain.prefix, "sdk")
        val manager = manager("dep-test")
        val p = manager.create("dep_${System.currentTimeMillis()}", ProjectManager.Template.GraphicsTriangle, sdk)

        val warm = ProjectBuilder.build(context, toolchain, p)
        assertTrue("graphics build failed:\n${warm.output.takeLast(2000)}", warm.success)
        val canonicalBefore = ProjectBuilder.lockFingerprint(context)
        assertTrue("expected a canonical lock", canonicalBefore != null)
        val canonicalText = ProjectBuilder.graphicsLock(context).readText()

        // Reproduce the on-device failing condition: the project has extra deps and NO
        // lock yet, so a missing canonical seed would re-resolve the whole graph against
        // the live index (newer autocfg/num-traits -> wgpu rebuild cascade).
        File(p.dir, "Cargo.lock").delete()

        // Add a tiny crate that is already in the wgpu dependency tree, so no network is
        // needed and the point is the *cache* behaviour.
        p.cargoToml.writeText(
            p.cargoToml.readText().replace("[dependencies]\n", "[dependencies]\ncfg-if = \"1\"\n"),
        )
        val after = ProjectBuilder.build(context, toolchain, p)

        assertTrue("build after adding a dependency failed:\n${after.output.takeLast(3000)}", after.success)
        assertTrue(
            "wgpu must stay cached, recompiled: ${after.compiledCrates}",
            after.compiledCrates.none { it == "wgpu" || it.startsWith("wgpu_") || it == "naga" },
        )
        assertTrue(
            "expected only the project (and maybe cfg-if) to compile, got ${after.compiledCrates}",
            after.compiled <= 3,
        )
        val projectLock = File(p.dir, "Cargo.lock")
        assertTrue("project lock missing", projectLock.isFile)
        val diff = ProjectBuilder.lockDiff(canonicalText, projectLock.readText())
        assertTrue(
            "canonical package versions must not change: ${diff.changed}",
            diff.changed.isEmpty(),
        )
        assertEquals(
            "one project's extra dependency must not change the shared lock",
            canonicalBefore,
            ProjectBuilder.lockFingerprint(context),
        )
    }
}