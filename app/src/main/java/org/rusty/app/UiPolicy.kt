package org.rusty.app

/** Small release/debug visibility and user-facing message policy helpers. */
object UiPolicy {
    /** Developer tools are available in debug builds only. */
    fun developerToolsEnabled(debugBuild: Boolean): Boolean = debugBuild

    const val TOOLCHAIN_MISSING_MESSAGE =
        "Toolchain not installed. Open Settings to download the toolchain, then run again."

    enum class ErrorAction { OPEN_SETTINGS, OPEN_FIRST_ERROR, OPEN_TERMINAL }

    data class ErrorGuide(
        val sentence: String,
        val actionLabel: String,
        val action: ErrorAction,
    )

    fun errorGuide(
        status: String,
        hasDiagnostics: Boolean,
        hasJumpableDiagnostic: Boolean,
    ): ErrorGuide? {
        if (status.startsWith("Toolchain not installed")) {
            return ErrorGuide(
                sentence = "Toolchain not installed. Open Settings to download the toolchain, then run again.",
                actionLabel = "Open Settings",
                action = ErrorAction.OPEN_SETTINGS,
            )
        }
        if (status.startsWith("Compile failed") ||
            status.startsWith("No library produced") ||
            (status.startsWith("Error") && hasDiagnostics)
        ) {
            return if (hasJumpableDiagnostic) {
                ErrorGuide(
                    sentence = "Build failed. Jump to the first error, fix it, then save and tap Run again.",
                    actionLabel = "Go to error",
                    action = ErrorAction.OPEN_FIRST_ERROR,
                )
            } else {
                ErrorGuide(
                    sentence = "Build failed. Open the terminal to read the error, fix it, then save and tap Run again.",
                    actionLabel = "Open terminal",
                    action = ErrorAction.OPEN_TERMINAL,
                )
            }
        }
        val crashed = status.contains("panicked", ignoreCase = true) ||
            status.contains("crashed", ignoreCase = true) ||
            status.startsWith("Program panicked") ||
            status.startsWith("Error") ||
            status.startsWith("Failed") ||
            (status.startsWith("Exited with code") && !status.startsWith("Exited with code 0"))
        if (crashed) {
            return ErrorGuide(
                sentence = "Program crashed. Open the terminal to see the reason, then fix the code and run again.",
                actionLabel = "Open terminal",
                action = ErrorAction.OPEN_TERMINAL,
            )
        }
        return null
    }
}
