package org.rusty.app.exec

/**
 * Lifecycle of a single program run, as observed by the UI.
 *
 * [isSuccess] is true only for a completed run that exited with code 0.
 */
sealed interface ExecutionState {
    val isSuccess: Boolean
        get() = this is Finished && exitCode == 0

    /** Nothing has run yet. */
    data object Idle : ExecutionState

    /** A program is currently executing. */
    data object Running : ExecutionState

    /** The program finished. [exitCode] is null if the process died abnormally. */
    data class Finished(val exitCode: Int?) : ExecutionState

    /** The run could not start (for example, the runtime library is missing). */
    data class Failed(val message: String) : ExecutionState
}
