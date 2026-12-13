package org.rusty.app.toolchain

import android.content.Context
import android.os.Build
import android.os.StatFs
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.rusty.app.BuildConfig
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.projects.ProjectManager

/**
 * First-run toolchain onboarding: downloads the bundle from the release URL embedded at
 * build time, verifies it against the embedded SHA-256, and installs it atomically.
 * The download is resumable and reports progress; a free-space check runs first.
 */
class ToolchainProvisioner(private val context: Context) {

    sealed interface State {
        data object Installed : State
        data object NotInstalled : State
        data class Downloading(val bytes: Long, val total: Long) : State
        data object Extracting : State
        data class Failed(val message: String) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val deviceAbi = ToolchainManager.abiFor(Build.SUPPORTED_ABIS.firstOrNull() ?: "")
    private val manager: ToolchainManager? = deviceAbi?.let { ToolchainManager(context.filesDir, it) }

    private val _state = MutableStateFlow<State>(
        if (isInstalledNow()) State.Installed else State.NotInstalled,
    )
    val state: StateFlow<State> = _state.asStateFlow()

    /** True when this build was made with a bundle URL + SHA (the release workflow does this). */
    val configured: Boolean
        get() = BuildConfig.TOOLCHAIN_BUNDLE_URL.isNotBlank() &&
            BuildConfig.TOOLCHAIN_BUNDLE_SHA256.isNotBlank()

    fun isInstalledNow(): Boolean {
        val abi = deviceAbi ?: return false
        val production = ToolchainManager(context.filesDir, abi).installedOrNull()
        val validation = ToolchainManager(File(context.filesDir, "validation"), abi).installedOrNull()
        return production != null || validation != null
    }

    fun refresh() {
        if (isInstalledNow()) _state.value = State.Installed
    }

    fun install() {
        val m = manager ?: run {
            _state.value = State.Failed("This device's CPU ABI is not supported.")
            return
        }
        if (!configured) {
            _state.value = State.Failed("Toolchain download is not configured in this build.")
            return
        }
        _state.value = State.NotInstalled
        scope.launch {
            val cache = File(context.cacheDir, "rusty-toolchain.zip")
            try {
                download(BuildConfig.TOOLCHAIN_BUNDLE_URL, cache)
                _state.value = State.Extracting
                m.installFromZip(cache, BuildConfig.TOOLCHAIN_BUNDLE_SHA256)
                cache.delete()
                _state.value = State.Installed
                warmUp()
            } catch (e: Exception) {
                _state.value = State.Failed(e.message ?: "Toolchain install failed")
            }
        }
    }

    /**
     * Pre-build the wgpu dependency graph via the SAME build path as a normal project
     * (so the shared cache key matches), from the real triangle template. Public so the
     * UI can retry after a failed warm-up. Progress/result are published on [WarmUpState].
     */
    fun warmUp() {
        val installed = manager?.installedOrNull() ?: return
        if (WarmUpState.running.value) return
        if (!batteryOkToWarmUp()) {
            WarmUpState.append("warm-up skipped (battery low, not charging)")
            return
        }
        scope.launch {
            WarmUpState.set(true)
            WarmUpState.setFailed(false)
            WarmUpState.setCompiled(0)
            val startedAt = System.currentTimeMillis()
            WarmUpState.append("warm-up start")
            try {
                val sdk = File(installed.prefix, "sdk")
                val warmManager = ProjectManager(File(File(context.filesDir, "rusty/warmup"), "projects"))
                val project = warmManager.list().firstOrNull()
                    ?: warmManager.create("warmup", ProjectManager.Template.GraphicsTriangle, sdk)
                val result = ProjectBuilder.build(context, installed, project) { n ->
                    WarmUpState.setCompiled(n)
                }
                val ms = System.currentTimeMillis() - startedAt
                val phase = result.output.lineSequence()
                    .firstOrNull { it.startsWith("phase timing") } ?: "(no phase timing)"
                WarmUpState.append("warm-up ${if (result.success) "ok" else "FAILED"} in ${ms}ms; $phase")
                WarmUpState.setFailed(!result.success)
            } catch (e: Exception) {
                WarmUpState.append("warm-up error: ${e.message}")
                WarmUpState.setFailed(true)
            } finally {
                WarmUpState.set(false)
            }
        }
    }

    /** Warm up only when the battery is not low (or the device is charging). */
    private fun batteryOkToWarmUp(): Boolean {
        val bm = context.getSystemService(android.os.BatteryManager::class.java) ?: return true
        val capacity = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (capacity in 0..19) return bm.isCharging
        return true
    }

    private fun download(url: String, dest: File) {
        // Peak usage is the zip (~470 MB) plus the extracted tree (~1.5 GB).
        val free = StatFs(context.filesDir.absolutePath).availableBytes
        if (free < REQUIRED_FREE_BYTES) {
            throw ToolchainException(
                "Not enough free space: need about 2.5 GB, have ${free / (1024 * 1024)} MB.",
            )
        }

        val existing = if (dest.isFile) dest.length() else 0L
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 120_000
            setRequestProperty("Accept-Encoding", "identity")
            if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
        }
        conn.connect()
        try {
            val code = conn.responseCode
            val resuming = code == HttpURLConnection.HTTP_PARTIAL
            if (code != HttpURLConnection.HTTP_OK && !resuming) {
                throw ToolchainException("Download failed (HTTP $code).")
            }
            val start = if (resuming) existing else 0L
            val total = if (resuming) start + conn.contentLengthLong else conn.contentLengthLong
            _state.value = State.Downloading(start, total)

            dest.parentFile?.mkdirs()
            conn.inputStream.use { input ->
                FileOutputStream(dest, resuming).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var written = start
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        written += read
                        _state.value = State.Downloading(written, total)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val REQUIRED_FREE_BYTES = 2_500_000_000L
    }
}