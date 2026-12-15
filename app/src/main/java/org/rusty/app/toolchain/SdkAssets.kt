package org.rusty.app.toolchain

import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import java.io.File
import java.security.MessageDigest

/**
 * Ships the vendored Rusty SDK (`<toolchain>/sdk`) as APK assets and re-syncs it into the
 * installed toolchain **only when its content changes**.
 *
 * The toolchain (rustc/cargo) is kept across app updates, but the SDK crates are the
 * *compile-time* code baked into every user program (the graphics loop, panic catching,
 * heartbeat/outcome reporting). Syncing them from assets lets an update fix crash handling
 * without a ~470 MB re-download, and the content-hash marker avoids touching file mtimes —
 * and therefore cargo's fingerprints — on a release that does not change the SDK.
 */
object SdkAssets {
    private const val ASSET_ROOT = "sdk"
    private const val MARKER = ".rusty-sdk-hash"

    @Synchronized
    fun sync(context: Context, toolchain: ToolchainManager.Installed) {
        val sdkDir = File(toolchain.prefix, "sdk")
        val marker = File(sdkDir, MARKER)
        val want = assetHash(context.assets)
        if (marker.isFile && marker.readText().trim() == want) return

        try {
            sdkDir.deleteRecursively()
            sdkDir.mkdirs()
            copy(assets = context.assets, path = ASSET_ROOT, dest = sdkDir)
            marker.writeText(want)
        } catch (e: Exception) {
            // Keep the previously installed SDK if the sync fails; process isolation still
            // contains crashes even without the updated panic handling.
            Log.w("RustySdkAssets", "SDK sync failed: ${e.message}")
        }
    }

    /** SHA-256 over every asset path + contents, so the marker changes iff the SDK does. */
    private fun assetHash(assets: AssetManager): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun walk(path: String) {
            val children = assets.list(path)
            if (children.isNullOrEmpty()) {
                digest.update(path.toByteArray())
                digest.update(0.toByte())
                assets.open(path).use { input ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                    }
                }
                digest.update(0.toByte())
                return
            }
            for (child in children.sorted()) walk("$path/$child")
        }
        walk(ASSET_ROOT)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun copy(assets: AssetManager, path: String, dest: File) {
        val children = assets.list(path)
        if (children.isNullOrEmpty()) {
            // A leaf file.
            dest.parentFile?.mkdirs()
            assets.open(path).use { input -> dest.outputStream().use { input.copyTo(it) } }
            return
        }
        dest.mkdirs()
        for (child in children) copy(assets, "$path/$child", File(dest, child))
    }
}