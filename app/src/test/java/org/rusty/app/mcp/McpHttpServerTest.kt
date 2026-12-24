package org.rusty.app.mcp

import java.io.BufferedInputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpHttpServerTest {

    private var server: McpHttpServer? = null
    private var occupied: ServerSocket? = null

    @After
    fun tearDown() {
        server?.stop()
        occupied?.close()
    }

    private fun newServer(
        projects: () -> List<McpProject> = {
            listOf(McpProject("hello", "terminal"), McpProject("gfx", "graphics"))
        },
        fixedPort: Int = 0,
    ): Pair<McpHttpServer, Int> {
        val store = McpStatusStore(fixedPort = if (fixedPort == 0) 8765 else fixedPort)
        val s = McpHttpServer(
            token = TOKEN,
            appVersion = "0.3.0-m1",
            abi = "arm64-v8a",
            projects = projects,
            status = store,
            fixedPort = fixedPort,
        )
        val port = s.start()
        server = s
        return s to port
    }

    private fun post(
        port: Int,
        body: String,
        token: String? = TOKEN,
        path: String = "/mcp",
        session: String? = null,
        accept: String? = "application/json, text/event-stream",
        origin: String? = null,
    ): HttpResult {
        val conn = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 3000
        conn.readTimeout = 5000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        if (accept != null) conn.setRequestProperty("Accept", accept)
        if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
        if (session != null) conn.setRequestProperty("Mcp-Session-Id", session)
        if (origin != null) conn.setRequestProperty("Origin", origin)
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val stream = if (code >= 400) conn.errorStream else conn.inputStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        val headers = conn.headerFields.mapValues { it.value.joinToString(",") }
        conn.disconnect()
        return HttpResult(code, text, headers)
    }

    private fun get(port: Int, path: String = "/mcp"): HttpResult {
        val conn = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 3000
        conn.readTimeout = 5000
        val code = conn.responseCode
        val stream = if (code >= 400) conn.errorStream else conn.inputStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return HttpResult(code, text, emptyMap())
    }

    private fun initialize(port: Int, accept: String? = "application/json, text/event-stream"): Pair<HttpResult, String> {
        val r = post(
            port,
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"OpenCode","version":"2.5.1"}}}""",
            accept = accept,
        )
        val session = r.headers.entries
            .firstOrNull { it.key.equals("Mcp-Session-Id", ignoreCase = true) }
            ?.value
            ?.split(",")?.first()?.trim()
            ?: ""
        return r to session
    }

    private fun call(port: Int, session: String, method: String, params: String = "{}", id: Int = 2): HttpResult =
        post(port, """{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}""", session = session)

    @Test
    fun initializeAndToolsListWorkUnderFiveSeconds() {
        val (_, port) = newServer()
        val started = System.currentTimeMillis()
        val (init, session) = initialize(port)
        assertEquals(200, init.code)
        assertTrue("session header missing: ${init.headers}", session.isNotEmpty())
        val initJson = JSONObject(init.text)
        val result = initJson.getJSONObject("result")
        assertEquals("2025-11-25", result.getString("protocolVersion"))
        assertEquals("Rusty", result.getJSONObject("serverInfo").getString("name"))
        assertEquals("0.3.0-m1", result.getJSONObject("serverInfo").getString("version"))
        assertEquals("arm64-v8a", result.getJSONObject("_meta").getString("org.rusty/abi"))
        assertTrue(result.getJSONObject("capabilities").has("tools"))

        val list = call(port, session, "tools/list")
        assertEquals(200, list.code)
        val tools = JSONObject(list.text).getJSONObject("result").getJSONArray("tools")
        assertEquals(1, tools.length())
        assertEquals("list_projects", tools.getJSONObject(0).getString("name"))
        assertTrue(System.currentTimeMillis() - started < 5000)
    }

    @Test
    fun missingOrPartialAcceptIsTolerated() {
        val (_, port) = newServer()
        val (init, session) = initialize(port, accept = null)
        assertEquals(200, init.code)
        assertTrue(session.isNotEmpty())
        val partial = post(
            port,
            """{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}""",
            session = session,
            accept = "application/json",
        )
        assertEquals(200, partial.code)
        assertTrue(partial.text.contains("list_projects"))
    }

    @Test
    fun toolsCallListProjectsReturnsProjects() {
        val (_, port) = newServer()
        val (_, session) = initialize(port)
        val r = call(port, session, "tools/call", """{"name":"list_projects","arguments":{}}""")
        assertEquals(200, r.code)
        val result = JSONObject(r.text).getJSONObject("result")
        assertFalse(result.optBoolean("isError", false))
        assertTrue(result.getJSONArray("content").getJSONObject(0).getString("text").contains("hello"))
        val projects = result.getJSONObject("structuredContent").getJSONArray("projects")
        assertEquals(2, projects.length())
        assertEquals("hello", projects.getJSONObject(0).getString("name"))
        assertEquals("terminal", projects.getJSONObject(0).getString("kind"))
    }

    @Test
    fun unknownToolIsCleanError() {
        val (_, port) = newServer()
        val (_, session) = initialize(port)
        val r = call(port, session, "tools/call", """{"name":"write_file","arguments":{}}""")
        val json = JSONObject(r.text)
        assertTrue(json.has("error"))
        assertTrue(json.getJSONObject("error").getString("message").contains("write_file"))
    }

    @Test
    fun missingOrWrongTokenIsClear401WithoutOAuthChallenge() {
        val (_, port) = newServer()
        val missing = post(port, "{}", token = null)
        assertEquals(401, missing.code)
        assertFalse(missing.text.contains("oauth", ignoreCase = true))
        assertTrue(missing.text.contains("unauthorized", ignoreCase = true))
        assertTrue(
            "must not send WWW-Authenticate to avoid OAuth discovery",
            missing.headers.keys.none { it.equals("WWW-Authenticate", ignoreCase = true) },
        )

        val wrong = post(port, "{}", token = "wrong-token")
        assertEquals(401, wrong.code)
        assertTrue(wrong.text.contains("RUSTY_MCP_TOKEN"))
        assertTrue(wrong.headers.keys.none { it.equals("WWW-Authenticate", ignoreCase = true) })
    }

    @Test
    fun badOriginIs403() {
        val (_, port) = newServer()
        // Use a raw socket: Java's HttpURLConnection treats Origin as a restricted header.
        val body = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"x","version":"1"}}}"""
        val socket = Socket("127.0.0.1", port)
        socket.soTimeout = 3000
        val raw = "POST /mcp HTTP/1.1\r\n" +
            "Host: 127.0.0.1:$port\r\n" +
            "Origin: http://evil.example\r\n" +
            "Authorization: Bearer $TOKEN\r\n" +
            "Content-Type: application/json\r\n" +
            "Content-Length: ${body.toByteArray().size}\r\n" +
            "Connection: close\r\n\r\n" +
            body
        socket.getOutputStream().write(raw.toByteArray())
        socket.getOutputStream().flush()
        val response = socket.getInputStream().bufferedReader().readText()
        socket.close()
        assertTrue("expected 403, got: $response", response.startsWith("HTTP/1.1 403"))
        assertTrue(response.contains("Origin") || response.contains("origin"))
    }

    @Test
    fun getMcpIs405AndUnknownPathIsFast404() {
        val (_, port) = newServer()
        assertEquals(405, get(port).code)
        val started = System.currentTimeMillis()
        val r = post(port, "{}", path = "/nope")
        assertEquals(404, r.code)
        assertTrue(System.currentTimeMillis() - started < 2000)
    }

    @Test
    fun unknownMethodProbeReturnsFastCleanError() {
        val (_, port) = newServer()
        val (_, session) = initialize(port)
        val started = System.currentTimeMillis()
        val r = call(port, session, "server/discover")
        assertTrue("probe took too long", System.currentTimeMillis() - started < 2000)
        assertTrue("should not hang", r.code == 200 || r.code == 404)
        val json = JSONObject(r.text)
        assertTrue(json.has("error"))
        assertTrue(r.text.contains("-32601") || r.text.contains("Method not found"))

        // A modern probe without a session must also get a fast clean -32601, not hang.
        val probe = post(
            port,
            """{"jsonrpc":"2.0","id":9,"method":"server/discover","params":{}}""",
        )
        assertEquals(200, probe.code)
        assertTrue(probe.text.contains("-32601"))
    }

    @Test
    fun notificationReturns202WithEmptyBody() {
        val (_, port) = newServer()
        val (_, session) = initialize(port)
        val r = post(
            port,
            """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
            session = session,
        )
        assertEquals(202, r.code)
        assertEquals("", r.text)
    }

    @Test
    fun missingSessionHeaderIs400ButUnknownSessionIs404() {
        val (_, port) = newServer()
        val missing = post(port, """{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}""")
        assertEquals(400, missing.code)
        assertTrue(missing.text.contains("Mcp-Session-Id"))

        val unknown = post(
            port,
            """{"jsonrpc":"2.0","id":3,"method":"tools/list","params":{}}""",
            session = "bogus-session-id",
        )
        assertEquals(404, unknown.code)
        assertTrue(unknown.text.contains("Mcp-Session-Id"))
    }

    @Test
    fun expiredSessionIs404AndReinitializeWorks() {
        var now = 0L
        val store = McpStatusStore(clock = { now })
        val server = McpHttpServer(
            token = TOKEN,
            appVersion = "0.3.1-m1",
            abi = "arm64-v8a",
            projects = { listOf(McpProject("hello", "terminal")) },
            status = store,
            fixedPort = 0,
            clock = { now },
        )
        val port = server.start()
        this.server = server
        val (_, oldSession) = initialize(port)
        assertTrue(oldSession.isNotEmpty())
        now += McpHttpServer.SESSION_IDLE_TTL_MS + 1
        val expired = call(port, oldSession, "tools/list")
        assertEquals(404, expired.code)

        val (reinit, newSession) = initialize(port)
        assertEquals(200, reinit.code)
        assertTrue(newSession.isNotEmpty())
        assertNotEquals(oldSession, newSession)
        assertEquals(200, call(port, newSession, "tools/call", """{"name":"list_projects","arguments":{}}""").code)
    }

    @Test
    fun sessionSurvivesSevenMinutesIdleWhileAnotherClientIsActive() {
        var now = 0L
        val store = McpStatusStore(clock = { now })
        val server = McpHttpServer(
            token = TOKEN,
            appVersion = "0.3.1-m1",
            abi = "arm64-v8a",
            projects = { listOf(McpProject("hello", "terminal")) },
            status = store,
            fixedPort = 0,
            clock = { now },
        )
        val port = server.start()
        this.server = server
        val (_, idleSession) = initialize(port)
        now += 7 * 60 * 1000L
        val (_, activeSession) = initialize(port)
        repeat(10) {
            assertEquals(200, call(port, activeSession, "tools/list").code)
            now += 10_000L
        }
        // The first client's session was idle >6 minutes while another client polled;
        // it must not have been evicted.
        val r = call(port, idleSession, "tools/call", """{"name":"list_projects","arguments":{}}""")
        assertEquals(200, r.code)
        assertTrue(r.text.contains("hello"))
    }

    @Test
    fun sessionCapEvictsLeastRecentlyUsed() {
        var now = 0L
        val store = McpStatusStore(clock = { now })
        val server = McpHttpServer(
            token = TOKEN,
            appVersion = "0.3.1-m1",
            abi = "arm64-v8a",
            projects = { listOf(McpProject("hello", "terminal")) },
            status = store,
            fixedPort = 0,
            clock = { now },
        )
        val port = server.start()
        this.server = server
        var first = ""
        var second = ""
        for (i in 0 until McpHttpServer.MAX_SESSIONS) {
            now += 1
            val (_, s) = initialize(port)
            if (i == 0) first = s
            if (i == 1) second = s
        }
        now += 1
        // Touch the oldest so it becomes most-recently used; second becomes the LRU.
        assertEquals(200, call(port, first, "tools/list").code)
        now += 1
        val (_, newest) = initialize(port)
        assertTrue(newest.isNotEmpty())
        assertEquals(200, call(port, first, "tools/list").code)
        assertEquals(404, call(port, second, "tools/list").code)
        assertEquals(200, call(port, newest, "tools/list").code)
    }

    @Test
    fun oversizedRequestIsRejected() {
        val (_, port) = newServer()
        val r = post(port, "x".repeat(1024 * 1024 + 10))
        assertEquals(413, r.code)
    }

    @Test
    fun invalidJsonIs400ParseError() {
        val (_, port) = newServer()
        val r = post(port, "{not json")
        assertEquals(400, r.code)
        assertTrue(r.text.contains("-32700") || r.text.contains("Parse"))
    }

    @Test
    fun portConflictReselectsEphemeralPortAndReportsIt() {
        occupied = ServerSocket()
        occupied!!.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val busyPort = occupied!!.localPort
        val store = McpStatusStore(fixedPort = busyPort)
        val s = McpHttpServer(
            token = TOKEN,
            appVersion = "0.3.0-m1",
            abi = "arm64-v8a",
            projects = { emptyList() },
            status = store,
            fixedPort = busyPort,
        )
        val actual = s.start()
        server = s
        assertNotEquals(busyPort, actual)
        assertTrue(actual > 0)
        assertTrue(store.state.value.reselected)
        assertEquals(actual, store.state.value.port)
    }

    @Test
    fun stopReleasesThePort() {
        val (s, port) = newServer()
        s.stop()
        server = null
        val socket = Socket()
        val failed = runCatching {
            socket.connect(InetSocketAddress("127.0.0.1", port), 500)
        }.isFailure
        socket.close()
        assertTrue("port should be released", failed)
    }

    @Test
    fun twoClientsCanHoldSessions() {
        val (_, port) = newServer()
        val (_, s1) = initialize(port)
        val (_, s2) = initialize(port)
        assertTrue(s1.isNotEmpty())
        assertTrue(s2.isNotEmpty())
        assertNotEquals(s1, s2)
        assertEquals(200, call(port, s1, "tools/list").code)
        assertEquals(200, call(port, s2, "tools/list").code)
    }

    @Test
    fun rawConnectionThatSendsNothingDoesNotBlockOtherRequests() {
        val (_, port) = newServer()
        val idle = Socket()
        idle.connect(InetSocketAddress("127.0.0.1", port), 1000)
        // A request must still be served promptly while one connection is idle.
        val started = System.currentTimeMillis()
        val (init, _) = initialize(port)
        assertEquals(200, init.code)
        assertTrue(System.currentTimeMillis() - started < 2000)
        idle.close()
    }

    @Test
    fun deletingSessionClosesIt() {
        val (_, port) = newServer()
        val (_, session) = initialize(port)
        val conn = URL("http://127.0.0.1:$port/mcp").openConnection() as HttpURLConnection
        conn.requestMethod = "DELETE"
        conn.setRequestProperty("Authorization", "Bearer $TOKEN")
        conn.setRequestProperty("Mcp-Session-Id", session)
        conn.connectTimeout = 3000
        conn.readTimeout = 5000
        val code = conn.responseCode
        conn.disconnect()
        assertTrue(code == 204 || code == 200)
        val after = call(port, session, "tools/list")
        assertEquals(404, after.code)
    }

    @Test
    fun statusRecordsSessionAndToolCall() {
        val store = McpStatusStore(fixedPort = 8765)
        val s = McpHttpServer(
            token = TOKEN,
            appVersion = "0.3.0-m1",
            abi = "arm64-v8a",
            projects = { listOf(McpProject("hello", "terminal")) },
            status = store,
            fixedPort = 0,
        )
        val port = s.start()
        server = s
        val (_, session) = initialize(port)
        call(port, session, "tools/call", """{"name":"list_projects","arguments":{}}""")
        val report = store.reportText("0.3.0-m1", "arm64-v8a")
        assertTrue(report.contains("OpenCode"))
        assertTrue(report.contains("list_projects"))
        assertFalse(report.contains(TOKEN))
    }


    @Test
    fun testStatusExposesSessionLogAndReportWithoutToken() {
        val store = McpStatusStore(fixedPort = 8765)
        val fixture = object : McpTestFixture {
            override fun busyAcquire(project: String, kind: String): Boolean = true
            override fun busyRelease(project: String): Boolean = true
            override fun busyKind(project: String): String? = null
            override fun createSymlink(project: String, path: String, target: String): Boolean = false
            override fun writeRaw(project: String, path: String, base64: String): Boolean = false
            override fun writeSized(project: String, path: String, size: Int): Boolean = false
            override fun setBanner(text: String): Boolean = true
            override fun trimMemory(): Boolean = true
        }
        var testModeOn = true
        val tools = object : McpToolHandler {
            override fun definitions(): List<JSONObject> = listOf(
                JSONObject().put("name", "boom_tool").put("description", "test").put(
                    "inputSchema",
                    JSONObject().put("type", "object").put("properties", JSONObject()),
                ),
            )
            override fun callTool(name: String, arguments: JSONObject): McpToolResult {
                if (name == "boom_tool") {
                    return McpErrors.result(McpToolException("project_not_found", "Project not found: nope"))
                }
                return McpToolResult("{}", JSONObject())
            }
        }
        val s = McpHttpServer(
            token = TOKEN,
            appVersion = "0.3.9-m6",
            abi = "arm64-v8a",
            projects = { emptyList() },
            status = store,
            fixedPort = 0,
            tools = tools,
            testFixture = fixture,
            testMode = { testModeOn },
        )
        val port = s.start()
        server = s
        val (_, session) = initialize(port)
        val bad = call(port, session, "tools/call", """{"name":"boom_tool","arguments":{}}""")
        val badJson = JSONObject(bad.text).getJSONObject("result")
        assertTrue(badJson.getBoolean("isError"))
        val err = badJson.getJSONObject("structuredContent").getJSONObject("error")
        assertEquals("project_not_found", err.getString("code"))
        assertTrue(err.getString("hint").contains("list_projects"))

        val statusResp = post(port, "{}", path = "/test/status")
        assertEquals(200, statusResp.code)
        val status = JSONObject(statusResp.text)
        assertTrue(status.has("sessions"))
        assertTrue(status.getJSONArray("sessions").length() >= 1)
        val calls = status.getJSONArray("calls")
        assertTrue(calls.length() >= 1)
        val lastCall = calls.getJSONObject(calls.length() - 1)
        assertEquals("boom_tool", lastCall.getString("tool"))
        assertFalse(lastCall.getBoolean("ok"))
        assertTrue(lastCall.has("durationMs"))
        assertTrue(lastCall.has("timestampMs"))
        assertTrue(status.getBoolean("aiActive"))
        assertTrue(status.has("activeCalls"))
        val report = status.getString("report")
        assertTrue(report.contains("Rusty MCP status report"))
        assertTrue(report.contains("tool calls:"))
        assertFalse(report.contains(TOKEN))

        // trim_memory fixture action is gated by test mode and reaches the fixture.
        assertEquals(200, post(port, """{"action":"trim_memory"}""", path = "/test/fixture").code)
        testModeOn = false
        assertEquals(404, post(port, "{}", path = "/test/status").code)
        assertEquals(404, post(port, """{"action":"trim_memory"}""", path = "/test/fixture").code)
    }

    @Test
    fun errorMessagesAreSpecificAndActionable() {
        val (_, port) = newServer()
        val missingAuth = post(port, "{}", token = null)
        assertEquals(401, missingAuth.code)
        assertTrue(missingAuth.text.contains("RUSTY_MCP_TOKEN"))
        assertTrue(missingAuth.text.contains("restart OpenCode"))
        val get405 = get(port)
        assertEquals(405, get405.code)
        assertTrue(get405.text.contains("POST /mcp"))
        val notFound = post(port, "{}", path = "/nope")
        assertEquals(404, notFound.code)
        assertTrue(notFound.text.contains("/mcp"))
        val (_, session) = initialize(port)
        val unknownTool = call(port, session, "tools/call", """{"name":"not_a_tool","arguments":{}}""")
        assertTrue(unknownTool.text.contains("tools/list"))
        val unknownMethod = call(port, session, "server/discover")
        assertTrue(unknownMethod.text.contains("supported methods"))
    }

    private data class HttpResult(
        val code: Int,
        val text: String,
        val headers: Map<String, String>,
    )

    companion object {
        private const val TOKEN = "test-token-0123456789abcdef"
    }
    @Test
    fun non2xxAndAuthClassificationsAreRecorded() {
        val store = McpStatusStore(fixedPort = 8765)
        val s = McpHttpServer(
            token = TOKEN,
            appVersion = "0.3.2-m2a",
            abi = "arm64-v8a",
            projects = { emptyList() },
            status = store,
            fixedPort = 0,
        )
        val port = s.start()
        server = s
        assertEquals(401, post(port, "{}", token = null).code)
        assertEquals(401, post(port, "{}", token = "wrong").code)
        assertEquals(405, get(port).code)
        assertEquals(404, post(port, "{}", path = "/nope").code)
        val auth = store.auth.value
        assertEquals(1, auth.missing)
        assertEquals(1, auth.invalid)
        val records = store.non2xx.value
        assertTrue(records.any { it.method == "GET" && it.path == "/mcp" && it.status == 405 })
        assertTrue(records.any { it.method == "POST" && it.path == "/nope" && it.status == 404 })
        assertTrue(records.any { it.method == "POST" && it.path == "/mcp" && it.status == 401 })
        val report = store.reportText("0.3.2-m2a", "arm64-v8a")
        assertTrue(report.contains("POST /nope"))
        assertFalse(report.contains(TOKEN))
    }

    @Test
    fun testModeGatesFixtureAndStatusWithSame404AsUnknownPath() {
        val store = McpStatusStore(fixedPort = 8765)
        val fixture = object : McpTestFixture {
            override fun busyAcquire(project: String, kind: String): Boolean = true
            override fun busyRelease(project: String): Boolean = true
            override fun busyKind(project: String): String? = null
            override fun createSymlink(project: String, path: String, target: String): Boolean = false
            override fun writeRaw(project: String, path: String, base64: String): Boolean = false
            override fun writeSized(project: String, path: String, size: Int): Boolean = false
            override fun setBanner(text: String): Boolean = true
        }
        var testModeOn = false
        val s = McpHttpServer(
            token = TOKEN,
            appVersion = "0.3.3-m2b",
            abi = "arm64-v8a",
            projects = { emptyList() },
            status = store,
            fixedPort = 0,
            testFixture = fixture,
            testMode = { testModeOn },
            uiState = { JSONObject().put("screen", "editor").put("dirty", true) },
        )
        val port = s.start()
        server = s
        val unknown = post(port, "{}", path = "/nope")
        assertEquals(404, unknown.code)
        val offFixture = post(port, """{"action":"busy_query","project":"p"}""", path = "/test/fixture")
        val offStatus = post(port, "{}", path = "/test/status")
        val offUi = post(port, "{}", path = "/test/ui")
        assertEquals(404, offFixture.code)
        assertEquals(404, offStatus.code)
        assertEquals(404, offUi.code)
        assertEquals(JSONObject(unknown.text).getString("error"), JSONObject(offUi.text).getString("error"))
        assertEquals(JSONObject(unknown.text).getString("error"), JSONObject(offFixture.text).getString("error"))
        assertEquals(JSONObject(unknown.text).getString("error"), JSONObject(offStatus.text).getString("error"))

        testModeOn = true
        assertEquals(200, post(port, """{"action":"busy_query","project":"p"}""", path = "/test/fixture").code)
        assertEquals(200, post(port, "{}", path = "/test/status").code)
        val ui = post(port, "{}", path = "/test/ui")
        assertEquals(200, ui.code)
        assertEquals("editor", JSONObject(ui.text).getString("screen"))
        assertTrue(JSONObject(ui.text).getBoolean("dirty"))
        testModeOn = false
        assertEquals(404, post(port, """{"action":"busy_query","project":"p"}""", path = "/test/fixture").code)
        assertEquals(404, post(port, "{}", path = "/test/ui").code)
    }

    @Test
    fun activeToolCallIsVisibleWhileExecuting() {
        val store = McpStatusStore(fixedPort = 8765)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val handler = object : McpToolHandler {
            override fun definitions(): List<JSONObject> = listOf(
                JSONObject().put("name", "slow_tool").put("description", "test")
                    .put("inputSchema", JSONObject().put("type", "object")),
            )
            override fun callTool(name: String, arguments: JSONObject): McpToolResult {
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
                return McpToolResult("{}", JSONObject(), isError = false)
            }
        }
        val s = McpHttpServer(
            token = TOKEN,
            appVersion = "0.3.3-m2b",
            abi = "arm64-v8a",
            projects = { emptyList() },
            status = store,
            fixedPort = 0,
            tools = handler,
        )
        val port = s.start()
        server = s
        val (_, session) = initialize(port)
        val t = Thread {
            call(port, session, "tools/call", """{"name":"slow_tool","arguments":{}}""")
        }
        t.start()
        assertTrue(started.await(3, TimeUnit.SECONDS))
        assertTrue(store.activeCalls.value.contains("slow_tool"))
        assertTrue(store.isAiActive())
        release.countDown()
        t.join(5000)
        assertFalse(store.activeCalls.value.contains("slow_tool"))
    }

}
