package org.rusty.app

/** Small release/debug visibility and user-facing message policy helpers. */
object UiPolicy {
    /** Developer tools are available in debug builds only. */
    fun developerToolsEnabled(debugBuild: Boolean): Boolean = debugBuild

    const val TOOLCHAIN_MISSING_MESSAGE =
        "Toolchain not installed (go back to Projects and tap Download toolchain)"
}
