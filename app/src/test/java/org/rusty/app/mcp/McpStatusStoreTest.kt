package org.rusty.app.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpStatusStoreTest {

    @Test
    fun serverStateTransitionsAndPort() {
        val store = McpStatusStore(fixedPort = 8765)
        assertEquals(8765, store.state.value.fixedPort)
        assertFalse(store.state.value.running)

        store.serverStarting()
        assertTrue(store.state.value.starting)
        store.serverStarted(port = 8765, reselected = false)
        assertTrue(store.state.value.running)
        assertEquals(8765, store.state.value.port)
        assertFalse(store.state.value.reselected)

        store.serverStarted(port = 41234, reselected = true)
        assertEquals(41234, store.state.value.port)
        assertTrue(store.state.value.reselected)

        store.serverStopped()
        assertFalse(store.state.value.running)
        assertEquals(null, store.state.value.port)
    }

    @Test
    fun recordsSessionsAndCallsWithBoundedHistory() {
        var now = 1000L
        val store = McpStatusStore(clock = { now })
        store.serverStarted(8765, false)
        store.sessionOpened("session-1234567890", "OpenCode", "2.5.1")
        store.sessionTouched("session-1234567890")
        now = 2000L
        store.recordCall("list_projects", "{}", ok = true, durationMs = 12, error = null)
        store.recordCall("bad_tool", "{}", ok = false, durationMs = 3, error = "unknown tool")

        val report = store.reportText(appVersion = "0.3.0-m1", abi = "arm64-v8a")
        assertTrue(report.contains("0.3.0-m1"))
        assertTrue(report.contains("arm64-v8a"))
        assertTrue(report.contains("OpenCode"))
        assertTrue(report.contains("list_projects"))
        assertTrue(report.contains("bad_tool"))
        assertTrue(report.contains("unknown tool"))
        assertTrue(report.contains("port: 8765"))
        // Report must never contain token material.
        assertFalse(report.contains("tok_"))
    }

    @Test
    fun callsAreCappedAtFifty() {
        val store = McpStatusStore()
        repeat(60) { store.recordCall("list_projects", "{}", ok = true, durationMs = 1, error = null) }
        assertEquals(50, store.calls.value.size)
    }

    @Test
    fun sessionsExpireFromActiveView() {
        var now = 0L
        val store = McpStatusStore(clock = { now })
        store.sessionOpened("s1", "OpenCode", "2.5.1")
        now = 61_000L
        val report = store.reportText("v", "abi")
        assertTrue(report.contains("active=false") || report.contains("idle"))
    }

    @Test
    fun errorIsShownInReportAndClearedOnSuccessfulStart() {
        val store = McpStatusStore()
        store.serverError("port in use")
        assertTrue(store.reportText("v", "abi").contains("port in use"))
        store.serverStarted(8765, false)
        assertFalse(store.state.value.error != null)
    }
    @Test
    fun non2xxAndAuthStatsAppearInReportWithoutToken() {
        var now = 1000L
        val store = McpStatusStore(clock = { now })
        store.recordAuthMissing()
        now = 2000L
        store.recordAuthInvalid()
        store.recordAuthMalformed()
        now = 3000L
        store.recordNon2xx("POST", "/nope", 404, -32600, "Unknown path /nope")
        store.recordNon2xx("GET", "/mcp", 405, null, "Use POST /mcp")
        val report = store.reportText("0.3.2-m2a", "arm64-v8a")
        assertTrue(report.contains("auth: missing=1"))
        assertTrue(report.contains("invalid=1"))
        assertTrue(report.contains("malformed=1"))
        assertTrue(report.contains("POST /nope status=404"))
        assertTrue(report.contains("GET /mcp status=405"))
        assertFalse(report.contains("tok_"))
    }

    @Test
    fun aiActiveIndicatorUsesActiveCallsAndSessionTtl() {
        var now = 10_000L
        val store = McpStatusStore(clock = { now })
        assertFalse(store.isAiActive())
        store.sessionOpened("s1", "OpenCode", "2.5.1")
        assertTrue(store.hasActiveSession())
        assertTrue(store.isAiActive())
        store.callStarted("write_file")
        assertTrue(store.isAiActive())
        assertTrue(store.reportText("0.3.3-m2b", "arm64-v8a").contains("active tool calls: 1 (write_file)"))
        store.callFinished("write_file")
        assertFalse(store.activeCalls.value.isNotEmpty())
        now += 60_001L
        assertFalse(store.hasActiveSession())
        assertFalse(store.isAiActive())
        store.callStarted("list_projects")
        assertTrue("an active tool call keeps the indicator on", store.isAiActive())
        store.callFinished("list_projects")
    }

    @Test
    fun reportSummaryAtTopAndNewestEntriesFirst() {
        val store = McpStatusStore(clock = { 1000L })
        store.recordCall("first_tool", "{}", ok = true, durationMs = 1, error = null)
        store.recordCall("second_tool", "{}", ok = false, durationMs = 2, error = "boom")
        store.recordNon2xx("POST", "/old", 404, null, "old")
        store.recordNon2xx("POST", "/new", 404, null, "new")
        val report = store.reportText("0.3.4-m2b1", "arm64-v8a")
        assertTrue(report.contains("summary:"))
        assertTrue(report.contains("last call: #2 second_tool error 2ms"))
        assertTrue(report.contains("non-2xx: 2 latest=POST /new status=404"))
        assertTrue(report.indexOf("#2 second_tool") < report.indexOf("#1 first_tool"))
        assertTrue(report.indexOf("/new status=404") < report.indexOf("/old status=404"))
        assertTrue(report.indexOf("summary:") < report.indexOf("tool calls: 2"))
    }

}
