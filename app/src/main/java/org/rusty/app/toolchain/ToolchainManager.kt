package org.rusty.app.toolchain

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import org.json.JSONObject

/** Thrown when a toolchain bundle cannot be installed. */
class ToolchainException(message: String) : Exception(message)

/**
 * Installs and locates the on-device Rust toolchain under
 * `filesDir/rusty/toolchain/<rustVersion>/<abi>/`.
 *
 * Installation is atomic: the bundle is extracted to a temporary sibling and only
 * renamed into place after a successful checksum + layout check, so a corrupt or
 * partial download never leaves a half-installed toolchain.
 */
class ToolchainManager(
    private val baseDir: File,
    private val abi: String,
    val rustVersion: String = RUST_VERSION,
) {
    /** A successfully installed toolchain. */
    data class Installed(
        val prefix: File,
        val abi: String,
        val rustVersion: String,
    ) {
        /** Rust target triple for this ABI. */
        val triple: String
            get() = if (abi == "aarch64") "aarch64-linux-android" else "x86_64-linux-android"

        val rustc: File get() = File(prefix, "bin/rustc")
        val cargo: File get() = File(prefix, "bin/cargo")
        /** Termux's `ndk-sysroot` package installs here. */
        val ndkSysroot: File get() = File(prefix, "sysroot")

        /** Bundled rust-analyzer (M3b); older M3a toolchains lack it until reinstalled. */
        val rustAnalyzer: File get() = File(prefix, "bin/rust-analyzer")

        /** Bundled rust-src library directory used by rust-analyzer for the sysroot. */
        val rustSrcLibrary: File get() = File(prefix, "lib/rustlib/src/rust/library")

        val hasAnalyzer: Boolean get() = rustAnalyzer.isFile && rustSrcLibrary.isDirectory
    }

    val prefix: File = File(baseDir, "rusty/toolchain/$rustVersion/$abi")

    fun isInstalled(): Boolean = File(prefix, "bin/rustc").isFile

    fun installedOrNull(): Installed? =
        if (isInstalled()) Installed(prefix, abi, rustVersion) else null

    fun installedSizeBytes(): Long =
        if (!prefix.exists()) 0L
        else prefix.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /**
     * Verify [bundle] against [expectedSha256] (when provided) and extract it to [prefix].
     * Throws [ToolchainException] on checksum mismatch, corrupt zip, or bad layout.
     * A null/blank expected hash is used only for user-selected local import files; the
     * zip layout and manifest (rust version + ABI) are still verified atomically.
     */
    fun installFromZip(bundle: File, expectedSha256: String?) {
        if (!bundle.isFile) throw ToolchainException("Bundle not found: ${bundle.path}")
        if (!expectedSha256.isNullOrBlank()) {
            val actual = sha256(bundle)
            if (!actual.equals(expectedSha256.trim(), ignoreCase = true)) {
                throw ToolchainException(
                    "Toolchain checksum mismatch (expected $expectedSha256, got $actual).",
                )
            }
        }

        val temp = File(prefix.parentFile, "${prefix.name}.partial")
        temp.deleteRecursively()
        temp.mkdirs()
        try {
            unzipInto(bundle, temp)
        } catch (e: Exception) {
            temp.deleteRecursively()
            throw ToolchainException("Failed to extract toolchain: ${e.message}")
        }
        for (required in listOf("bin/rustc", "bin/cargo", "bin/rust-analyzer")) {
            if (!File(temp, required).isFile) {
                temp.deleteRecursively()
                throw ToolchainException("Bundle is missing $required; refusing to install.")
            }
        }
        if (!File(temp, "lib/rustlib/src/rust/library").isDirectory) {
            temp.deleteRecursively()
            throw ToolchainException("Bundle is missing rust-src (lib/rustlib/src/rust/library); refusing to install.")
        }
        verifyManifest(temp)

        prefix.deleteRecursively()
        prefix.parentFile?.mkdirs()
        if (!temp.renameTo(prefix)) {
            temp.deleteRecursively()
            throw ToolchainException("Could not move toolchain into place at ${prefix.path}")
        }
    }

    /**
     * Refuse a bundle whose Rust version or ABI does not match this app.
     * The manifest is written by `tools/toolchain/make_bundle.py`.
     */
    private fun verifyManifest(dir: File) {
        val manifest = File(dir, "rusty-manifest.json")
        if (!manifest.isFile) throw ToolchainException("Bundle is missing rusty-manifest.json.")
        val json = try {
            JSONObject(manifest.readText())
        } catch (e: Exception) {
            throw ToolchainException("Bundle manifest is unreadable: ${e.message}")
        }
        val bundleRust = json.optString("rustVersion")
        val bundleAbi = json.optString("abi")
        if (bundleRust != rustVersion) {
            throw ToolchainException(
                "Bundle Rust version $bundleRust does not match app $rustVersion.",
            )
        }
        if (bundleAbi != abi) {
            throw ToolchainException("Bundle ABI $bundleAbi does not match device ABI $abi.")
        }
    }

    fun uninstall() {
        prefix.deleteRecursively()
    }

    private fun unzipInto(zip: File, dest: File) {
        val canonicalDest = dest.canonicalFile
        ZipInputStream(bundleStream(zip)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val target = File(dest, entry.name)
                // Guard against zip-slip.
                if (!target.canonicalFile.toPath().startsWith(canonicalDest.toPath())) {
                    throw ToolchainException("Illegal path in bundle: ${entry.name}")
                }
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    FileOutputStream(target).use { out -> zis.copyTo(out) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun bundleStream(zip: File) = zip.inputStream()

    companion object {
        const val RUST_VERSION = "1.100.1"

        /** Map an Android ABI name to the Termux bundle ABI. */
        fun abiFor(androidAbi: String): String? = when (androidAbi) {
            "arm64-v8a" -> "aarch64"
            "x86_64" -> "x86_64"
            else -> null
        }

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}