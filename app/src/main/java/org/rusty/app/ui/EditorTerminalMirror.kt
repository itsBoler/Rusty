package org.rusty.app.ui

/**
 * Pure formatting/state logic for mirroring a Run into the terminal transcript.
 * Kept Android-free so the exact mirrored command, output and final status can be
 * unit-tested without Compose.
 */
object EditorTerminalMirror {
    data class Step(
        val append: String,
        val lastOutputLen: Int,
        val lastStatus: String,
    )

    /** The echoed command line for the Run button's build. */
    fun commandLine(projectName: String, triple: String, libOnly: Boolean): String {
        val lib = if (libOnly) " --lib" else ""
        return "\r\n\u001b[32m$projectName $\u001b[0m cargo build$lib --target $triple\r\n"
    }

    /** Statuses that end a Run and should appear as a bracketed line plus a fresh prompt. */
    fun isFinalStatus(status: String): Boolean =
        status.startsWith("Built ") || status.startsWith("Finished") ||
            status.startsWith("Exited") || status.startsWith("Compile failed") ||
            status.startsWith("Error") || status.startsWith("Failed") ||
            status.contains("panicked") || status.contains("crashed") ||
            status.startsWith("stopped") ||
            status.startsWith("Toolchain not installed") || status.startsWith("Project busy") ||
            status.startsWith("No library") || status.startsWith("Program panicked")

    fun finalStatusBanner(status: String, projectName: String): String =
        "\r\n[$status]\r\n\u001b[32m$projectName $\u001b[0m "

    /**
     * Compute what to append to the terminal for the current [status]/[output] snapshot,
     * threading [lastOutputLen]/[lastStatus] from the previous snapshot.
     */
    fun step(
        projectName: String,
        triple: String,
        libOnly: Boolean,
        status: String,
        output: String,
        lastStatus: String,
        lastOutputLen: Int,
        runObserved: Boolean,
    ): Step {
        if (!runObserved) return Step("", lastOutputLen, lastStatus)
        val append = StringBuilder()
        var outputLen = lastOutputLen
        if (status == "Compiling" && !lastStatus.startsWith("Compiling")) {
            append.append(commandLine(projectName, triple, libOnly))
            outputLen = 0
        }
        if (output.length < outputLen) outputLen = 0
        if (output.length > outputLen) {
            append.append(output.substring(outputLen))
            outputLen = output.length
        }
        var newStatus = lastStatus
        if (status != lastStatus) {
            if (isFinalStatus(status)) append.append(finalStatusBanner(status, projectName))
            newStatus = status
        }
        return Step(append.toString(), outputLen, newStatus)
    }
}
