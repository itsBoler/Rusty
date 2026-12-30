package org.rusty.app.toolchain

import java.util.Locale

/** Plain-language setup copy shared by home and first-run setup UI. */
object SetupCopy {
    const val REQUIRED_FREE_BYTES = 2_500_000_000L
    const val DOWNLOAD_SIZE_LINE = "~470 MB download · ~1.5 GB installed"

    fun humanBytes(bytes: Long): String {
        if (bytes <= 0) return "0 MB"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024) String.format(Locale.US, "%.1f GB", mb / 1024.0)
        else String.format(Locale.US, "%.0f MB", mb)
    }

    fun freeSpaceLine(freeBytes: Long): String {
        val have = humanBytes(freeBytes)
        return if (freeBytes < REQUIRED_FREE_BYTES) {
            "Free space: $have — not enough. Free up about 2.5 GB, then retry."
        } else {
            "Free space: $have (needs about 2.5 GB)"
        }
    }

    fun toolchainFailure(message: String): String =
        "Download failed: $message Check your internet connection and free space, then tap Retry."

    fun warmUpFailure(): String =
        "Graphics preparation failed. Check internet and free space, then tap Retry."

    /** Warning shown before a toolchain download on a metered connection. */
    fun meteredNotice(metered: Boolean): String? =
        if (metered) "You are on a metered network; this download (~470 MB) may use mobile data." else null

    fun downloadProgress(bytes: Long, total: Long): String {
        val pct = if (total > 0) " ${(bytes * 100 / total).coerceIn(0, 100)}%" else ""
        return if (total > 0) {
            "Downloading$pct · ${humanBytes(bytes)} of ${humanBytes(total)} · resumes if interrupted"
        } else {
            "Downloading$pct · ${humanBytes(bytes)} · resumes if interrupted"
        }
    }
}
