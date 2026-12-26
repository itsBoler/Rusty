package org.rusty.app

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.rusty.app.projects.ProjectManager
import org.rusty.app.terminal.RustyTerminalSession

/** Real PTY shell via Termux terminal-emulator: cwd, cargo on PATH, stdin, Ctrl+C. */
@RunWith(AndroidJUnit4::class)
class TerminalShellTest {
    private lateinit var context: Context
    private lateinit var domain: RustyDomain
    private lateinit var manager: ProjectManager
    private val created = mutableListOf<String>()

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        domain = (context.applicationContext as RustyApp).domain
        manager = domain.projects
    }

    @After
    fun tearDown() {
        for (name in created.reversed()) {
            domain.terminalSessions.close(name)
            manager.list().firstOrNull { it.name == name }?.let { runCatching { manager.delete(it) } }
            domain.workspace.clear(name)
        }
    }

    private fun waitFor(message: String, timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50)
        }
        throw AssertionError(message)
    }

    @Test
    fun ptyShellRunsInProjectWithCargoStdinAndCtrlC() {
        val toolchain = TestToolchain.ensure(context)
        assumeTrue("toolchain not installed and no URL provided", toolchain != null)
        val name = "pty_shell_${System.currentTimeMillis()}"
        val project = manager.create(name, ProjectManager.Template.TerminalHello)
        created += project.name
        lateinit var session: RustyTerminalSession
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            session = domain.terminalSessions.getOrCreate(project)
            session.startHeadless()
        }
        try {
            waitFor("shell did not start") { session.transcript().isNotEmpty() }

            session.write("pwd; printf '%s\\n' \"PWD\"\"_DONE\"\n")
            waitFor("pwd did not finish; transcript=${session.transcript().takeLast(400)}") {
                session.transcript().contains("PWD_DONE")
            }
            val pwdTranscript = session.transcript()
            assertTrue(
                "shell cwd must be the project dir ${project.dir.absolutePath}: $pwdTranscript",
                pwdTranscript.contains(project.dir.absolutePath) ||
                    pwdTranscript.contains(project.dir.canonicalPath),
            )

            session.write("command -v cargo; printf '%s\\n' \"CARGO\"\"_DONE\"\n")
            waitFor("cargo lookup did not finish") { session.transcript().contains("CARGO_DONE") }
            val cargoTranscript = session.transcript()
            assertTrue(
                "cargo must be on PATH in the PTY shell: $cargoTranscript",
                cargoTranscript.contains("/bin/cargo"),
            )

            // Interactive stdin reaches the foreground command in the PTY.
            session.write("read x; printf '%s\\n' \"GOT:\"\"\$x\"\n")
            Thread.sleep(300)
            session.write("hello-pty\n")
            waitFor("stdin was not delivered; transcript=${session.transcript().takeLast(400)}") {
                session.transcript().contains("GOT:hello-pty")
            }

            // Ctrl+C interrupts a long-running foreground command and returns to the prompt.
            session.write("sleep 30; printf '%s\\n' \"NEV\"\"ER_PRINTED\"\n")
            Thread.sleep(400)
            session.sendCtrlC()
            Thread.sleep(400)
            session.write("printf '%s\\n' \"AFTER\"\"_CTRL_C\"\n")
            waitFor("Ctrl+C did not return to prompt; transcript=${session.transcript().takeLast(500)}") {
                session.transcript().contains("AFTER_CTRL_C")
            }
            assertFalse(
                "command after sleep must not run after Ctrl+C",
                session.transcript().contains("NEVER_PRINTED"),
            )
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { session.close() }
        }
    }
}
