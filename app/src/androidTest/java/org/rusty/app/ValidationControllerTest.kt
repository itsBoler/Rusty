package org.rusty.app

import android.net.Uri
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
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.validation.ValidationController

/**
 * Verifies the phone-only in-app validation path (import → install → compile → run).
 * Reuses the shared `filesDir/validation` toolchain if a prior device test already
 * installed it, so the suite installs the (~1.5 GB) toolchain only once.
 */
@RunWith(AndroidJUnit4::class)
class ValidationControllerTest {

    @Test
    fun inAppControllerInstallsCompilesAndRuns() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val abi = ToolchainManager.abiFor(Build.SUPPORTED_ABIS[0]) ?: "x86_64"
        val controller = ValidationController(context)

        val alreadyInstalled =
            ToolchainManager(File(context.filesDir, "validation"), abi).isInstalled()
        if (!alreadyInstalled) {
            val args = InstrumentationRegistry.getArguments()
            val url = args.getString("toolchainUrl")
            val sha = args.getString("toolchainSha")
            assumeTrue("no toolchain and no URL", url != null && sha != null)

            val zip = File(context.cacheDir, "validation-controller.zip")
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 180_000
            }.inputStream.use { input -> zip.outputStream().use { input.copyTo(it) } }

            controller.importToolchain(Uri.fromFile(zip), sha!!)
            val phase = withTimeout(180_000) {
                controller.phase.first { it == "Installed" || it == "Failed" }
            }
            assertTrue("install phase=$phase\n${controller.log.value}", phase == "Installed")
            zip.delete()
        }

        controller.runHello()
        val done = withTimeout(180_000) {
            controller.phase.first { it == "Success" || it == "Failed" }
        }
        assertTrue("run phase=$done\n${controller.log.value}", done == "Success")
        assertTrue("missing output:\n${controller.log.value}", controller.log.value.contains("Result: 30"))
    }
}