package org.rusty.app.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TextStyle
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.WrapperBin

/**
 * One real PTY shell session per project (Termux terminal-emulator + native libtermux.so).
 * cwd is the project directory; cargo and the Rusty wrapper tools are on PATH/env while
 * target/, cargo caches and the toolchain remain app-private.
 */
class RustyTerminalSession private constructor(
    private val context: Context,
    val projectName: String,
    val projectDir: File,
    toolchain: ToolchainManager.Installed?,
    private val standard: Boolean,
) : TerminalSessionClient, TerminalViewClient {
    private val viewRef = AtomicReference<TerminalView?>(null)
    private val ctrlDown = AtomicBoolean(false)

    val running = MutableStateFlow(true)
    val exitCode = MutableStateFlow<Int?>(null)
    val title = MutableStateFlow<String?>(null)
    var onFocusChanged: ((Boolean) -> Unit)? = null
    var onCtrlChanged: ((Boolean) -> Unit)? = null
    /** Return true if a tapped terminal line was handled (e.g. file:line error jump). */
    var onLineTap: ((String) -> Boolean)? = null
    /** Optional input hook (used to route stdin/Ctrl+C to a Run program). */
    var inputInterceptor: ((codePoint: Int, ctrlDown: Boolean) -> Boolean)? = null

    val session: TerminalSession = TerminalSession(
        SHELL,
        projectDir.absolutePath,
        arrayOf("sh", "-i"),
        buildEnv(context, projectName, projectDir, standard, toolchain),
        TRANSCRIPT_ROWS,
        this,
    )

    val viewClient: TerminalViewClient get() = this

    private val pendingOutput = StringBuilder()
    private var appendEndedWithCr = false

    fun attach(view: TerminalView) {
        viewRef.set(view)
        view.setTerminalViewClient(this)
        view.setBackgroundColor(BACKGROUND)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.setTextSize((13f * view.resources.displayMetrics.scaledDensity).toInt().coerceAtLeast(18))
        view.setOnFocusChangeListener { _, hasFocus -> onFocusChanged?.invoke(hasFocus) }
        view.attachSession(session)
        applyPalette(view.mEmulator)
        view.requestLayout()
    }

    /** Start the shell without a view (used by headless PTY tests). Call on main thread. */
    fun startHeadless(columns: Int = 80, rows: Int = 24) {
        if (session.emulator != null) return
        val density = context.resources.displayMetrics.scaledDensity
        val cellW = (8f * density).toInt().coerceAtLeast(8)
        val cellH = (17f * density).toInt().coerceAtLeast(16)
        session.initializeEmulator(columns, rows, cellW, cellH)
        applyPalette(session.emulator)
    }

    fun detach(view: TerminalView) {
        viewRef.compareAndSet(view, null)
    }

    fun transcript(): String =
        session.emulator?.screen?.getTranscriptText()
            ?: synchronized(pendingOutput) { pendingOutput.toString() }

    fun write(text: String) {
        session.write(text.toByteArray(Charsets.UTF_8), 0, text.toByteArray(Charsets.UTF_8).size)
    }

    fun writeBytes(bytes: ByteArray) {
        session.write(bytes, 0, bytes.size)
    }

    fun sendCtrlC() = writeBytes(byteArrayOf(3))

    fun sendEscape() = writeBytes(byteArrayOf(27))

    fun sendTab() = writeBytes(byteArrayOf(9))

    fun sendArrow(code: Char) {
        write("\u001b[$code")
    }

    fun setCtrl(on: Boolean) {
        ctrlDown.set(on)
        onCtrlChanged?.invoke(on)
    }

    fun clearScreen() {
        appendEndedWithCr = false
        val emulator = session.emulator
        if (emulator == null) {
            synchronized(pendingOutput) { pendingOutput.setLength(0) }
            return
        }
        val bytes = "\u001b[2J\u001b[3J\u001b[H".toByteArray(Charsets.UTF_8)
        emulator.append(bytes, bytes.size)
        viewRef.get()?.onScreenUpdated()
    }

    /**
     * Append output to the terminal; buffered until the view initializes the PTY.
     * The terminal emulator does not translate bare `\n` into CRLF (a PTY does), so
     * normalize appended build/program output here to avoid drifting indentation.
     */
    @Synchronized
    fun appendOutput(text: String) {
        if (text.isEmpty()) return
        val (normalized, endedWithCr) = normalizeAppendedNewlines(text, appendEndedWithCr)
        appendEndedWithCr = endedWithCr
        val emulator = session.emulator
        if (emulator == null) {
            synchronized(pendingOutput) {
                pendingOutput.append(normalized)
                if (pendingOutput.length > 200_000) pendingOutput.delete(0, pendingOutput.length - 200_000)
            }
            return
        }
        val bytes = normalized.toByteArray(Charsets.UTF_8)
        emulator.append(bytes, bytes.size)
        viewRef.get()?.onScreenUpdated()
    }

    fun copyTranscript() {
        val selected = viewRef.get()?.selectedText
        val text = if (!selected.isNullOrEmpty()) selected else transcript()
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("terminal", text))
    }

    fun close() {
        if (session.emulator != null && session.isRunning && session.pid > 0) {
            runCatching { session.finishIfRunning() }
        }
    }

    private fun showKeyboard(view: TerminalView) {
        view.requestFocus()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }

    // --- TerminalSessionClient -------------------------------------------------------

    override fun onTextChanged(changedSession: TerminalSession) {
        viewRef.get()?.onScreenUpdated()
    }

    override fun onTitleChanged(changedSession: TerminalSession) {
        title.value = changedSession.title
    }

    override fun onSessionFinished(finishedSession: TerminalSession) {
        running.value = false
        exitCode.value = finishedSession.exitStatus
        viewRef.get()?.onScreenUpdated()
    }

    override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("terminal", text))
    }

    override fun onPasteTextFromClipboard(session: TerminalSession) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: return
        write(text)
    }

    override fun onBell(session: TerminalSession) = Unit

    override fun onColorsChanged(session: TerminalSession) {
        applyPalette(session.emulator)
        viewRef.get()?.invalidate()
    }

    override fun onTerminalCursorStateChange(state: Boolean) = Unit

    override fun getTerminalCursorStyle(): Int? = null

    // --- TerminalViewClient ----------------------------------------------------------

    override fun onScale(scale: Float): Float = scale

    override fun onSingleTapUp(e: MotionEvent) {
        val line = tappedLine(e)
        if (line != null && onLineTap?.invoke(line) == true) return
        viewRef.get()?.let { showKeyboard(it) }
    }

    fun tappedLine(event: MotionEvent): String? {
        val view = viewRef.get() ?: return null
        val emulator = session.emulator ?: return null
        val row = view.getColumnAndRow(event, true).getOrNull(1) ?: return null
        val screen = emulator.screen ?: return null
        return runCatching { screen.getSelectedText(0, row, 9999, row, false) }.getOrNull()
    }

    override fun shouldBackButtonBeMappedToEscape(): Boolean = false

    override fun shouldEnforceCharBasedInput(): Boolean = true

    override fun shouldUseCtrlSpaceWorkaround(): Boolean = false

    override fun isTerminalViewSelected(): Boolean = true

    override fun copyModeChanged(copyMode: Boolean) = Unit

    override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean = false

    override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean = false

    override fun onLongPress(event: MotionEvent): Boolean = false

    override fun readControlKey(): Boolean = ctrlDown.get()

    override fun readAltKey(): Boolean = false

    override fun readShiftKey(): Boolean = false

    override fun readFnKey(): Boolean = false

    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean {
        if (ctrlDown && this.ctrlDown.getAndSet(false)) {
            onCtrlChanged?.invoke(false)
        }
        return inputInterceptor?.invoke(codePoint, ctrlDown) ?: false
    }

    override fun onEmulatorSet() {
        val view = viewRef.get()
        val emulator = view?.mEmulator ?: session.emulator
        applyPalette(emulator)
        if (emulator != null) {
            val pending = synchronized(pendingOutput) {
                val text = pendingOutput.toString()
                pendingOutput.setLength(0)
                text
            }
            if (pending.isNotEmpty()) {
                val bytes = pending.toByteArray(Charsets.UTF_8)
                emulator.append(bytes, bytes.size)
            }
        }
        view?.onScreenUpdated()
    }

    // --- Logging callbacks (quiet in release) ----------------------------------------

    override fun logError(tag: String, message: String) {
        if (org.rusty.app.BuildConfig.DEBUG) Log.e(tag, message)
    }

    override fun logWarn(tag: String, message: String) {
        if (org.rusty.app.BuildConfig.DEBUG) Log.w(tag, message)
    }

    override fun logInfo(tag: String, message: String) {
        if (org.rusty.app.BuildConfig.DEBUG) Log.i(tag, message)
    }

    override fun logDebug(tag: String, message: String) = Unit

    override fun logVerbose(tag: String, message: String) = Unit

    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
        if (org.rusty.app.BuildConfig.DEBUG) Log.e(tag, message, e)
    }

    override fun logStackTrace(tag: String, e: Exception) {
        if (org.rusty.app.BuildConfig.DEBUG) Log.e(tag, "terminal error", e)
    }

    private fun applyPalette(emulator: TerminalEmulator?) {
        val c = emulator?.mColors?.mCurrentColors ?: return
        val ansi = intArrayOf(
            Color.rgb(11, 13, 16), Color.rgb(255, 122, 122), Color.rgb(139, 196, 154),
            Color.rgb(227, 181, 106), Color.rgb(127, 168, 232), Color.rgb(199, 146, 234),
            Color.rgb(127, 200, 178), Color.rgb(230, 232, 236),
            Color.rgb(90, 98, 110), Color.rgb(255, 160, 160), Color.rgb(168, 220, 180),
            Color.rgb(245, 205, 140), Color.rgb(160, 190, 245), Color.rgb(220, 180, 245),
            Color.rgb(160, 220, 205), Color.rgb(245, 247, 250),
        )
        for (i in ansi.indices) if (i < c.size) c[i] = ansi[i]
        c[TextStyle.COLOR_INDEX_BACKGROUND] = BACKGROUND
        c[TextStyle.COLOR_INDEX_FOREGROUND] = FOREGROUND
        c[TextStyle.COLOR_INDEX_CURSOR] = CURSOR
    }

    companion object {
        /**
         * Normalize bare `\n` to CRLF for direct terminal-emulator appends while
         * preserving existing CRLF/lone CR bytes across chunk boundaries.
         */
        fun normalizeAppendedNewlines(
            text: String,
            previousEndedWithCr: Boolean,
        ): Pair<String, Boolean> {
            var previousWasCr = previousEndedWithCr
            val out = StringBuilder(text.length + 16)
            for (ch in text) {
                if (ch == '\n') {
                    if (!previousWasCr) out.append('\r')
                    out.append('\n')
                    previousWasCr = false
                } else {
                    out.append(ch)
                    previousWasCr = ch == '\r'
                }
            }
            val endsWithCr = text.isNotEmpty() && text.last() == '\r'
            return out.toString() to endsWithCr
        }

        private const val SHELL = "/system/bin/sh"
        private const val TRANSCRIPT_ROWS = 2000
        private const val BACKGROUND = 0xFF0B0D10.toInt()
        private const val FOREGROUND = 0xFFE6E8EC.toInt()
        private const val CURSOR = 0xFFE58A5E.toInt()

        fun create(
            context: Context,
            project: ProjectManager.Project,
            toolchain: ToolchainManager.Installed?,
        ): RustyTerminalSession = RustyTerminalSession(
            context.applicationContext,
            project.name,
            project.dir,
            toolchain,
            project.kind == ProjectManager.Kind.Standard,
        )

        private fun buildEnv(
            context: Context,
            projectName: String,
            projectDir: File,
            standard: Boolean,
            toolchain: ToolchainManager.Installed?,
        ): Array<String> {
            val prefix = toolchain?.prefix?.absolutePath
            val wrapperDir = runCatching { WrapperBin.ensure(context).absolutePath }.getOrNull()
            val path = buildList {
                if (prefix != null) add("$prefix/bin")
                if (wrapperDir != null) add(wrapperDir)
                add("/system/bin")
                add("/system/xbin")
                add("/vendor/bin")
                add("/product/bin")
            }.joinToString(":")
            val home = File(context.filesDir, "home").apply { mkdirs() }
            val shellEnv = File(context.filesDir, "rusty/shell-env").apply {
                parentFile?.mkdirs()
                runCatching { writeText("PS1='$projectName $ '\n") }
            }
            val env = linkedMapOf(
                "PATH" to path,
                "HOME" to home.absolutePath,
                "SHELL" to SHELL,
                "TERM" to "xterm-256color",
                "COLORTERM" to "truecolor",
                "LANG" to "C.UTF-8",
                "TMPDIR" to context.cacheDir.absolutePath,
                "PS1" to "$projectName $ ",
                "ENV" to shellEnv.absolutePath,
            )
            // Keep the Android runtime variables tools may rely on.
            for (key in listOf(
                "ANDROID_ROOT", "ANDROID_DATA", "ANDROID_ART_ROOT", "ANDROID_I18N_ROOT",
                "ANDROID_TZDATA_ROOT", "BOOTCLASSPATH", "STANDALONE_SYSTEMSERVER_JARS",
                "SYSTEMSERVERCLASSPATH",
            )) {
                System.getenv(key)?.let { env[key] = it }
            }
            if (toolchain != null && prefix != null) {
                val targetDir = ProjectBuilder.targetDirFor(
                    context.filesDir, projectName, projectDir, standard,
                ).absolutePath
                val cargoHome = File(context.filesDir, "rusty/cargo").absolutePath
                env["RUSTY_TOOLCHAIN_PREFIX"] = prefix
                env["LD_LIBRARY_PATH"] = "$prefix/lib"
                env["CARGO_HOME"] = cargoHome
                env["CARGO_TARGET_DIR"] = targetDir
                env["RUSTY_CLANG_TARGET"] = "${toolchain.triple}31"
                env["RUSTY_TARGET_TRIPLE"] = toolchain.triple
                env["RUSTY_NDK_SYSROOT"] = toolchain.ndkSysroot.absolutePath
                if (wrapperDir != null) {
                    env["RUSTC"] = "$wrapperDir/librusty_rustc.so"
                    env["RUSTY_LLD_PATH"] = "$wrapperDir/librusty_lld.so"
                    env["CARGO_TARGET_${toolchain.triple.uppercase().replace('-', '_')}_LINKER"] =
                        "$wrapperDir/librusty_linker.so"
                }
                val clangRes = File(toolchain.prefix, "lib/clang")
                    .listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }
                if (clangRes != null) env["RUSTY_CLANG_RESOURCE_DIR"] = clangRes.absolutePath
                val ca = File(toolchain.prefix, "etc/tls/cert.pem")
                if (ca.isFile) {
                    env["SSL_CERT_FILE"] = ca.absolutePath
                    env["CARGO_HTTP_CAINFO"] = ca.absolutePath
                    env["GIT_SSL_CAINFO"] = ca.absolutePath
                }
            }
            return env.entries.map { "${it.key}=${it.value}" }.toTypedArray()
        }
    }
}
