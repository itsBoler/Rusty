package org.rusty.app.projects

/**
 * Pure disk-vs-editor reconciliation for the M2b polling watcher.
 *
 * Rules (approved design):
 * - clean buffer + disk changed -> reload silently with a subtle notice;
 * - dirty buffer + disk changed -> AI wins: replace buffer, keep the discarded text as a
 *   local snapshot for "Restore my version" while the disk version stays current;
 * - file removed from disk -> keep editor open, show notice, disable Save;
 * - a later disk change clears/replaces the snapshot and AI wins again.
 */
object EditorSync {
    const val NOTICE_RELOADED = "reloaded from disk"
    const val NOTICE_DISCARDED =
        "reloaded from disk — unsaved edits discarded (file changed by AI/another app)"
    const val NOTICE_REMOVED = "file removed from disk — Save disabled; choose another file"

    data class DiskResult(
        val editorText: String,
        val savedText: String,
        val notice: String,
        val snapshotText: String?,
        val snapshotDiskText: String?,
        val fileMissing: Boolean,
    )

    fun isDirty(editorText: String, savedText: String): Boolean = editorText != savedText

    /**
     * Compare the current editor/saved state with [diskText] (null when the file is
     * missing). Returns null when nothing changed.
     */
    fun observeDisk(
        diskText: String?,
        editorText: String,
        savedText: String,
        fileMissing: Boolean,
        snapshotText: String?,
        snapshotDiskText: String?,
    ): DiskResult? {
        if (diskText == null) {
            if (fileMissing) return null
            // The snapshot is only valid while the replaced disk version is still present.
            return DiskResult(
                editorText = editorText,
                savedText = savedText,
                notice = NOTICE_REMOVED,
                snapshotText = null,
                snapshotDiskText = null,
                fileMissing = true,
            )
        }
        if (!fileMissing && diskText == savedText) return null
        val dirty = editorText != savedText
        val sameAsDisk = editorText == diskText
        return if (dirty && !sameAsDisk) {
            DiskResult(
                editorText = diskText,
                savedText = diskText,
                notice = NOTICE_DISCARDED,
                snapshotText = editorText,
                snapshotDiskText = diskText,
                fileMissing = false,
            )
        } else {
            DiskResult(
                editorText = diskText,
                savedText = diskText,
                notice = NOTICE_RELOADED,
                snapshotText = null,
                snapshotDiskText = null,
                fileMissing = false,
            )
        }
    }

    /** The restore button is valid only while the replaced disk version is still current. */
    fun canRestore(
        snapshotText: String?,
        snapshotDiskText: String?,
        savedText: String,
        fileMissing: Boolean,
    ): Boolean = snapshotText != null && !fileMissing && snapshotDiskText == savedText

    fun clampSelection(start: Int, end: Int, length: Int): Pair<Int, Int> {
        val a = start.coerceIn(0, length)
        val b = end.coerceIn(0, length)
        return if (a <= b) a to b else b to a
    }
}
