package org.rusty.app.projects

/**
 * App-scoped in-memory editor session state. MainActivity can be destroyed/recreated while
 * the user switches apps; keeping the current buffer per project, notice and Restore-my-version
 * snapshot here means unsaved edits survive leaving/reopening the editor and Activity recreation
 * without writing anything to disk. Cleared explicitly by [clear] (or per project).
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

    private val states = HashMap<String, State>()

    @Synchronized
    fun save(value: State) {
        states[value.project] = value
    }

    @Synchronized
    fun get(project: String): State? = states[project]

    @Synchronized
    fun clear(project: String) {
        states.remove(project)
    }

    @Synchronized
    fun clear() {
        states.clear()
    }
}
