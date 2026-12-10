package org.rusty.app

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.compilation.BuildEnvironment
import org.rusty.app.compilation.Builder
import org.rusty.app.exec.ExecutionController
import org.rusty.app.exec.ExecutionState
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainManager

/**
 * Creates a **user** Cargo project, compiles it on-device with the installed
 * toolchain, and runs the produced `cdylib` through the Rusty runtime.
 */
@RunWith(AndroidJUnit4::class)
class ProjectRunTest {

    @Test
    fun userProjectCompilesAndRuns() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val abi = ToolchainManager.abiFor(Build.SUPPORTED_ABIS[0]) ?: "x86_64"
        val manager = ToolchainManager(File(context.filesDir, "validation"), abi)
        if (!manager.isInstalled()) {
            val args = InstrumentationRegistry.getArguments()
            val url = args.getString("toolchainUrl")
            val sha = args.getString("toolchainSha")
            assumeTrue("toolchain not installed and no URL provided", url != null && sha != null)
            val zip = File(context.cacheDir, "project-toolchain.zip")
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 180_000
            }.inputStream.use { input -> zip.outputStream().use { input.copyTo(it) } }
            manager.installFromZip(zip, sha!!)
            zip.delete()
        }
        val toolchain = manager.installedOrNull() ?: error("toolchain not installed")

        val projects = ProjectManager(File(context.filesDir, "projects"))
        val project = projects.create("proj_${System.currentTimeMillis()}")
        projects.writeMain(
            project,
            "fn main() {\n    println!(\"Product {}\", 6 * 7);\n}\n",
        )

        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val env = BuildEnvironment(
            toolchain = toolchain,
            nativeLibDir = nativeDir,
            clangTarget = "${toolchain.triple}31",
            triple = toolchain.triple,
            targetDir = File(project.dir, "target"),
            cargoHome = File(context.filesDir, "rusty/cargo"),
        )
        val result = Builder(env).compile(project.dir)
        assertTrue(
            "project compile failed:\n${result.output.takeLast(2000)}",
            result.success,
        )
        val so = result.sharedLibrary ?: error("no library produced")

        val controller = ExecutionController(File(nativeDir, "librusty_runtime.so"), so)
        controller.runSample()
        val state = withTimeout(30_000) {
            controller.state.first { it is ExecutionState.Finished || it is ExecutionState.Failed }
        }
        val output = controller.output.value
        assertTrue("missing output:\n$output", output.contains("Product 42"))
        assertTrue("expected success, got $state\n$output", state is ExecutionState.Finished && state.isSuccess)
    }
}