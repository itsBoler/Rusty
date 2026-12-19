package org.rusty.app.toolchain

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * A **stable** home for the wrapper executables cargo uses as its compiler/linker.
 *
 * Cargo fingerprints the **path** of the `RUSTC`/`CARGO_TARGET_*_LINKER` programs; the
 * app's `nativeLibraryDir` changes on every in-place update, so pointing cargo there made
 * every app update recompile the whole dependency graph (measured on-device). Copying the
 * wrappers into `filesDir/rusty/bin` keeps the paths stable across updates, so cached units
 * stay valid. [fingerprint] hashes the *source* wrappers so a genuinely changed compiler
 * still forces a rebuild via the cache key.
 */
object WrapperBin {
    private val NAMES = listOf("librusty_rustc.so", "librusty_linker.so", "librusty_lld.so")
    private const val MARKER = ".wrapper-hash"

    @Volatile
    private var memoDir: String? = null

    @Volatile
    private var memoFingerprint: String? = null

    fun stableDir(context: Context): File = File(context.filesDir, "rusty/bin")

    /** Copy the wrappers to a stable directory if needed and return it (executable). */
    @Synchronized
    fun ensure(context: Context): File {
        val src = File(context.applicationInfo.nativeLibraryDir)
        val dst = stableDir(context)
        val want = fingerprint(context)
        val marker = File(dst, MARKER)
        if (marker.isFile && marker.readText().trim() == want) {
            // Still guarantee the executables exist/are executable.
            NAMES.forEach { File(dst, it).takeIf { f -> f.isFile }?.setExecutable(true, false) }
            return dst
        }
        dst.mkdirs()
        for (name in NAMES) {
            val source = File(src, name)
            if (!source.isFile) continue
            val target = File(dst, name)
            if (!target.isFile || !target.readBytes().contentEquals(source.readBytes())) {
                source.copyTo(target, overwrite = true)
            }
            target.setExecutable(true, false)
        }
        marker.writeText(want)
        return dst
    }

    /** Drop the memoized fingerprint (called on memory pressure; recomputed on demand). */
    @Synchronized
    fun clearMemo() {
        memoDir = null
        memoFingerprint = null
    }

    /** SHA-256 of the three source wrappers (path + content): changes only when the app ships new ones. */
    fun fingerprint(context: Context): String {
        val src = File(context.applicationInfo.nativeLibraryDir)
        val key = src.absolutePath
        memoFingerprint?.let { if (memoDir == key) return it }
        val digest = MessageDigest.getInstance("SHA-256")
        for (name in NAMES) {
            digest.update(name.toByteArray())
            digest.update(0.toByte())
            File(src, name).takeIf { it.isFile }?.let { digest.update(it.readBytes()) }
            digest.update(0.toByte())
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        memoDir = key
        memoFingerprint = hash
        return hash
    }
}