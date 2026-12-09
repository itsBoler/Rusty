package org.rusty.app

import android.net.Uri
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
import org.rusty.app.validation.ValidationController

/**
 * Verifies the *phone-only* in-app validation path (the same code the UI calls)
 * end-to-end on the emulator: import a bundle file -> install -> compile -> run.
 * This de-risks the physical-device run, which has no host for debugging.
 */
@RunWith(AndroidJUnit4::class)
class ValidationControllerTest {

    @Test
    fun inAppControllerInstallsCompilesAndRuns() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val url = args.getString("toolchainUrl")
        val sha = args.getString("toolchainSha")
        assumeTrue("toolchainUrl/toolchainSha not provided", url != null && sha != null)

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val zip = File(context.cacheDir, "validation-controller.zip")
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 180_000
        }.inputStream.use { input -> zip.outputStream().use { input.copyTo(it) } }

        val controller = ValidationController(context)
        controller.importToolchain(Uri.fromFile(zip), sha!!)
        val installed = withTimeout(180_000) {
            controller.phase.first { it == "Installed" || it == "Failed" }
        }
        assertTrue("install phase=$installed\n${controller.log.value}", installed == "Installed")

        controller.runHello()
        val done = withTimeout(180_000) {
            controller.phase.first { it == "Success" || it == "Failed" }
        }
        assertTrue("run phase=$done\n${controller.log.value}", done == "Success")
        assertTrue("missing output:\n${controller.log.value}", controller.log.value.contains("Result: 30"))
    }
}