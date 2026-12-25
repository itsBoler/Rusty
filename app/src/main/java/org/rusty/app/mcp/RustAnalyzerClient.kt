package org.rusty.app.mcp

import android.content.Context
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.json.JSONArray
import org.json.JSONObject
import org.rusty.app.compilation.BuildEnvironment
import org.rusty.app.compilation.CargoCommand
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainManager
import org.rusty.app.toolchain.WrapperBin

/**
 * M3b managed headless rust-analyzer sessions (LSP over stdio, JSON-RPC).
 *
 * Each project is analyzed in a shadow directory where Cargo.toml has its `[lib]` cdylib
 * wrapper removed, so `src/main.rs` is a normal binary crate root (local completion works)
 * while the real project files stay untouched. Sessions start lazily, are serialized,
 * bounded by deadlines/output caps and idle-stopped.
 */
class RustAnalyzerClient(
    private val context: Context,
    private val projects: ProjectManager,
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
) {
    private val sessions = HashMap<String, Session>()
    private val sessionsLock = Any()
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "rusty-ra-reaper").apply { isDaemon = true }
    }

    init {
        scheduler.scheduleWithFixedDelay({ reapIdle() }, 5_000, 5_000, TimeUnit.MILLISECONDS)
    }

    /** True when the installed toolchain ships rust-analyzer and rust-src. */
    fun isAvailable(toolchain: ToolchainManager.Installed): Boolean = toolchain.hasAnalyzer

    fun unavailableMessage(toolchain: ToolchainManager.Installed): String = buildString {
        append("rust-analyzer is not present in the installed Rust toolchain")
        if (!toolchain.rustAnalyzer.isFile) append(" (missing bin/rust-analyzer)")
        if (!toolchain.rustSrcLibrary.isDirectory) append(" (missing rust-src)")
        append(". Reinstall the Rust toolchain in Settings → Reinstall toolchain to add analyzer support.")
    }

    fun diagnostics(
        project: ProjectManager.Project,
        toolchain: ToolchainManager.Installed,
        paths: List<String>,
        timeoutMs: Long,
    ): JSONObject {
        val started = System.currentTimeMillis()
        val deadline = started + timeoutMs
        val result = withSession(project, toolchain, timeoutMs) { session ->
            val diagnostics = JSONArray()
            for (rel in paths) {
                val file = shadowFile(session, rel)
                val text = readProjectFile(project, rel)
                session.ensureDocument(file, text, deadline)
                session.waitInitialDiagnostics(file, deadline)
                val items = session.pullDiagnostics(file, deadline)
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    diagnostics.put(AnalyzerProtocol.diagnosticJson(item, rel))
                }
                remaining(deadline)
            }
            diagnostics
        }
        val counts = countSeverities(result)
        return JSONObject()
            .put("project", project.name)
            .put("diagnostics", result)
            .put("summary", counts)
            .put("elapsedMs", System.currentTimeMillis() - started)
    }

    fun complete(
        project: ProjectManager.Project,
        toolchain: ToolchainManager.Installed,
        path: String,
        line: Int,
        column: Int,
        limit: Int,
        timeoutMs: Long,
    ): JSONObject {
        val started = System.currentTimeMillis()
        val deadline = started + timeoutMs
        val (items, truncated) = withSession(project, toolchain, timeoutMs) { session ->
            val file = shadowFile(session, path)
            val text = readProjectFile(project, path)
            session.ensureDocument(file, text, deadline)
            session.waitInitialDiagnostics(file, deadline)
            val (lspLine, lspChar) = AnalyzerProtocol.lspPosition(line, column)
            val result = session.completion(
                file,
                lspLine,
                lspChar,
                deadline,
            )
            val raw = when (result) {
                is JSONArray -> result
                is JSONObject -> result.optJSONArray("items") ?: JSONArray()
                else -> JSONArray()
            }
            val out = JSONArray()
            val cap = limit.coerceIn(1, 100)
            for (i in 0 until minOf(raw.length(), cap)) {
                val item = raw.optJSONObject(i) ?: continue
                out.put(AnalyzerProtocol.completionItemJson(item))
            }
            out to (raw.length() > cap)
        }
        return JSONObject()
            .put("project", project.name)
            .put("path", path)
            .put("line", line)
            .put("column", column)
            .put("items", items)
            .put("truncated", truncated)
            .put("elapsedMs", System.currentTimeMillis() - started)
    }

    fun gotoDefinition(
        project: ProjectManager.Project,
        toolchain: ToolchainManager.Installed,
        path: String,
        line: Int,
        column: Int,
        timeoutMs: Long,
    ): JSONObject {
        val started = System.currentTimeMillis()
        val deadline = started + timeoutMs
        val definitions = withSession(project, toolchain, timeoutMs) { session ->
            val file = shadowFile(session, path)
            val text = readProjectFile(project, path)
            session.ensureDocument(file, text, deadline)
            session.waitInitialDiagnostics(file, deadline)
            val (lspLine, lspChar) = AnalyzerProtocol.lspPosition(line, column)
            val result = session.definition(file, lspLine, lspChar, deadline)
            AnalyzerProtocol.definitionsJson(result, session.shadowDir, toolchain.prefix)
        }
        return JSONObject()
            .put("project", project.name)
            .put("path", path)
            .put("line", line)
            .put("column", column)
            .put("definitions", definitions)
            .put("found", definitions.length() > 0)
            .put("elapsedMs", System.currentTimeMillis() - started)
    }

    /** Stop every analyzer process (service shutdown). */
    fun closeAll() {
        val toClose = synchronized(sessionsLock) {
            val list = sessions.values.toList()
            sessions.clear()
            list
        }
        toClose.forEach { runCatching { it.close() } }
        runCatching { scheduler.shutdownNow() }
    }

    /** Number of live sessions (tests/diagnostics). */
    internal fun activeSessionCount(): Int = synchronized(sessionsLock) {
        sessions.values.count { it.isAlive() }
    }

    private fun reapIdle() {
        val now = System.currentTimeMillis()
        val victims = ArrayList<Pair<String, Session>>()
        val snapshot = synchronized(sessionsLock) { sessions.entries.map { it.key to it.value } }
        for ((key, session) in snapshot) {
            if (session.tryCloseIfIdle(now, idleTimeoutMs)) {
                victims.add(key to session)
            }
        }
        if (victims.isNotEmpty()) {
            synchronized(sessionsLock) {
                for ((key, session) in victims) sessions.remove(key, session)
            }
        }
    }

    private fun readProjectFile(project: ProjectManager.Project, rel: String): String =
        projects.readFile(project, rel)

    private fun shadowFile(session: Session, rel: String): File = File(session.shadowDir, rel)

    private fun <T> withSession(
        project: ProjectManager.Project,
        toolchain: ToolchainManager.Installed,
        timeoutMs: Long,
        block: (Session) -> T,
    ): T {
        val key = project.dir.absolutePath
        val fresh = Session(context, project, toolchain, projects)
        val session = synchronized(sessionsLock) {
            sessions.getOrPut(key) { fresh }
        }
        if (session !== fresh) fresh.close()
        val result = try {
            session.locked(timeoutMs) { s ->
                s.syncShadow(project, projects)
                if (s.manifestChangedSinceStart) s.restart(timeoutMs)
                val value = block(s)
                s.touch()
                value
            }
        } catch (e: AnalyzerException) {
            if (e.code == "analyzer_timeout") {
                synchronized(sessionsLock) {
                    if (sessions[key] === session) sessions.remove(key)
                }
                runCatching { session.close() }
            }
            throw e
        } catch (t: Throwable) {
            throw AnalyzerException("analyzer_failed", t.message ?: t.javaClass.simpleName)
        }
        return result
    }

    private fun remaining(deadline: Long) {
        if (System.currentTimeMillis() >= deadline) {
            throw AnalyzerException("analyzer_timeout", "rust-analyzer request timed out")
        }
    }

    private fun countSeverities(diagnostics: JSONArray): JSONObject {
        var errors = 0
        var warnings = 0
        var total = 0
        for (i in 0 until diagnostics.length()) {
            val d = diagnostics.optJSONObject(i) ?: continue
            total++
            when (d.optString("severity")) {
                "error" -> errors++
                "warning" -> warnings++
            }
        }
        return JSONObject().put("errors", errors).put("warnings", warnings).put("total", total)
    }

    private class Session(
        private val context: Context,
        private val project: ProjectManager.Project,
        private val toolchain: ToolchainManager.Installed,
        private val projects: ProjectManager,
    ) {
        val shadowDir: File = File(context.filesDir, "rusty/analyzer/projects/${project.name}")
        private val lock = Any()
        private val writeLock = Any()
        private val stateLock = Object()

        @Volatile
        private var lastUsedMs = System.currentTimeMillis()

        @Volatile
        private var process: Process? = null
        @Volatile
        private var closed = false

        private var stdout: OutputStream? = null
        private var readerThread: Thread? = null
        private var stderrThread: Thread? = null
        private val pending = HashMap<Int, CompletableFuture<JSONObject>>()
        private var nextId = 1
        private val publishedGen = HashMap<String, Int>()
        private val published = HashMap<String, JSONObject>()
        private var workspaceReady = false
        private val openedVersion = HashMap<String, Int>()
        private val sentText = HashMap<String, String>()
        private val stderrBuffer = StringBuilder()
        private var shadowManifest: String? = null
        var manifestChangedSinceStart = false
            private set

        fun touch() {
            lastUsedMs = System.currentTimeMillis()
        }

        fun isAlive(): Boolean = process?.isAlive == true && !closed

        fun <T> locked(timeoutMs: Long, block: (Session) -> T): T {
            return synchronized(lock) {
                if (closed) throw AnalyzerException("analyzer_failed", "Analyzer session is closed")
                remainingLocal(System.currentTimeMillis() + timeoutMs)
                block(this)
            }
        }

        /** Sync the project into the shadow directory; sets [manifestChangedSinceStart]. */
        fun syncShadow(project: ProjectManager.Project, manager: ProjectManager) {
            val manifest = AnalyzerShadow.manifestForAnalyzer(
                manager.readFile(project, "Cargo.toml"),
            )
            val files = AnalyzerShadow.sourceFiles(manager.listFiles(project))
            shadowDir.mkdirs()
            val shadowToml = File(shadowDir, "Cargo.toml")
            val tomlChanged = !shadowToml.isFile || shadowToml.readText() != manifest
            if (tomlChanged) shadowToml.writeText(manifest)
            val manifestDiff = shadowManifest != null && shadowManifest != manifest
            if (process?.isAlive == true && (tomlChanged || manifestDiff)) manifestChangedSinceStart = true
            shadowManifest = manifest
            val srcDir = File(shadowDir, "src")
            val wanted = files.toSet()
            for (rel in files) {
                val target = File(shadowDir, rel)
                val text = manager.readFile(project, rel)
                target.parentFile?.mkdirs()
                if (!target.isFile || target.readText() != text) target.writeText(text)
            }
            if (srcDir.isDirectory) {
                val stale = srcDir.walkTopDown()
                    .filter { it.isFile && it.extension == "rs" }
                    .map { it.relativeTo(shadowDir).path.replace('\\', '/') }
                    .filter { it !in wanted }
                    .toList()
                for (rel in stale) runCatching { File(shadowDir, rel).delete() }
            }
            val lockSrc = File(project.dir, "Cargo.lock")
            val lockDst = File(shadowDir, "Cargo.lock")
            if (lockSrc.isFile) {
                val text = lockSrc.readText()
                if (!lockDst.isFile || lockDst.readText() != text) lockDst.writeText(text)
            } else if (lockDst.isFile) {
                lockDst.delete()
            }
        }

        fun restart(timeoutMs: Long) {
            stopProcess()
            manifestChangedSinceStart = false
            startProcess(timeoutMs)
        }

        private fun ensureStarted(timeoutMs: Long) {
            if (process?.isAlive == true) return
            stopProcess()
            startProcess(timeoutMs)
        }

        private fun startProcess(timeoutMs: Long) {
            val deadline = System.currentTimeMillis() + timeoutMs
            val wrapperDir = WrapperBin.ensure(context)
            val nativeDir = File(context.applicationInfo.nativeLibraryDir)
            val targetDir = File(context.filesDir, "rusty/analyzer-target")
            val cargoHome = File(context.filesDir, "rusty/cargo")
            val env = CargoCommand.environment(
                BuildEnvironment(
                    toolchain = toolchain,
                    nativeLibDir = nativeDir,
                    wrapperDir = wrapperDir,
                    clangTarget = "${toolchain.triple}31",
                    triple = toolchain.triple,
                    targetDir = targetDir,
                    cargoHome = cargoHome,
                ),
            ).toMutableMap()
            val prefixBin = File(toolchain.prefix, "bin").absolutePath
            env["PATH"] = "${wrapperDir.absolutePath}:$prefixBin:/system/bin:/system/xbin"
            env["RUSTC"] = File(wrapperDir, "rustc").absolutePath
            env["RUST_SRC_PATH"] = toolchain.rustSrcLibrary.absolutePath
            env["RUST_BACKTRACE"] = "0"
            env["RA_LOG"] = "error"
            env["CARGO_NET_OFFLINE"] = "true"

            val pb = ProcessBuilder(
                listOf("/system/bin/linker64", toolchain.rustAnalyzer.absolutePath),
            ).directory(shadowDir)
            pb.environment().putAll(env)
            val proc = try {
                pb.start()
            } catch (e: Exception) {
                throw AnalyzerException(
                    "analyzer_failed",
                    "Could not start rust-analyzer: ${e.message ?: e.javaClass.simpleName}",
                )
            }
            process = proc
            stdout = proc.outputStream
            readerThread = Thread({ readLoop(proc) }, "rusty-ra-stdout").apply {
                isDaemon = true
                start()
            }
            stderrThread = Thread({ readStderr(proc) }, "rusty-ra-stderr").apply {
                isDaemon = true
                start()
            }
            try {
                val capabilities = JSONObject()
                    .put(
                        "textDocument",
                        JSONObject()
                            .put("synchronization", JSONObject().put("didSave", true).put("dynamicRegistration", false))
                            .put("completion", JSONObject().put("completionItem", JSONObject().put("snippetSupport", false)))
                            .put("definition", JSONObject().put("linkSupport", false))
                            .put("publishDiagnostics", JSONObject())
                            .put("diagnostic", JSONObject()),
                    )
                    .put("workspace", JSONObject().put("configuration", false).put("workspaceFolders", true))
                val rootUri = AnalyzerProtocol.fileUri(shadowDir)
                val params = JSONObject()
                    .put("processId", JSONObject.NULL)
                    .put("rootUri", rootUri)
                    .put("capabilities", capabilities)
                    .put(
                        "workspaceFolders",
                        JSONArray().put(JSONObject().put("uri", rootUri).put("name", project.name)),
                    )
                request("initialize", params, deadline)
                notify("initialized", JSONObject())
                workspaceReady = false
            } catch (e: AnalyzerException) {
                stopProcess()
                throw e
            }
        }

        private fun stopProcess() {
            val proc = process
            process = null
            stdout = null
            synchronized(stateLock) {
                val failure = AnalyzerException("analyzer_failed", "rust-analyzer stopped")
                for (f in pending.values) f.completeExceptionally(failure)
                pending.clear()
                publishedGen.clear()
                published.clear()
                workspaceReady = false
                openedVersion.clear()
                sentText.clear()
                stateLock.notifyAll()
            }
            if (proc != null) {
                runCatching { proc.destroy() }
                runCatching { if (!proc.waitFor(1, TimeUnit.SECONDS)) proc.destroyForcibly() }
            }
            runCatching { readerThread?.join(500) }
            runCatching { stderrThread?.join(500) }
            runCatching { stdout?.close() }
        }

        fun close() {
            synchronized(lock) {
                if (closed) return
                closed = true
                stopProcess()
            }
        }

        fun tryCloseIfIdle(now: Long, idleTimeoutMs: Long): Boolean {
            return synchronized(lock) {
                if (closed || now - lastUsedMs < idleTimeoutMs) return false
                closed = true
                stopProcess()
                true
            }
        }

        private fun readLoop(proc: Process) {
            try {
                val input: InputStream = proc.inputStream
                while (true) {
                    val msg = AnalyzerProtocol.readMessage(input) ?: break
                    handleMessage(msg)
                }
                failPending("rust-analyzer closed its stdout")
            } catch (t: Throwable) {
                failPending("rust-analyzer read failed: ${t.message ?: t.javaClass.simpleName}")
            }
        }

        private fun failPending(message: String) {
            synchronized(stateLock) {
                val failure = AnalyzerException("analyzer_failed", message)
                for (f in pending.values) f.completeExceptionally(failure)
                pending.clear()
                stateLock.notifyAll()
            }
        }

        private fun readStderr(proc: Process) {
            try {
                proc.errorStream.bufferedReader(StandardCharsets.UTF_8).forEachLine { line ->
                    synchronized(stateLock) {
                        stderrBuffer.append(line).append('\n')
                        if (stderrBuffer.length > 8000) {
                            stderrBuffer.delete(0, stderrBuffer.length - 8000)
                        }
                    }
                }
            } catch (_: Throwable) {
                // Process closed.
            }
        }

        private fun stderrTail(): String = synchronized(stateLock) {
            stderrBuffer.toString().trim().takeLast(1500)
        }

        private fun handleMessage(msg: JSONObject) {
            val method = msg.optString("method")
            val hasId = msg.has("id") && !msg.isNull("id")
            if (method.isNotEmpty()) {
                if (hasId) {
                    // Server → client request; answer so rust-analyzer never blocks.
                    val result: Any = if (method == "workspace/configuration") {
                        JSONArray()
                    } else {
                        JSONObject.NULL
                    }
                    runCatching {
                        send(
                            JSONObject()
                                .put("jsonrpc", "2.0")
                                .put("id", msg.opt("id"))
                                .put("result", result),
                        )
                    }
                } else if (method == "textDocument/publishDiagnostics") {
                    val params = msg.optJSONObject("params") ?: JSONObject()
                    val uri = params.optString("uri")
                    if (uri.isNotEmpty()) {
                        synchronized(stateLock) {
                            published[uri] = params
                            publishedGen[uri] = (publishedGen[uri] ?: 0) + 1
                            workspaceReady = true
                            stateLock.notifyAll()
                        }
                    }
                }
                return
            }
            if (hasId) {
                val id = msg.optInt("id", -1)
                val future = synchronized(stateLock) { pending.remove(id) }
                future?.complete(msg)
            }
        }

        private fun send(message: JSONObject) {
            val out = stdout ?: throw AnalyzerException("analyzer_failed", "rust-analyzer is not running")
            synchronized(writeLock) {
                out.write(AnalyzerProtocol.frame(message))
                out.flush()
            }
        }

        private fun notify(method: String, params: JSONObject) {
            send(JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params))
        }

        private fun request(method: String, params: JSONObject, deadline: Long): JSONObject {
            remainingLocal(deadline)
            val id: Int
            val future = CompletableFuture<JSONObject>()
            synchronized(stateLock) {
                id = nextId++
                pending[id] = future
            }
            try {
                send(
                    JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("id", id)
                        .put("method", method)
                        .put("params", params),
                )
            } catch (t: Throwable) {
                synchronized(stateLock) { pending.remove(id) }
                throw AnalyzerException("analyzer_failed", "rust-analyzer write failed: ${t.message ?: t.javaClass.simpleName}")
            }
            val waitMs = (deadline - System.currentTimeMillis()).coerceAtLeast(1)
            val response = try {
                future.get(waitMs, TimeUnit.MILLISECONDS)
            } catch (e: TimeoutException) {
                synchronized(stateLock) { pending.remove(id) }
                throw AnalyzerException("analyzer_timeout", "rust-analyzer timed out on $method")
            } catch (e: ExecutionException) {
                synchronized(stateLock) { pending.remove(id) }
                val cause = e.cause
                if (cause is AnalyzerException) throw cause
                val detail = cause?.message ?: "process error"
                val tail = stderrTail()
                throw AnalyzerException(
                    "analyzer_failed",
                    "rust-analyzer failed on $method: $detail" + if (tail.isNotEmpty()) " ($tail)" else "",
                )
            } catch (e: InterruptedException) {
                synchronized(stateLock) { pending.remove(id) }
                throw AnalyzerException("analyzer_failed", "rust-analyzer request interrupted")
            }
            val error = response.optJSONObject("error")
            if (error != null) {
                throw AnalyzerException(
                    "analyzer_failed",
                    "rust-analyzer $method error: " + (error.optString("message").ifEmpty { error.optString("code") }),
                )
            }
            return response
        }

        fun ensureDocument(file: File, text: String, deadline: Long) {
            ensureStartedLocal(deadline)
            val uri = AnalyzerProtocol.fileUri(file)
            val open = openedVersion[uri]
            if (open == null) {
                val version = 1
                openedVersion[uri] = version
                sentText[uri] = text
                notify(
                    "textDocument/didOpen",
                    JSONObject().put(
                        "textDocument",
                        JSONObject()
                            .put("uri", uri)
                            .put("languageId", "rust")
                            .put("version", version)
                            .put("text", text),
                    ),
                )
            } else if (sentText[uri] != text) {
                val version = open + 1
                openedVersion[uri] = version
                sentText[uri] = text
                notify(
                    "textDocument/didChange",
                    JSONObject()
                        .put("textDocument", JSONObject().put("uri", uri).put("version", version))
                        .put("contentChanges", JSONArray().put(JSONObject().put("text", text))),
                )
            }
        }

        /** Wait until rust-analyzer has published diagnostics for this opened file at least once. */
        fun waitInitialDiagnostics(file: File, deadline: Long) {
            val uri = AnalyzerProtocol.fileUri(file)
            synchronized(stateLock) {
                while ((publishedGen[uri] ?: 0) == 0) {
                    remainingLocal(deadline)
                    val waitMs = (deadline - System.currentTimeMillis()).coerceAtMost(500)
                    if (waitMs <= 0) break
                    stateLock.wait(waitMs)
                }
                if ((publishedGen[uri] ?: 0) > 0) return
            }
            remainingLocal(deadline)
        }

        fun pullDiagnostics(file: File, deadline: Long): JSONArray {
            val uri = AnalyzerProtocol.fileUri(file)
            val response = request(
                "textDocument/diagnostic",
                JSONObject().put("textDocument", JSONObject().put("uri", uri)),
                deadline,
            )
            val result = response.opt("result")
            if (result is JSONObject) {
                result.optJSONArray("items")?.let { return it }
            }
            // Fall back to the latest pushed diagnostics for this document.
            val pushed = synchronized(stateLock) { published[uri] }
            return pushed?.optJSONArray("diagnostics") ?: JSONArray()
        }

        fun completion(file: File, line: Int, character: Int, deadline: Long): Any? {
            val uri = AnalyzerProtocol.fileUri(file)
            val response = request(
                "textDocument/completion",
                JSONObject()
                    .put("textDocument", JSONObject().put("uri", uri))
                    .put(
                        "position",
                        JSONObject().put("line", line).put("character", character),
                    ),
                deadline,
            )
            return response.opt("result")
        }

        fun definition(file: File, line: Int, character: Int, deadline: Long): Any? {
            val uri = AnalyzerProtocol.fileUri(file)
            val response = request(
                "textDocument/definition",
                JSONObject()
                    .put("textDocument", JSONObject().put("uri", uri))
                    .put(
                        "position",
                        JSONObject().put("line", line).put("character", character),
                    ),
                deadline,
            )
            return response.opt("result")
        }

        private fun ensureStartedLocal(deadline: Long) {
            if (process?.isAlive == true) return
            stopProcess()
            startProcess((deadline - System.currentTimeMillis()).coerceAtLeast(1))
        }

        private fun remainingLocal(deadline: Long) {
            if (System.currentTimeMillis() >= deadline) {
                throw AnalyzerException("analyzer_timeout", "rust-analyzer request timed out")
            }
        }
    }

    companion object {
        const val DEFAULT_IDLE_TIMEOUT_MS = 45_000L
        const val DEFAULT_TIMEOUT_MS = 60_000L
        const val MAX_TIMEOUT_MS = 120_000L
    }
}
