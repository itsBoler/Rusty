package org.rusty.app.exec

import java.io.InputStream
import java.io.OutputStream

/** A launched OS process, abstracted so [ExecutionController] is unit-testable. */
interface LaunchedProcess {
    val stdout: InputStream
    val stderr: InputStream

    /** The process's standard input; write to feed the program. */
    val stdin: OutputStream

    /** Blocks until exit and returns the exit code. */
    fun waitFor(): Int

    /** Requests termination (SIGTERM). */
    fun destroy()

    /** Forces termination (SIGKILL). */
    fun destroyForcibly()
}

/** Starts a process. The production implementation uses [ProcessBuilder]. */
fun interface ProcessLauncher {
    fun launch(command: List<String>): LaunchedProcess
}

/** Launches real OS processes. */
object SystemProcessLauncher : ProcessLauncher {
    override fun launch(command: List<String>): LaunchedProcess {
        // Merge stderr into stdout so the program's output is shown in true write order
        // (separate pipes race and can put a panic before earlier stdout lines).
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        return object : LaunchedProcess {
            override val stdout: InputStream get() = process.inputStream
            override val stderr: InputStream get() = process.errorStream
            override val stdin: OutputStream get() = process.outputStream
            override fun waitFor(): Int = process.waitFor()
            override fun destroy() = process.destroy()
            override fun destroyForcibly() {
                process.destroyForcibly()
            }
        }
    }
}
