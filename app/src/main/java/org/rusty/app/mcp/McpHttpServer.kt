package org.rusty.app.mcp

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject

data class McpProject(val name: String, val kind: String)

/**
 * Minimal localhost-only MCP server for Phase M1.
 *
 * Transport: HTTP/1.1 on 127.0.0.1, single endpoint `/mcp`, JSON responses only (no SSE),
 * legacy MCP `initialize` handshake (2025-11-25) + in-memory `Mcp-Session-Id`, JSON-RPC 2.0.
 * One tool: `list_projects`.
 *
 * The pure JVM implementation is unit-tested with real sockets; Android supplies the token,
 * project list and foreground service.
 */
class McpHttpServer(
    private val token: String,
    private val appVersion: String,
    private val abi: String,
    private val projects: () -> List<McpProject>,
    private val status: McpStatusStore,
    private val fixedPort: Int = DEFAULT_PORT,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val tools: McpToolHandler? = null,
    private val testFixture: McpTestFixture? = null,
    private val testMode: () -> Boolean = { false },
    private val uiState: () -> JSONObject = { JSONObject() },
) {
    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var boundPort: Int = -1

    @Volatile
    private var closed = false

    private var executor: ExecutorService? = null
    private val clientSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val sessionLock = Any()
    // Access-order LRU; every lookup moves the session to most-recently-used.
    private val sessions = object : LinkedHashMap<String, Session>(16, 0.75f, true) {}

    val isRunning: Boolean get() = serverSocket != null && !closed
    val port: Int get() = boundPort

    @Synchronized
    fun start(): Int {
        if (isRunning) return boundPort
        var reselected = false
        val socket: ServerSocket = try {
            bind(fixedPort)
        } catch (first: IOException) {
            if (fixedPort == 0) {
                status.serverError("Could not bind 127.0.0.1: ${first.message}")
                throw first
            }
            try {
                bind(0).also { reselected = true }
            } catch (second: IOException) {
                status.serverError("Could not bind 127.0.0.1: ${second.message}")
                throw second
            }
        }
        serverSocket = socket
        boundPort = socket.localPort
        closed = false
        val pool = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "rusty-mcp-client-${THREAD_ID.incrementAndGet()}").apply { isDaemon = true }
        }
        executor = pool
        status.serverStarted(boundPort, reselected)
        Thread({ acceptLoop(socket, pool) }, "rusty-mcp-accept").apply {
            isDaemon = true
            start()
        }
        return boundPort
    }

    @Synchronized
    fun stop() {
        closed = true
        runCatching { serverSocket?.close() }
        serverSocket = null
        clientSockets.forEach { runCatching { it.close() } }
        clientSockets.clear()
        executor?.shutdownNow()
        executor = null
        synchronized(sessionLock) { sessions.clear() }
        boundPort = -1
        status.serverStopped()
    }

    private fun bind(port: Int): ServerSocket {
        val socket = ServerSocket()
        try {
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
            return socket
        } catch (e: IOException) {
            runCatching { socket.close() }
            throw e
        }
    }

    private fun acceptLoop(server: ServerSocket, pool: ExecutorService) {
        while (!closed) {
            val socket = try {
                server.accept()
            } catch (e: SocketException) {
                break
            } catch (e: IOException) {
                if (closed) break
                continue
            }
            clientSockets.add(socket)
            try {
                pool.execute { handleConnection(socket) }
            } catch (e: RejectedExecutionException) {
                clientSockets.remove(socket)
                runCatching { socket.close() }
            }
        }
    }

    private fun handleConnection(socket: Socket) {
        try {
            socket.soTimeout = READ_TIMEOUT_MS
            socket.tcpNoDelay = true
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            try {
                handleHttp(input, output)
            } catch (e: HttpError) {
                sendResponse(output, e.status, e.reason, e.body, e.headers)
            } catch (e: SocketTimeoutException) {
                // No partial response; the client timed out.
            } catch (e: IOException) {
                // Client disconnected; nothing to send.
            } catch (e: Throwable) {
                status.recordProtocolError("server error: ${e.message ?: e.javaClass.simpleName}")
                runCatching {
                    sendResponse(
                        output,
                        500,
                        "Internal Server Error",
                        jsonPlain("internal_error", "Internal server error"),
                    )
                }
            }
        } catch (e: IOException) {
            // Socket setup/read failed.
        } finally {
            clientSockets.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun handleHttp(input: InputStream, output: OutputStream) {
        var logMethod = "?"
        var logPath = "?"
        try {
        val requestLine = readLine(input, MAX_LINE_BYTES)
            ?: throw HttpError(400, "Bad Request", jsonPlain("bad_request", "Empty request"))
        if (requestLine.isBlank()) {
            throw HttpError(400, "Bad Request", jsonPlain("bad_request", "Empty request line"))
        }
        val parts = requestLine.split(' ')
        if (parts.size != 3 || !parts[2].startsWith("HTTP/")) {
            throw HttpError(400, "Bad Request", jsonPlain("bad_request", "Malformed request line"))
        }
        val method = parts[0].uppercase()
        val target = parts[1]
        logMethod = method
        logPath = target.substringBefore('?')

        val headers = LinkedHashMap<String, String>()
        var headerBytes = requestLine.length
        while (true) {
            val line = readLine(input, MAX_LINE_BYTES) ?: break
            if (line.isEmpty()) break
            headerBytes += line.length + 2
            if (headerBytes > MAX_HEADER_BYTES) {
                throw HttpError(400, "Bad Request", jsonPlain("bad_request", "Headers too large"))
            }
            val colon = line.indexOf(':')
            if (colon <= 0) {
                throw HttpError(400, "Bad Request", jsonPlain("bad_request", "Malformed header"))
            }
            val name = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            headers[name] = headers[name]?.let { "$it, $value" } ?: value
        }

        val port = boundPort
        val host = headers["host"]
        if (host != null && !isAllowedHost(host, port)) {
            throw HttpError(403, "Forbidden", jsonPlain("forbidden", "Invalid Host header; use 127.0.0.1 or localhost with the active port"))
        }
        val origin = headers["origin"]
        if (origin != null && !isAllowedOrigin(origin, port)) {
            throw HttpError(403, "Forbidden", rpcError(null, -32600, "Invalid Origin header; use http://127.0.0.1 or http://localhost with the active port"))
        }

        val path = target.substringBefore('?')
        if (path == "/test/ui" && testFixture != null && testMode()) {
            if (method != "POST") {
                throw HttpError(405, "Method Not Allowed", jsonPlain("method_not_allowed", "Use POST /test/ui"))
            }
            authorize(headers)
            sendJson(output, 200, uiState())
            return
        }
        if (path == "/test/status" && testFixture != null && testMode()) {
            if (method != "POST") {
                throw HttpError(405, "Method Not Allowed", jsonPlain("method_not_allowed", "Use POST /test/status"))
            }
            authorize(headers)
            val a = status.auth.value
            val arr = JSONArray()
            status.non2xx.value.forEach { r ->
                arr.put(
                    JSONObject()
                        .put("timestampMs", r.timestampMs)
                        .put("method", r.method)
                        .put("path", r.path)
                        .put("status", r.status)
                        .put("code", r.code ?: JSONObject.NULL)
                        .put("message", r.message ?: JSONObject.NULL),
                )
            }
            val authObj = JSONObject()
                .put("missing", a.missing)
                .put("invalid", a.invalid)
                .put("malformed", a.malformed)
                .put("lastMissingMs", a.lastMissingMs ?: JSONObject.NULL)
                .put("lastInvalidMs", a.lastInvalidMs ?: JSONObject.NULL)
                .put("lastMalformedMs", a.lastMalformedMs ?: JSONObject.NULL)
            val sessionsArr = JSONArray()
            status.sessions.value.forEach { s ->
                sessionsArr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("clientName", s.clientName)
                        .put("clientVersion", s.clientVersion)
                        .put("lastSeenMs", s.lastSeenMs)
                        .put("active", clock() - s.lastSeenMs <= McpStatusStore.ACTIVE_SESSION_MS),
                )
            }
            val callsArr = JSONArray()
            status.calls.value.forEach { c ->
                callsArr.put(
                    JSONObject()
                        .put("id", c.id)
                        .put("timestampMs", c.timestampMs)
                        .put("tool", c.tool)
                        .put("ok", c.ok)
                        .put("durationMs", c.durationMs)
                        .put("argsSummary", c.argsSummary)
                        .put("error", c.error ?: JSONObject.NULL),
                )
            }
            sendJson(
                output,
                200,
                JSONObject()
                    .put("auth", authObj)
                    .put("non2xx", arr)
                    .put("sessions", sessionsArr)
                    .put("calls", callsArr)
                    .put("activeCalls", JSONArray(status.activeCalls.value))
                    .put("aiActive", status.isAiActive())
                    .put("report", status.reportText(appVersion, abi)),
            )
            return
        }
        if (path == "/test/fixture" && testFixture != null && testMode()) {
            if (method != "POST") {
                throw HttpError(405, "Method Not Allowed", jsonPlain("method_not_allowed", "Use POST /test/fixture"))
            }
            handleFixture(input, headers, output)
            return
        }
        if (path != "/mcp") {
            throw HttpError(404, "Not Found", jsonPlain("not_found", "Unknown path $path; MCP endpoint is POST /mcp"))
        }

        when (method) {
            "GET", "HEAD", "OPTIONS" -> throw HttpError(
                405,
                "Method Not Allowed",
                jsonPlain("method_not_allowed", "Use POST /mcp (JSON responses only; no SSE GET stream)"),
                listOf("Allow" to "POST, DELETE"),
            )
            "DELETE" -> handleDelete(headers, output)
            "POST" -> handlePost(input, headers, output)
            else -> throw HttpError(
                405,
                "Method Not Allowed",
                jsonPlain("method_not_allowed", "Method $method is not allowed on /mcp"),
                listOf("Allow" to "POST, DELETE"),
            )
        }
        } catch (e: HttpError) {
            val code = runCatching { JSONObject(e.body).optJSONObject("error")?.optInt("code") }.getOrNull()
            val msg = runCatching {
                val o = JSONObject(e.body)
                o.optJSONObject("error")?.optString("message")?.takeIf { it.isNotEmpty() }
                    ?: o.optString("message").takeIf { it.isNotEmpty() }
                    ?: o.optString("error").takeIf { it.isNotEmpty() }
            }.getOrNull()
            status.recordNon2xx(logMethod, logPath, e.status, code, msg)
            throw e
        }
    }

    private fun handleFixture(input: InputStream, headers: Map<String, String>, output: OutputStream) {
        val length = parseContentLength(headers["content-length"])
        if (length > MAX_BODY_BYTES) {
            if (length <= MAX_DRAIN_BYTES) runCatching { drain(input, length) }
            throw HttpError(413, "Payload Too Large", jsonPlain("payload_too_large", "Request body exceeds 1 MiB; reduce the request size"))
        }
        val body = readExactly(input, length)
        authorize(headers)
        val obj = try {
            JSONObject(String(body, Charsets.UTF_8))
        } catch (e: Exception) {
            throw HttpError(400, "Bad Request", jsonPlain("bad_request", "Invalid JSON"))
        }
        val fixture = testFixture!!
        val action = obj.optString("action")
        val project = obj.optString("project")
        if (action == "busy_query") {
            val active = fixture.busyKind(project)
            sendJson(
                output,
                200,
                JSONObject().put("ok", true).put("action", action).put("active", active ?: JSONObject.NULL),
            )
            return
        }
        if (action == "set_banner") {
            val okBanner = fixture.setBanner(obj.optString("text"))
            sendJson(output, 200, JSONObject().put("ok", okBanner).put("action", action))
            return
        }
        val ok = when (action) {
            "busy_acquire" -> fixture.busyAcquire(project, obj.optString("kind", "build"))
            "busy_release" -> fixture.busyRelease(project)
            "symlink_create" -> fixture.createSymlink(project, obj.optString("path"), obj.optString("target"))
            "write_raw" -> fixture.writeRaw(project, obj.optString("path"), obj.optString("base64"))
            "write_sized" -> fixture.writeSized(project, obj.optString("path"), obj.optInt("size", -1))
            "start_visible_graphics" -> fixture.startVisibleGraphics(project)
            "keep_screen_on" -> fixture.keepScreen(true)
            "keep_screen_off" -> fixture.keepScreen(false)
            "benchmark_noise" -> fixture.benchmarkNoise(obj.optInt("count", 1))
            "trim_memory" -> fixture.trimMemory()
            else -> false
        }
        if (!ok) {
            throw HttpError(400, "Bad Request", jsonPlain("fixture_failed", "Fixture action failed: $action"))
        }
        val resp = JSONObject().put("ok", true).put("action", action)
        sendJson(output, 200, resp)
    }

    private fun handleDelete(headers: Map<String, String>, output: OutputStream) {
        authorize(headers)
        val sessionId = headers["mcp-session-id"]
            ?: throw HttpError(
                400,
                "Bad Request",
                rpcError(null, -32600, "Missing Mcp-Session-Id header; call initialize first"),
            )
        if (!removeSession(sessionId)) {
            throw HttpError(
                404,
                "Not Found",
                rpcError(null, -32600, "Unknown or expired Mcp-Session-Id; call initialize again"),
            )
        }
        sendResponse(output, 204, "No Content", "")
    }

    private fun handlePost(input: InputStream, headers: Map<String, String>, output: OutputStream) {
        val length = parseContentLength(headers["content-length"])
        if (length > MAX_BODY_BYTES) {
            // Drain a moderately oversized body so the client reliably receives the 413.
            if (length <= MAX_DRAIN_BYTES) runCatching { drain(input, length) }
            throw HttpError(
                413,
                "Payload Too Large",
                jsonPlain("payload_too_large", "Request body exceeds 1 MiB; reduce the request size"),
            )
        }
        val body = readExactly(input, length)
        if (headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
            throw HttpError(400, "Bad Request", jsonPlain("bad_request", "Chunked bodies are not supported"))
        }

        authorize(headers)

        val text = String(body, Charsets.UTF_8).trim()
        if (text.isEmpty()) {
            throw HttpError(400, "Bad Request", rpcError(null, -32700, "Parse error: empty body"))
        }
        val obj = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw HttpError(400, "Bad Request", rpcError(null, -32700, "Parse error"))
        }
        if (!obj.has("method") || obj.isNull("method")) {
            throw HttpError(400, "Bad Request", rpcError(obj.opt("id"), -32600, "Invalid Request: missing method"))
        }
        val method = obj.optString("method")
        val hasId = obj.has("id")
        val id: Any? = if (hasId) obj.opt("id") else null
        val knownMethod = method in KNOWN_METHODS

        // Unknown methods (e.g. the modern server/discover probe) are answered immediately,
        // without requiring a session, so probes never hang or look like a broken transport.
        if (hasId && !knownMethod) {
            status.recordProtocolError("unknown method: $method")
            sendJson(output, 200, rpcError(id, -32601, "Method not found: $method; supported methods: initialize, ping, tools/list, tools/call"))
            return
        }

        if (method != "initialize") {
            val sessionId = headers["mcp-session-id"]
            if (sessionId == null) {
                throw HttpError(
                    400,
                    "Bad Request",
                    rpcError(id, -32600, "Missing Mcp-Session-Id header; call initialize first"),
                )
            }
            if (!touchSession(sessionId)) {
                // Streamable HTTP (2025-11-25): an unknown/terminated session MUST get 404
                // so the client starts a new session with initialize.
                throw HttpError(
                    404,
                    "Not Found",
                    rpcError(id, -32600, "Unknown or expired Mcp-Session-Id; call initialize again"),
                )
            }
        }

        if (!hasId) {
            // JSON-RPC notification (e.g. notifications/initialized): accept with 202.
            sendResponse(output, 202, "Accepted", "")
            return
        }

        when (method) {
            "initialize" -> handleInitialize(obj, id, output)
            "ping" -> sendJson(output, 200, JSONObject().put("jsonrpc", "2.0").put("id", idOrNull(id)).put("result", JSONObject()))
            "tools/list" -> handleToolsList(id, output)
            "tools/call" -> handleToolsCall(obj, id, output)
            else -> {
                status.recordProtocolError("unknown method: $method")
                sendJson(output, 200, rpcError(id, -32601, "Method not found: $method; supported methods: initialize, ping, tools/list, tools/call"))
            }
        }
    }

    private fun handleInitialize(obj: JSONObject, id: Any?, output: OutputStream) {
        val params = obj.optJSONObject("params") ?: JSONObject()
        val requested = params.optString("protocolVersion")
        val protocol = if (requested in SUPPORTED_PROTOCOLS) requested else LATEST_PROTOCOL
        val clientInfo = params.optJSONObject("clientInfo")
        val clientName = clientInfo?.optString("name").orEmpty()
        val clientVersion = clientInfo?.optString("version").orEmpty()
        val sessionId = createSession(clientName, clientVersion)
        val serverInfo = JSONObject()
            .put("name", "Rusty")
            .put("version", appVersion)
        val meta = JSONObject().put("org.rusty/abi", abi)
        val result = JSONObject()
            .put("protocolVersion", protocol)
            .put("capabilities", JSONObject().put("tools", JSONObject()))
            .put("serverInfo", serverInfo)
            .put("_meta", meta)
            .put(
                "instructions",
                "Local Rusty projects on this Android device. Files on disk are the source of truth. " +
                    "Read the programming guide before writing or editing code:" +
                    if (tools != null) " call the get_guide tool." else " see rusty-guide.md.",
            )
        val response = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", idOrNull(id))
            .put("result", result)
        sendJson(output, 200, response, listOf("Mcp-Session-Id" to sessionId))
    }

    private fun handleToolsList(id: Any?, output: OutputStream) {
        val toolArray = JSONArray()
        if (tools != null) {
            tools.definitions().forEach { toolArray.put(it) }
        } else {
            val schema = JSONObject()
                .put("type", "object")
                .put("properties", JSONObject())
                .put("additionalProperties", false)
            toolArray.put(
                JSONObject()
                    .put("name", "list_projects")
                    .put("description", "List Rusty projects stored on this device.")
                    .put("inputSchema", schema),
            )
        }
        val result = JSONObject().put("tools", toolArray)
        sendJson(
            output,
            200,
            JSONObject().put("jsonrpc", "2.0").put("id", idOrNull(id)).put("result", result),
        )
    }

    private fun handleToolsCall(obj: JSONObject, id: Any?, output: OutputStream) {
        val params = obj.optJSONObject("params")
        val name = params?.optString("name").orEmpty()
        val arguments = params?.optJSONObject("arguments") ?: JSONObject()
        val argsSummary = arguments.toString()
        if (tools != null) {
            handleToolCallWithHandler(name, arguments, argsSummary, id, output)
            return
        }
        if (name != "list_projects") {
            val message = if (name.isEmpty()) {
                "Missing tool name; call tools/list to see available tools (fallback exposes list_projects)."
            } else {
                "Unknown tool: $name; call tools/list to see available tools (fallback exposes list_projects)."
            }
            status.recordCall(name.ifEmpty { "(missing)" }, argsSummary, ok = false, durationMs = 0, error = message)
            sendJson(output, 200, rpcError(id, -32602, message))
            return
        }
        val started = System.nanoTime()
        status.callStarted("list_projects")
        try {
            val list = projects()
            val array = JSONArray()
            list.forEach { project ->
                array.put(JSONObject().put("name", project.name).put("kind", project.kind))
            }
            val structured = JSONObject().put("projects", array)
            val text = structured.toString()
            val result = JSONObject()
                .put(
                    "content",
                    JSONArray().put(JSONObject().put("type", "text").put("text", text)),
                )
                .put("structuredContent", structured)
                .put("isError", false)
            val durationMs = (System.nanoTime() - started) / 1_000_000
            status.recordCall("list_projects", argsSummary, ok = true, durationMs = durationMs, error = null)
            sendJson(
                output,
                200,
                JSONObject().put("jsonrpc", "2.0").put("id", idOrNull(id)).put("result", result),
            )
        } catch (e: Throwable) {
            val durationMs = (System.nanoTime() - started) / 1_000_000
            val message = "list_projects failed: ${e.message ?: e.javaClass.simpleName}"
            status.recordCall("list_projects", argsSummary, ok = false, durationMs = durationMs, error = message)
            val result = JSONObject()
                .put(
                    "content",
                    JSONArray().put(JSONObject().put("type", "text").put("text", message)),
                )
                .put("isError", true)
            sendJson(
                output,
                200,
                JSONObject().put("jsonrpc", "2.0").put("id", idOrNull(id)).put("result", result),
            )
        } finally {
            status.callFinished("list_projects")
        }
    }

    private fun handleToolCallWithHandler(
        name: String,
        arguments: JSONObject,
        argsSummary: String,
        id: Any?,
        output: OutputStream,
    ) {
        val known = tools!!.definitions().any { it.optString("name") == name }
        if (!known) {
            val message = if (name.isEmpty()) {
                "Missing tool name; pass a tool name returned by tools/list."
            } else {
                "Unknown tool: $name; call tools/list to see available tools."
            }
            status.recordCall(name.ifEmpty { "(missing)" }, argsSummary, ok = false, durationMs = 0, error = message)
            sendJson(output, 200, rpcError(id, -32602, message))
            return
        }
        val started = System.nanoTime()
        status.callStarted(name)
        val result = try {
            tools.callTool(name, arguments)
        } finally {
            status.callFinished(name)
        }
        val durationMs = (System.nanoTime() - started) / 1_000_000
        status.recordCall(
            name,
            argsSummary,
            ok = !result.isError,
            durationMs = durationMs,
            error = if (result.isError) result.structured.optJSONObject("error")?.optString("message") else null,
        )
        val contentArray = JSONArray().put(JSONObject().put("type", "text").put("text", result.text))
        result.extraContent.forEach { contentArray.put(it) }
        val resultObj = JSONObject()
            .put("content", contentArray)
            .put("structuredContent", result.structured)
            .put("isError", result.isError)
        sendJson(
            output,
            200,
            JSONObject().put("jsonrpc", "2.0").put("id", idOrNull(id)).put("result", resultObj),
        )
    }

    private fun authorize(headers: Map<String, String>) {
        val raw = headers["authorization"]
        val provided = McpAuth.bearerToken(raw)
        val failure = when {
            raw.isNullOrBlank() -> {
                status.recordAuthMissing()
                "missing"
            }
            provided == null -> {
                status.recordAuthMalformed()
                "malformed"
            }
            !McpAuth.tokensEqual(token, provided) -> {
                status.recordAuthInvalid()
                "invalid"
            }
            else -> null
        }
        if (failure != null) {
            status.recordProtocolError("401 unauthorized ($failure Bearer token)")
            throw HttpError(
                401,
                "Unauthorized",
                jsonPlain(
                    "unauthorized",
                    "Missing or invalid Bearer token. Update RUSTY_MCP_TOKEN in ~/.rusty-mcp.env and restart OpenCode.",
                ),
            )
        }
    }

    private fun createSession(clientName: String, clientVersion: String): String {
        val id: String
        synchronized(sessionLock) {
            val now = clock()
            expireSessionsLocked(now)
            var candidate = McpAuth.newSessionId()
            while (sessions.containsKey(candidate)) candidate = McpAuth.newSessionId()
            id = candidate
            sessions[id] = Session(id, now, clientName, clientVersion)
            while (sessions.size > MAX_SESSIONS) {
                val eldest = sessions.entries.iterator().next()
                sessions.remove(eldest.key)
                status.sessionClosed(eldest.key)
            }
        }
        status.sessionOpened(id, clientName, clientVersion)
        return id
    }

    /** Returns false when the session is unknown or expired. Never evicts other sessions. */
    private fun touchSession(sessionId: String): Boolean {
        synchronized(sessionLock) {
            val now = clock()
            expireSessionsLocked(now)
            val session = sessions[sessionId] ?: return false
            session.lastSeenMs = now
            status.sessionTouched(sessionId)
            return true
        }
    }

    private fun removeSession(sessionId: String): Boolean {
        synchronized(sessionLock) {
            expireSessionsLocked(clock())
            val removed = sessions.remove(sessionId) != null
            if (removed) status.sessionClosed(sessionId)
            return removed
        }
    }

    private fun expireSessionsLocked(now: Long) {
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (now - entry.value.lastSeenMs > SESSION_IDLE_TTL_MS) {
                iterator.remove()
                status.sessionClosed(entry.key)
            }
        }
    }

    private fun parseContentLength(raw: String?): Long {
        if (raw == null) return 0L
        val value = raw.trim().toLongOrNull()
            ?: throw HttpError(400, "Bad Request", jsonPlain("bad_request", "Invalid Content-Length"))
        if (value < 0) {
            throw HttpError(400, "Bad Request", jsonPlain("bad_request", "Invalid Content-Length"))
        }
        return value
    }

    private fun isAllowedHost(host: String, port: Int): Boolean {
        val h = host.trim().lowercase()
        return h in setOf(
            "127.0.0.1",
            "127.0.0.1:$port",
            "localhost",
            "localhost:$port",
            "[::1]",
            "[::1]:$port",
        )
    }

    private fun isAllowedOrigin(origin: String, port: Int): Boolean {
        val o = origin.trim().lowercase().trimEnd('/')
        return o in setOf(
            "http://127.0.0.1",
            "http://127.0.0.1:$port",
            "http://localhost",
            "http://localhost:$port",
        )
    }

    private fun readLine(input: InputStream, maxBytes: Int): String? {
        val sb = StringBuilder()
        var sawAny = false
        while (true) {
            val b = input.read()
            if (b == -1) {
                if (!sawAny) return null
                break
            }
            sawAny = true
            if (b == '\n'.code) break
            if (b == '\r'.code) {
                if (input is BufferedInputStream) {
                    input.mark(1)
                    val next = input.read()
                    if (next != '\n'.code && next != -1) input.reset()
                }
                break
            }
            if (sb.length >= maxBytes) {
                throw HttpError(400, "Bad Request", jsonPlain("bad_request", "Request line/header too long"))
            }
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun readExactly(input: InputStream, length: Long): ByteArray {
        if (length == 0L) return ByteArray(0)
        val size = length.toInt()
        val bytes = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = input.read(bytes, offset, size - offset)
            if (read < 0) {
                throw HttpError(400, "Bad Request", jsonPlain("bad_request", "Incomplete request body"))
            }
            offset += read
        }
        return bytes
    }

    private fun drain(input: InputStream, length: Long) {
        val buffer = ByteArray(8192)
        var remaining = length
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) break
            remaining -= read
        }
    }

    private fun idOrNull(id: Any?): Any = if (id == null) JSONObject.NULL else id

    private fun rpcError(id: Any?, code: Int, message: String): String {
        val error = JSONObject().put("code", code).put("message", message)
        return JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", idOrNull(id))
            .put("error", error)
            .toString()
    }

    private fun jsonPlain(code: String, message: String): String =
        JSONObject().put("error", code).put("message", message).toString()

    private fun sendJson(
        output: OutputStream,
        statusCode: Int,
        json: JSONObject,
        extraHeaders: List<Pair<String, String>> = emptyList(),
    ) = sendJson(output, statusCode, json.toString(), extraHeaders)

    private fun sendJson(
        output: OutputStream,
        statusCode: Int,
        body: String,
        extraHeaders: List<Pair<String, String>> = emptyList(),
    ) = sendResponse(output, statusCode, reasonPhrase(statusCode), body, extraHeaders)

    private fun sendResponse(
        output: OutputStream,
        statusCode: Int,
        reason: String,
        body: String,
        extraHeaders: List<Pair<String, String>> = emptyList(),
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = StringBuilder()
        header.append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
        if (bytes.isNotEmpty()) {
            header.append("Content-Type: application/json; charset=utf-8\r\n")
        }
        header.append("Content-Length: ").append(bytes.size).append("\r\n")
        header.append("Cache-Control: no-store\r\n")
        header.append("Connection: close\r\n")
        extraHeaders.forEach { (name, value) ->
            header.append(name).append(": ").append(value).append("\r\n")
        }
        header.append("\r\n")
        output.write(header.toString().toByteArray(Charsets.US_ASCII))
        if (bytes.isNotEmpty()) output.write(bytes)
        output.flush()
    }

    private fun reasonPhrase(code: Int): String = when (code) {
        200 -> "OK"
        202 -> "Accepted"
        204 -> "No Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        413 -> "Payload Too Large"
        500 -> "Internal Server Error"
        else -> "Error"
    }

    private class Session(
        val id: String,
        var lastSeenMs: Long,
        val clientName: String,
        val clientVersion: String,
    )

    private class HttpError(
        val status: Int,
        val reason: String,
        val body: String,
        val headers: List<Pair<String, String>> = emptyList(),
    ) : Exception("$status $reason")

    companion object {
        const val DEFAULT_PORT = 8765
        const val MAX_BODY_BYTES = 1024 * 1024L
        private const val MAX_DRAIN_BYTES = 4L * 1024 * 1024
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_LINE_BYTES = 8 * 1024
        private const val READ_TIMEOUT_MS = 15_000

        /**
         * Generous idle TTL: 30 days. Sessions are in-memory only and die when the service/
         * process stops anyway; a long TTL makes idle expiry practically unreachable for a
         * single local user (and avoids relying on client 404 recovery), while the 64-session
         * LRU cap prevents unbounded memory use.
         */
        const val SESSION_IDLE_TTL_MS = 30L * 24 * 60 * 60 * 1000
        const val MAX_SESSIONS = 64
        const val LATEST_PROTOCOL = "2025-11-25"
        val SUPPORTED_PROTOCOLS = setOf("2025-11-25", "2025-06-18", "2025-03-26")
        private val KNOWN_METHODS = setOf(
            "initialize",
            "ping",
            "tools/list",
            "tools/call",
            "notifications/initialized",
        )
        private val THREAD_ID = AtomicInteger()
    }
}
