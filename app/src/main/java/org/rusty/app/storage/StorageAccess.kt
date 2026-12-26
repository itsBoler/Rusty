package org.rusty.app.storage

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.io.File

/**
 * Shared project storage lives at `/storage/emulated/0/Rusty/project/<name>`.
 * target/, caches and the toolchain stay app-private. On Android 11+ this asks for
 * "all files" access because the app deliberately targets API 28 for on-device exec;
 * older devices use the legacy WRITE_EXTERNAL_STORAGE runtime permission.
 */
object StorageAccess {
    fun externalRoot(): File = File(Environment.getExternalStorageDirectory(), "Rusty/project")

    fun hasPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (Environment.isExternalStorageManager()) return true
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
        return granted
    }

    fun canWrite(root: File): Boolean = runCatching {
        if (!root.exists() && !root.mkdirs()) return false
        if (!root.isDirectory) return false
        val probe = File(root, ".rusty-write-probe")
        probe.writeText("ok")
        val ok = probe.readText() == "ok"
        probe.delete()
        ok
    }.getOrDefault(false)

    /** Launch the appropriate permission UI. Returns null if no UI is needed/available. */
    fun permissionIntent(context: Context): Intent? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            return Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            )
        }
        return null
    }

    fun needsLegacyPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R && !hasPermission(context)

    fun permissionLabel(context: Context): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "Allow all files access" else "Allow storage"
}
