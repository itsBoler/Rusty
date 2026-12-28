package org.rusty.app.projects

import android.content.Context
import android.content.Intent
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.rusty.app.GraphicsExit
import org.rusty.app.StandardGraphicsActivity
import org.rusty.app.StandardProcess

/**
 * Launches one standard `winit` program in the dedicated `:gfxna` NativeActivity process,
 * streams its captured stdout/stderr into [output], and reports a classified [outcome]
 * (normal exit, panic with location, native crash, or user stop/restart).
 */
class StandardRunSession(
    private val context: Context,
    private val project: ProjectManager.Project,
    private val program: File,
    private val buildOutput: String,
) {
    private val workDir = File(
        context.filesDir,
        "rusty/standard/${ProjectManager.sanitize(project.name)}",
    )
    val outputFile: File = File(workDir, "output.log")
    val resultFile: File = File(workDir, "result.txt")

    private val _output = MutableStateFlow(buildOutput)
    val output: StateFlow<String> = _output.asStateFlow()

    private val _outcome = MutableStateFlow<String?>(null)
    val outcome: StateFlow<String?> = _outcome.asStateFlow()

    @Volatile
    private var active = false

    @Volatile
    private var stopRequested = false

    @Volatile
    private var restartRequested = false

    var runMs: Long = 0
        private set

    private val text = StringBuilder()
    private var programOutputStarted = false
    private var outputOffset = 0L

    /** Stop the running program: kill the `:gfxna` process. */
    fun stop() {
        if (!active) return
        stopRequested = true
        StandardProcess.kill(context)
    }

    /** Restart the same compiled program: kill the old process and launch it again. */
    fun restart() {
        if (!active || stopRequested) return
        restartRequested = true
        StandardProcess.kill(context)
    }

    suspend fun run(): String {
        active = true
        stopRequested = false
        restartRequested = false
        _outcome.value = null
        text.clear()
        text.append(buildOutput)
        programOutputStarted = false
        _output.value = buildOutput
        val overallStart = System.currentTimeMillis()
        var finalOutcome = "Failed: standard run did not start"
        var restartCount = 0
        try {
            while (true) {
                if (!StandardProcess.killAndAwaitGone(context)) {
                    finalOutcome = "Failed: could not stop old :gfxna process"
                    break
                }
                resultFile.delete()
                outputFile.parentFile?.mkdirs()
                outputFile.delete()
                outputOffset = 0L
                if (restartCount > 0) appendProgramText("\n--- restart ---\n")
                val launchAt = System.currentTimeMillis()
                try {
                    launchActivity()
                } catch (t: Throwable) {
                    finalOutcome = "Failed: could not start standard activity (${t.message ?: "unknown error"})"
                    break
                }
                var seenAlive = false
                var relaunch = false
                while (true) {
                    readOutputInto()
                    if (stopRequested) {
                        StandardProcess.killAndAwaitGone(context)
                        finalOutcome = "stopped by user"
                        break
                    }
                    if (restartRequested) {
                        restartRequested = false
                        if (StandardProcess.killAndAwaitGone(context)) {
                            restartCount++
                            relaunch = true
                        } else {
                            finalOutcome = "Failed: could not stop :gfxna process for restart"
                        }
                        break
                    }
                    val result = readResult()
                    if (result != null) {
                        readOutputInto()
                        finalOutcome = classify(result, text.toString(), null)
                        break
                    }
                    val alive = StandardProcess.isAlive(context)
                    if (alive) {
                        seenAlive = true
                    } else {
                        // Normal exit writes the result file just before the Activity kills
                        // itself; re-read it after observing process death so that self-kill
                        // (SIGKILL) is not misreported as a crash.
                        val lateResult = readResult()
                        if (lateResult != null) {
                            readOutputInto()
                            finalOutcome = classify(lateResult, text.toString(), null)
                            break
                        }
                        val exitReason = StandardProcess.exitReason(context, launchAt)
                        if (exitReason != null) {
                            readOutputInto()
                            finalOutcome = classify(null, text.toString(), exitReason)
                            break
                        }
                        if (seenAlive) {
                            readOutputInto()
                            finalOutcome = classify(null, text.toString(), null)
                            break
                        }
                        if (System.currentTimeMillis() - launchAt > 15_000) {
                            finalOutcome = "Failed: standard activity did not start"
                            break
                        }
                    }
                    delay(100)
                }
                if (!relaunch) break
            }
        } finally {
            if (active && _outcome.value == null) {
                // A normal finish/panic writes the result in Activity.onDestroy and then kills
                // its own process; let that happen first so no stale kill broadcast can spawn
                // a new receiver process.
                if (!StandardProcess.awaitGone(context, 2_000)) {
                    runCatching { StandardProcess.killAndAwaitGone(context, 3_000) }
                }
            }
            runMs = System.currentTimeMillis() - overallStart
            active = false
            _outcome.value = finalOutcome
        }
        return finalOutcome
    }

    private suspend fun launchActivity() {
        val intent = Intent(context, StandardGraphicsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(StandardGraphicsActivity.EXTRA_PROGRAM, program.absolutePath)
            .putExtra(StandardGraphicsActivity.EXTRA_PROJECT_DIR, project.dir.absolutePath)
            .putExtra(StandardGraphicsActivity.EXTRA_OUTPUT_PATH, outputFile.absolutePath)
            .putExtra(StandardGraphicsActivity.EXTRA_RESULT_PATH, resultFile.absolutePath)
        withContext(Dispatchers.Main.immediate) {
            context.startActivity(intent)
        }
    }

    private fun readResult(): String? {
        if (!resultFile.isFile) return null
        val content = runCatching { resultFile.readText() }.getOrNull() ?: return null
        return content.trim().lines().lastOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun readOutputInto() {
        if (!outputFile.isFile) return
        val bytes = runCatching { outputFile.readBytes() }.getOrNull() ?: return
        if (bytes.size < outputOffset) outputOffset = 0L
        if (bytes.size <= outputOffset) return
        val start = outputOffset.toInt()
        outputOffset = bytes.size.toLong()
        appendProgramText(String(bytes, start, bytes.size - start, Charsets.UTF_8))
    }

    private fun appendProgramText(value: String) {
        if (value.isEmpty()) return
        if (!programOutputStarted && text.isNotEmpty()) text.append('\n')
        programOutputStarted = true
        text.append(value)
        if (text.length > MAX_OUTPUT_CHARS) {
            text.delete(0, text.length - MAX_OUTPUT_CHARS)
        }
        _output.value = text.toString()
    }

    private fun classify(result: String?, output: String, exitReason: String?): String {
        val panicLoc = PANIC_LOCATION.find(output)?.groupValues?.get(1)
        if (panicLoc != null) return "program panicked at $panicLoc"
        if (result != null) {
            val line = result.trim()
            if (line.startsWith("Failed") || line.startsWith("failed")) return line
            if (line.startsWith("program panicked")) return GraphicsExit.humanize(line)
            if (line.startsWith("program crashed")) return GraphicsExit.humanize(line)
            return "Finished"
        }
        if (exitReason != null) return GraphicsExit.humanize(exitReason)
        return "program crashed (process exited unexpectedly)"
    }

    companion object {
        private const val MAX_OUTPUT_CHARS = 256_000
        private val PANIC_LOCATION = Regex("panicked at ([^:\\n]+:\\d+:\\d+)")
    }
}
