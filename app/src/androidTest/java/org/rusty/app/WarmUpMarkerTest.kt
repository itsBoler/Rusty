package org.rusty.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.os.Build
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.diagnostics.DiagnosticsStore
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.WarmUp

/**
 * Warm-up pending-state (v0.2.7 regression): stamping the cache key must not mark a pending
 * change as done; only a successful warm-up/graphics build does. Requires a warm cache so it
 * stays fast (the cold path is covered by [WarmUpCacheTest]).
 */
@RunWith(AndroidJUnit4::class)
class WarmUpMarkerTest {

    @Test
    fun pendingChangeRunsWarmUpAndTheNextProjectReusesIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tc = TestToolchain.ensure(context)
        assumeTrue("no toolchain installed", tc != null)
        val toolchain = tc!!

        val keyFile = File(ProjectBuilder.targetDir(context), ".rusty-warm-key")
        // Ensure a recorded warm-up exists for the current key (fast, the cache is warm).
        if (ProjectBuilder.needsWarmUp(context, toolchain)) {
            runBlocking { WarmUp.runNow(context, toolchain, ignoreBattery = true) }
        }
        assertFalse(ProjectBuilder.needsWarmUp(context, toolchain))
        assertTrue("expected a warm-up marker for the current key", keyFile.isFile)

        // Simulate an app update that changes the key: the marker no longer matches.
        keyFile.writeText("stale-key")
        assertTrue("a stale marker must make the warm-up pending", ProjectBuilder.needsWarmUp(context, toolchain))

        // The startup path stamps the display key; that must NOT satisfy the pending warm-up.
        ProjectBuilder.ensureCacheKey(context, toolchain)
        assertTrue(
            "stamping the cache key must not consume a pending warm-up",
            ProjectBuilder.needsWarmUp(context, toolchain),
        )

        // Running the warm-up for the current key clears the pending state.
        val ok = runBlocking { WarmUp.runNow(context, toolchain, ignoreBattery = true) }
        assertTrue("warm-up failed", ok)
        assertFalse("warm-up still pending after success", ProjectBuilder.needsWarmUp(context, toolchain))

        // The warm-up itself must reuse the cache (the v0.2.6 update regression): it must
        // not recompile the dependency graph just because the marker changed.
        val record = DiagnosticsStore.readWarmUp(context)
        assertTrue("no warm-up record", record != null)
        val warm = record!!
        assertTrue("warm-up recompiled ${warm.compiled} crates", warm.compiled <= 2)
        assertTrue("warm-up fresh=${warm.fresh}, expected >= 60", warm.fresh >= 60)
        // An update that only moves the warm-up marker must not cost a rebuild: the warm-up
        // should be a cargo no-op (device ~0.8 s; the emulator is slower).
        val maxWarmMs = if (isEmulator()) 10_000 else 2_000
        assertTrue("warm-up took ${warm.durationMs} ms, expected < $maxWarmMs ms", warm.durationMs < maxWarmMs)

        // A brand-new graphics project must reuse the cache (only its own crate compiles).
        val manager = ProjectManager(File(context.cacheDir, "marker-test").apply { deleteRecursively() })
        val project = manager.create(
            "marker_${System.currentTimeMillis()}",
            ProjectManager.Template.GraphicsTriangle,
            File(toolchain.prefix, "sdk"),
        )
        val result = ProjectBuilder.build(context, toolchain, project)
        assertTrue("project build failed:\n${result.output.takeLast(2000)}", result.success)
        assertTrue("expected only the user crate to recompile, got ${result.compiledCrates}", result.compiled <= 2)
    }

    @Test
    fun retryWarmUpSurvivesAndRecordsAResult() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tc = TestToolchain.ensure(context)
        assumeTrue("no toolchain installed", tc != null)
        val toolchain = tc!!
        assumeTrue("cache not warm; skipping fast retry test", TestToolchain.isWarm(context, toolchain))

        val before = DiagnosticsStore.readWarmUp(context)?.timestampMs ?: 0L
        val ok = runBlocking { WarmUp.runNow(context, toolchain, force = true, ignoreBattery = true) }
        assertTrue("retry warm-up failed", ok)

        val after = DiagnosticsStore.readWarmUp(context)
        assertTrue("no warm-up record written", after != null && after.timestampMs >= before)
        assertTrue(
            "retry warm-up decision not recorded",
            DiagnosticsStore.readCacheDecisions(context).any { it.reason == "retry warm-up requested" },
        )
    }

    private fun isEmulator(): Boolean {
        val fp = Build.FINGERPRINT.lowercase()
        return fp.startsWith("generic") || fp.contains("emulator") ||
            Build.MODEL.contains("Emulator", ignoreCase = true) ||
            Build.MODEL.contains("Android SDK built for", ignoreCase = true) ||
            Build.HARDWARE.contains("goldfish") || Build.HARDWARE.contains("ranchu") ||
            Build.PRODUCT.contains("sdk") || Build.PRODUCT.contains("emulator")
    }
}