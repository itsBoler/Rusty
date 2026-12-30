package org.rusty.app.projects

/**
 * Pure decision logic for auto-saving the editor before leaving, switching tabs or
 * stopping. Clean buffers are not rewritten; a missing file is never overwritten; a
 * write failure returns an error so the caller can stay in the editor.
 */
object EditorAutosave {
    data class Result(val ok: Boolean, val wrote: Boolean, val error: String?)

    fun saveIfDirty(
        editorText: String,
        savedText: String,
        fileMissing: Boolean,
        write: () -> Unit,
    ): Result {
        if (editorText == savedText) return Result(ok = true, wrote = false, error = null)
        if (fileMissing) return Result(ok = false, wrote = false, error = "file removed from disk")
        return try {
            write()
            Result(ok = true, wrote = true, error = null)
        } catch (t: Throwable) {
            Result(ok = false, wrote = false, error = t.message?.takeIf { it.isNotBlank() } ?: "write failed")
        }
    }
}
