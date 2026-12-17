package org.rusty.app

import android.os.Build
import android.os.StatFs
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainManager

/**
 * Automated update/cache check: after a warm-up build (via the SAME path as a normal
 * project), a brand-new graphics project must reuse it — very few crates recompile and
 * the build is fast. This is the regression that made the first post-update build take
 * over a minute: the warm-up and new projects resolved different dependency sets.
 *
 * The full "install previous release, update in place" flow is a device step; this test
 * covers the same code path (cold cache → warm-up → new project).
 */
@RunWith(AndroidJUnit4::class)
class WarmUpCacheTest {

    @Test
    fun secondProjectReusesWarmUpCache() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val abi = ToolchainManager.abiFor(Build.SUPPORTED_ABIS[0]) ?: return

        // Disk guard: toolchain (~1.5 GB) + a wgpu debug cache can be large.
        val free = StatFs(context.filesDir.absolutePath).availableBytes
        assumeTrue("insufficient free space: $free bytes", free > 3_000_000_000L)

        // Locate the toolchain, or install it from the instrumentation args.
        var installed = ToolchainManager(context.filesDir, abi).installedOrNull()
            ?: ToolchainManager(File(context.filesDir, "validation"), abi).installedOrNull()
        if (installed == null) {
            val args = InstrumentationRegistry.getArguments()
            val url = args.getString("toolchainUrl")
            val sha = args.getString("toolchainSha")
            assumeTrue("no toolchain and no URL", url != null && sha != null)
            val zip = File(context.cacheDir, "warmup-toolchain.zip")
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 180_000
            }.inputStream.use { input -> zip.outputStream().use { input.copyTo(it) } }
            ToolchainManager(File(context.filesDir, "validation"), abi).installFromZip(zip, sha!!)
            zip.delete()
            installed = ToolchainManager(File(context.filesDir, "validation"), abi).installedOrNull()
        }
        val toolchain = requireNotNull(installed)
        val sdk = File(toolchain.prefix, "sdk")

        // Clean the shared cache so the warm-up is its first writer.
        ProjectBuilder.targetDir(context).deleteRecursively()

        val base = File(context.cacheDir, "warmup-cache-test").apply { deleteRecursively() }
        val manager = ProjectManager(base)
        val warmup = manager.create("warmup", ProjectManager.Template.GraphicsTriangle, sdk)
        val throwaway = manager.create("throwaway", ProjectManager.Template.GraphicsTriangle, sdk)

        val warm = ProjectBuilder.build(context, toolchain, warmup)
        assertTrue("warm-up build failed:\n${warm.output.takeLast(2000)}", warm.success)

        // Simulate an app update / relaunch: the derived key is unchanged, so the cache is kept.
        val cacheResult = ProjectBuilder.ensureCacheKey(context, toolchain)
        assertTrue("cache was cleared on an unchanged key", !cacheResult.cleared)

        val result = ProjectBuilder.build(context, toolchain, throwaway)
        assertTrue("second build failed:\n${result.output.takeLast(2000)}", result.success)

        println(
            "WARMUP_CACHE_TEST: compiled=${result.compiled} fresh=${result.fresh} " +
                "cargo=${result.cargoMs}ms crates=${result.compiledCrates}",
        )
        // The only crate that may recompile is the user's own (plus, at most, one build
        // script). Every dependency must be reused. The counter reports unique crates;
        // the full wgpu template is ~62 unique crates (the old log counted cargo units,
        // so it read ~76). A device with a bigger resolution should exceed this floor.
        assertTrue(
            "expected only the user crate to recompile, got ${result.compiledCrates}",
            result.compiled <= 2,
        )
        val minFresh = if (isEmulator()) 55 else 60
        assertTrue(
            "expected fresh>=$minFresh after warm-up, got fresh=${result.fresh} " +
                "(compiled=${result.compiledCrates})",
            result.fresh >= minFresh,
        )
        val maxMs = if (isEmulator()) 60_000 else 10_000
        assertTrue(
            "expected the reuse build under $maxMs ms, took ${result.cargoMs} ms",
            result.cargoMs < maxMs,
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