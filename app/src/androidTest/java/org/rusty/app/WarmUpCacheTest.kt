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
 * Automated cache check: after a warm-up build (via the SAME path as a normal project),
 * a throwaway graphics project must reuse it — i.e. very few crates recompile. Guards
 * against the regression where the warm-up and normal builds used different cache keys.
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

        // Simulate an app update / relaunch: the key is unchanged, so the cache must be kept.
        val cacheResult = ProjectBuilder.ensureCacheKey(context, toolchain)
        assertTrue("cache was cleared on an unchanged key", !cacheResult.cleared)

        val result = ProjectBuilder.build(context, toolchain, throwaway)
        assertTrue("second build failed:\n${result.output.takeLast(2000)}", result.success)

        val phase = result.output.lineSequence().firstOrNull { it.startsWith("phase timing") } ?: ""
        println("WARMUP_CACHE_TEST: $phase")
        val fresh = Regex("fresh=(\\d+)").find(phase)?.groupValues?.get(1)?.toInt() ?: -1
        assertTrue("expected fresh>=70 after warm-up, got fresh=$fresh ($phase)", fresh >= 70)
    }
}