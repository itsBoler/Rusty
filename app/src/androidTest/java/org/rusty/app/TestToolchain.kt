package org.rusty.app

import android.content.Context
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.rusty.app.compilation.BuildOptions
import org.rusty.app.toolchain.ToolchainManager

/** Locates (or installs from instrumentation args) the on-device toolchain for tests. */
object TestToolchain {
    fun ensure(context: Context): ToolchainManager.Installed? {
        val abi = ToolchainManager.abiFor(Build.SUPPORTED_ABIS.firstOrNull() ?: "") ?: return null
        ToolchainManager(context.filesDir, abi).installedOrNull()?.let { return it }
        ToolchainManager(File(context.filesDir, "validation"), abi).installedOrNull()?.let { return it }
        val args = InstrumentationRegistry.getArguments()
        val url = args.getString("toolchainUrl") ?: return null
        val sha = args.getString("toolchainSha") ?: return null
        val zip = File(context.cacheDir, "test-toolchain.zip")
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 180_000
        }.inputStream.use { input -> zip.outputStream().use { input.copyTo(it) } }
        ToolchainManager(File(context.filesDir, "validation"), abi).installFromZip(zip, sha)
        zip.delete()
        return ToolchainManager(File(context.filesDir, "validation"), abi).installedOrNull()
    }

    /** True when a warm-up artifact exists (the cache has been warmed at least once). */
    fun isWarm(context: Context, toolchain: ToolchainManager.Installed): Boolean =
        File(
            org.rusty.app.projects.ProjectBuilder.targetDir(context),
            "${toolchain.triple}/${BuildOptions.profileDir()}/libwarmup.so",
        ).isFile
}