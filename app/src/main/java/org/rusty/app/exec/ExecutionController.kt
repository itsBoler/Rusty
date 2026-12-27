package org.rusty.app.exec

import android.content.Context
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Runs a compiled Rusty program in a separate process and streams its output.
 *
 * The runtime host ([librusty_runtime.so]) is executed from `nativeLibraryDir`,
 * which is the only location Android lets the app execute a native binary from.
 * The host `dlopen`s the compiled program and inherits stdio, so the streams here
 * are the program's real stdout and stderr.
 *
 * stdout and stderr are drained on separate coroutines so a program that fills one
 * pipe cannot deadlock the other.
 */
class ExecutionController(
    private val runtimeLib: File,
    private val sampleLib: File,
    private val launcher: ProcessLauncher = SystemProcessLauncher,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val onOutput: ((String) -> Unit)? = null,
    private val projectDir: File? = null,
) {
    private val _state = MutableStateFlow<ExecutionState>(ExecutionState.Idle)
    val state: StateFlow<ExecutionState> = _state.asStateFlow()

    private val _output = MutableStateFlow("")
    val output: StateFlow<String> = _output.asStateFlow()

    private val outputMutex = Mutex()
    // Accumulated output is capped (a flooding program must not exhaust memory) and
    // published at most every PUBLISH_INTERVAL_MS (a per-chunk StateFlow update would
    // recompose the UI thousands of times a second).
    private val buffer = StringBuilder()
    private var lastPublishMs = 0L

    @Volatile
    private var process: LaunchedProcess? = null

    /** Runs the bundled sample program through the host. */
    fun runSample() = run(sampleLib)

    /** Run `rusty_runtime run --lib <lib>`. */
    fun run(lib: File) {
        if (_state.value == ExecutionState.Running) return

        val missing = listOf(runtimeLib, lib).firstOrNull { !it.exists() }
        if (missing != null) {
            _state.value = ExecutionState.Failed(
                "Required file not found: ${missing.path}. Reinstall the app.",
            )
            return
        }

        _output.value = ""
        buffer.setLength(0)
        lastPublishMs = 0L
        val env = projectDir?.let { mapOf("RUSTY_PROJECT_DIR" to it.absolutePath) } ?: emptyMap()
        val launched = launcher.launch(
            listOf(runtimeLib.absolutePath, "run", "--lib", lib.absolutePath),
            env,
        )
        process = launched
        _state.value = ExecutionState.Running

        scope.launch {
            val drainStdout = launch { append(launched.stdout) }
            val drainStderr = launch { append(launched.stderr) }
            val exitCode = runCatching { launched.waitFor() }.getOrNull()
            drainStdout.join()
            drainStderr.join()
            publish(force = true)
            process = null
            _state.value = ExecutionState.Finished(exitCode)
        }
    }

    /** Terminate the running program, forcibly after a grace period. */
    fun stop() {
        val launched = process ?: return
        launched.destroy()
        scope.launch {
            delay(FORCE_KILL_MILLIS)
            if (process === launched) {
                launched.destroyForcibly()
            }
        }
    }

    /**
     * Send [line] to the running program's stdin, framed with a trailing newline.
     * A safe no-op when nothing is running (or the pipe is already closed).
     */
    fun sendInput(line: String) {
        val launched = process ?: return
        runCatching {
            launched.stdin.write((line + "\n").toByteArray(Charsets.UTF_8))
            launched.stdin.flush()
        }
    }

    private suspend fun append(stream: InputStream) {
        val chunk = ByteArray(BUFFER_SIZE)
        try {
            while (true) {
                val read = stream.read(chunk)
                if (read < 0) break
                if (read == 0) continue
                val text = String(chunk, 0, read, Charsets.UTF_8)
                outputMutex.withLock {
                    buffer.append(text)
                    if (buffer.length > MAX_OUTPUT_CHARS) {
                        buffer.delete(0, buffer.length - MAX_OUTPUT_CHARS)
                    }
                    runCatching { onOutput?.invoke(text) }
                }
                publish(force = false)
            }
        } catch (error: Exception) {
            // The pipe closes when the process ends (for example on Stop). That is
            // expected, not a failure: stop draining instead of crashing the app.
        }
    }

    /** Publish the capped buffer to [output], throttled unless [force]d. */
    private suspend fun publish(force: Boolean) {
        outputMutex.withLock {
            val now = System.nanoTime() / 1_000_000
            if (force || now - lastPublishMs >= PUBLISH_INTERVAL_MS) {
                _output.value = buffer.toString()
                lastPublishMs = now
            }
        }
    }

    companion object {
        const val FORCE_KILL_MILLIS = 2_000L
        private const val BUFFER_SIZE = 4096
        /** Upper bound on retained output; older text is dropped first. */
        const val MAX_OUTPUT_CHARS = 256_000
        private const val PUBLISH_INTERVAL_MS = 100L

        /** Build a controller using the app's extracted native libraries. */
        fun forContext(context: Context): ExecutionController {
            val nativeDir = File(context.applicationInfo.nativeLibraryDir)
            return ExecutionController(
                runtimeLib = File(nativeDir, "librusty_runtime.so"),
                sampleLib = File(nativeDir, "libhello.so"),
            )
        }
    }
}
