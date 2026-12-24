package org.rusty.app.mcp

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class McpServerState(
    val starting: Boolean = false,
    val running: Boolean = false,
    val port: Int? = null,
    val reselected: Boolean = false,
    val fixedPort: Int = McpHttpServer.DEFAULT_PORT,
    val error: String? = null,
    val lastError: String? = null,
)

data class McpSessionRecord(
    val id: String,
    val clientName: String,
    val clientVersion: String,
    val lastSeenMs: Long,
)

data class McpCallRecord(
    val id: Long,
    val timestampMs: Long,
    val tool: String,
    val argsSummary: String,
    val ok: Boolean,
    val durationMs: Long,
    val error: String?,
)


data class McpNon2xxRecord(
    val timestampMs: Long,
    val method: String,
    val path: String,
    val status: Int,
    val code: Int?,
    val message: String?,
)

data class McpAuthStats(
    val missing: Int = 0,
    val invalid: Int = 0,
    val malformed: Int = 0,
    val lastMissingMs: Long? = null,
    val lastInvalidMs: Long? = null,
    val lastMalformedMs: Long? = null,
)

/**
 * In-memory view of the MCP server for Settings/status and the Copy report. Never holds the
 * token; call records contain only the tool name, redacted argument summary, duration and
 * error text.
 */
class McpStatusStore(
    fixedPort: Int = McpHttpServer.DEFAULT_PORT,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val _state = MutableStateFlow(McpServerState(fixedPort = fixedPort))
    val state: StateFlow<McpServerState> = _state.asStateFlow()

    private val _sessions = MutableStateFlow<List<McpSessionRecord>>(emptyList())
    val sessions: StateFlow<List<McpSessionRecord>> = _sessions.asStateFlow()

    private val _calls = MutableStateFlow<List<McpCallRecord>>(emptyList())
    val calls: StateFlow<List<McpCallRecord>> = _calls.asStateFlow()

    private val _non2xx = MutableStateFlow<List<McpNon2xxRecord>>(emptyList())
    val non2xx: StateFlow<List<McpNon2xxRecord>> = _non2xx.asStateFlow()

    private val _auth = MutableStateFlow(McpAuthStats())
    val auth: StateFlow<McpAuthStats> = _auth.asStateFlow()

    private val _activeCalls = MutableStateFlow<List<String>>(emptyList())
    val activeCalls: StateFlow<List<String>> = _activeCalls.asStateFlow()

    private var nextCallId = 1L

    @Synchronized
    fun setFixedPort(port: Int) {
        _state.value = _state.value.copy(fixedPort = port)
    }

    @Synchronized
    fun serverStarting() {
        _state.value = _state.value.copy(
            starting = true,
            running = false,
            port = null,
            reselected = false,
            error = null,
        )
    }

    @Synchronized
    fun serverStarted(port: Int, reselected: Boolean) {
        _state.value = _state.value.copy(
            starting = false,
            running = true,
            port = port,
            reselected = reselected,
            error = null,
        )
    }

    @Synchronized
    fun serverStopped() {
        _state.value = _state.value.copy(
            starting = false,
            running = false,
            port = null,
            reselected = false,
        )
        _sessions.value = emptyList()
    }

    @Synchronized
    fun serverError(message: String) {
        _state.value = _state.value.copy(
            starting = false,
            running = false,
            port = null,
            reselected = false,
            error = message,
            lastError = message,
        )
    }

    @Synchronized
    fun recordProtocolError(message: String) {
        _state.value = _state.value.copy(lastError = message)
    }

    @Synchronized
    fun sessionOpened(id: String, clientName: String, clientVersion: String) {
        val now = clock()
        val current = _sessions.value.filter { it.id != id } + McpSessionRecord(
            id = id,
            clientName = clientName.ifBlank { "unknown" },
            clientVersion = clientVersion.ifBlank { "unknown" },
            lastSeenMs = now,
        )
        _sessions.value = current.takeLast(MAX_SESSIONS)
    }

    @Synchronized
    fun sessionTouched(id: String) {
        val now = clock()
        _sessions.value = _sessions.value.map {
            if (it.id == id) it.copy(lastSeenMs = now) else it
        }
    }

    @Synchronized
    fun sessionClosed(id: String) {
        _sessions.value = _sessions.value.filter { it.id != id }
    }

    @Synchronized
    fun callStarted(tool: String) {
        _activeCalls.value = _activeCalls.value + tool
    }

    @Synchronized
    fun callFinished(tool: String) {
        val current = _activeCalls.value
        val idx = current.lastIndexOf(tool)
        if (idx < 0) return
        _activeCalls.value = current.toMutableList().also { it.removeAt(idx) }
    }

    /** True while any MCP session made a request within the 60 s active tail. */
    fun hasActiveSession(now: Long = clock()): Boolean =
        _sessions.value.any { now - it.lastSeenMs <= ACTIVE_SESSION_MS }

    /** AI-active indicator: a live session (60 s tail) or a tool call currently running. */
    fun isAiActive(now: Long = clock()): Boolean =
        _activeCalls.value.isNotEmpty() || hasActiveSession(now)

    @Synchronized
    fun recordCall(
        tool: String,
        argsSummary: String,
        ok: Boolean,
        durationMs: Long,
        error: String?,
    ) {
        val record = McpCallRecord(
            id = nextCallId++,
            timestampMs = clock(),
            tool = tool,
            argsSummary = sanitize(argsSummary).take(200),
            ok = ok,
            durationMs = durationMs.coerceAtLeast(0),
            error = error?.let { sanitize(it).take(300) },
        )
        _calls.value = (_calls.value + record).takeLast(MAX_CALLS)
        if (!ok && error != null) {
            _state.value = _state.value.copy(lastError = record.error)
        }
    }

    @Synchronized
    fun recordNon2xx(method: String, path: String, status: Int, code: Int?, message: String?) {
        val record = McpNon2xxRecord(
            timestampMs = clock(),
            method = sanitize(method).take(16).ifBlank { "?" },
            path = sanitize(path).take(200).ifBlank { "/" },
            status = status,
            code = code,
            message = message?.let { sanitize(it).take(300) },
        )
        _non2xx.value = (_non2xx.value + record).takeLast(MAX_NON2XX)
    }

    @Synchronized
    fun recordAuthMissing() {
        val a = _auth.value
        _auth.value = a.copy(missing = a.missing + 1, lastMissingMs = clock())
    }

    @Synchronized
    fun recordAuthInvalid() {
        val a = _auth.value
        _auth.value = a.copy(invalid = a.invalid + 1, lastInvalidMs = clock())
    }

    @Synchronized
    fun recordAuthMalformed() {
        val a = _auth.value
        _auth.value = a.copy(malformed = a.malformed + 1, lastMalformedMs = clock())
    }

    /** Plain-text report for the in-app Copy report button; never contains the token. */
    fun reportText(appVersion: String, abi: String): String {
        val s = _state.value
        val now = clock()
        return buildString {
            appendLine("Rusty MCP status report")
            appendLine("app: $appVersion ($abi)")
            val status = when {
                s.running -> "running"
                s.starting -> "starting"
                else -> "stopped"
            }
            appendLine("server: $status")
            appendLine("bind: 127.0.0.1")
            val portText = if (s.port != null) s.port.toString() else "none"
            val fixedNote = if (s.reselected) {
                "fixed ${s.fixedPort} busy; reselected"
            } else {
                "fixed ${s.fixedPort}"
            }
            appendLine("port: $portText ($fixedNote)")
            appendLine("last error: ${s.error ?: s.lastError ?: "none"}")
            val activeTools = _activeCalls.value
            val a = auth.value
            val lastCall = calls.value.lastOrNull()
            val latestNon2xx = non2xx.value.lastOrNull()
            val activeSessions = sessions.value.count { now - it.lastSeenMs <= ACTIVE_SESSION_MS }
            appendLine("summary:")
            appendLine(
                "  last call: " + (lastCall?.let {
                    "#${it.id} ${it.tool} ${if (it.ok) "ok" else "error"} ${it.durationMs}ms"
                } ?: "none"),
            )
            appendLine(
                "  auth: missing=${a.missing} invalid=${a.invalid} malformed=${a.malformed}",
            )
            appendLine(
                "  non-2xx: ${non2xx.value.size}" + (latestNon2xx?.let {
                    " latest=${it.method} ${it.path} status=${it.status}"
                } ?: ""),
            )
            appendLine(
                "  active sessions: $activeSessions; active tool calls: ${activeTools.size}" +
                    if (activeTools.isNotEmpty()) " (${activeTools.joinToString(",")})" else "",
            )
            appendLine(
                "ai active: ${isAiActive(now)}" +
                    if (activeTools.isNotEmpty()) " active tool calls: ${activeTools.size} (${activeTools.joinToString(",")})" else "",
            )
            appendLine("sessions: ${sessions.value.size}")
            sessions.value.sortedByDescending { it.lastSeenMs }.forEach { session ->
                val active = now - session.lastSeenMs <= ACTIVE_SESSION_MS
                appendLine(
                    "  - id=${session.id.take(8)}… client=${session.clientName} " +
                        "${session.clientVersion} lastSeenMs=${session.lastSeenMs} " +
                        "active=$active",
                )
            }
            appendLine(
                "auth: missing=${a.missing} (last=${a.lastMissingMs ?: "never"}) " +
                    "invalid=${a.invalid} (last=${a.lastInvalidMs ?: "never"}) " +
                    "malformed=${a.malformed} (last=${a.lastMalformedMs ?: "never"})",
            )
            appendLine("non-2xx responses: ${non2xx.value.size} (newest first)")
            non2xx.value.asReversed().forEach { r ->
                appendLine(
                    "  - ${r.timestampMs} ${r.method} ${r.path} status=${r.status}" +
                        (if (r.code != null) " code=${r.code}" else "") +
                        (if (r.message != null) " message=${r.message}" else ""),
                )
            }
            appendLine("tool calls: ${calls.value.size} (newest first)")
            calls.value.asReversed().forEach { call ->
                appendLine(
                    "  - #${call.id} ${call.tool} ${if (call.ok) "ok" else "error"} " +
                        "${call.durationMs}ms args=${call.argsSummary}" +
                        (if (call.error != null) " error=${call.error}" else ""),
                )
            }
        }
    }

    private fun sanitize(text: String): String =
        text.replace('\n', ' ').replace('\r', ' ').trim()

    companion object {
        const val MAX_CALLS = 50
        const val MAX_SESSIONS = 20
        const val ACTIVE_SESSION_MS = 60_000L
        const val MAX_NON2XX = 50
    }
}
