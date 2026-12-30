package org.rusty.app.toolchain

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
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

    companion object {
        /** Warn before starting a ~470 MB download on a metered connection. */
        fun isMeteredNetwork(context: Context): Boolean = runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            cm.isActiveNetworkMetered
        }.getOrDefault(false)
    }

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
        if (!isInstalledNow()) _state.value = State.NotInstalled
        scope.launch {
            // Key the resumable cache by expected SHA so a partial from an older bundle can
            // never be resumed into the new one (which caused checksum mismatch/HTTP 416).
            val sha = BuildConfig.TOOLCHAIN_BUNDLE_SHA256.trim()
            val cache = File(context.cacheDir, "rusty-toolchain-${sha.take(16)}.zip")
            // Clean up the old unkeyed cache file if present.
            runCatching { File(context.cacheDir, "rusty-toolchain.zip").delete() }
            try {
                download(BuildConfig.TOOLCHAIN_BUNDLE_URL, cache)
            } catch (e: Exception) {
                _state.value = State.Failed(e.message ?: "Toolchain download failed")
                return@launch
            }
            _state.value = State.Extracting
            try {
                m.installFromZip(cache, sha)
                cache.delete()
                _state.value = State.Installed
                warmUp()
            } catch (e: Exception) {
                // Never keep a zip that failed checksum/extraction; the next retry must
                // download a clean file (otherwise Range requests can hit HTTP 416).
                runCatching { cache.delete() }
                _state.value = State.Failed(e.message ?: "Toolchain install failed")
            }
        }
    }

    /**
     * Install a toolchain bundle the user already downloaded (SAF picker), without a
     * network download. Layout, rustVersion/ABI manifest and atomic replacement are still
     * verified; the embedded checksum is not required because the file may be a bundle from
     * a previous release with identical contents.
     */
    fun importBundle(uri: Uri) {
        val m = manager ?: run {
            _state.value = State.Failed("This device's CPU ABI is not supported.")
            return
        }
        _state.value = State.Extracting
        scope.launch {
            val tmp = File(context.cacheDir, "rusty-toolchain-import.zip")
            try {
                tmp.delete()
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw ToolchainException("Could not open the selected toolchain file.")
                input.use { src -> tmp.outputStream().use { dst -> src.copyTo(dst) } }
                m.installFromZip(tmp, null)
                tmp.delete()
                _state.value = State.Installed
                warmUp()
            } catch (e: Exception) {
                runCatching { tmp.delete() }
                _state.value = State.Failed(e.message ?: "Toolchain import failed")
            }
        }
    }

    /**
     * Re-run the warm-up on demand (Developer tools retry). Delegates to the shared
     * [WarmUp] so it uses the same build path/key as a normal project and after a
     * toolchain install.
     */
    fun warmUp(force: Boolean = false) {
        val installed = manager?.installedOrNull() ?: return
        WarmUp.run(context, installed, force = force, ignoreBattery = true)
    }

    private fun download(url: String, dest: File) {
        // Peak usage is the zip (~500 MB) plus the extracted tree (~1.6 GB).
        val free = StatFs(context.filesDir.absolutePath).availableBytes
        if (free < REQUIRED_FREE_BYTES) {
            throw ToolchainException(
                "Not enough free space: need about 2.5 GB, have ${free / (1024 * 1024)} MB.",
            )
        }
        if (downloadOnce(url, dest, allowResume = true)) return
        // HTTP 416: a stale/oversized partial cannot be resumed — restart from zero once.
        runCatching { dest.delete() }
        if (!downloadOnce(url, dest, allowResume = false)) {
            throw ToolchainException("Download failed (HTTP 416).")
        }
    }

    /** Returns false only for a recoverable HTTP 416 range failure. */
    private fun downloadOnce(url: String, dest: File, allowResume: Boolean): Boolean {
        if (!allowResume) runCatching { dest.delete() }
        val existing = if (allowResume && dest.isFile) dest.length() else 0L
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 120_000
            setRequestProperty("Accept-Encoding", "identity")
            if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
        }
        conn.connect()
        try {
            val code = conn.responseCode
            if (code == 416) return false
            val resuming = code == HttpURLConnection.HTTP_PARTIAL && existing > 0
            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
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
            return true
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val REQUIRED_FREE_BYTES = 2_500_000_000L
    }
}