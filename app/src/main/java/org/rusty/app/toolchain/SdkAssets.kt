package org.rusty.app.toolchain

import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import java.io.File
import org.rusty.app.BuildConfig

/**
 * Ships the vendored Rusty SDK (`<toolchain>/sdk`) as APK assets and re-syncs it into the
 * installed toolchain when the app version changes.
 *
 * The toolchain (rustc/cargo) is kept across app updates, but the SDK crates are the
 * *compile-time* code baked into every user program (the graphics loop, panic catching,
 * heartbeat/outcome reporting). Syncing them from assets lets a v0.2.5 update fix crash
 * handling without a ~470 MB toolchain re-download. The rewrite is source-identical per
 * build, so cargo only recompiles the user crate (wgpu deps stay cached).
 */
object SdkAssets {
    private const val ASSET_ROOT = "sdk"

    @Synchronized
    fun sync(context: Context, toolchain: ToolchainManager.Installed) {
        val sdkDir = File(toolchain.prefix, "sdk")
        val marker = File(sdkDir, ".rusty-sdk-version")
        val want = BuildConfig.VERSION_NAME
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