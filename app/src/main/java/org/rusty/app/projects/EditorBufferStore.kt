package org.rusty.app.projects

/**
 * App-scoped in-memory editor session state for M2b.1.
 *
 * MainActivity can be destroyed/recreated while the user switches to the Acode terminal
 * (the foreground MCP service keeps the process alive). Keeping the current buffer,
 * notice and Restore-my-version snapshot here means those local UI states survive that
 * recreation; they are still never written to disk and never exposed to MCP. Cleared on
 * Back/navigation, Save/restore completion, or when the disk version changes.
 */
object EditorBufferStore {
    data class State(
        val project: String,
        val path: String,
        val editorText: String,
        val savedText: String,
        val notice: String,
        val fileMissing: Boolean,
        val snapshotText: String?,
        val snapshotDiskText: String?,
        val snapshotPath: String?,
    )

    @Volatile
    private var state: State? = null

    @Synchronized
    fun save(value: State) {
        state = value
    }

    @Synchronized
    fun get(project: String): State? {
        val current = state ?: return null
        if (current.project != project) return null
        return current
    }

    @Synchronized
    fun clear() {
        state = null
    }
}
