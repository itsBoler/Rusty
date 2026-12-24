package org.rusty.app.mcp

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpErrorsTest {
    @Test
    fun portValidationAcceptsOnlyRangeIntegers() {
        assertEqualsInt(8765, McpConfig.parsePort("8765"))
        assertEqualsInt(1024, McpConfig.parsePort(" 1024 "))
        assertEqualsInt(65535, McpConfig.parsePort("65535"))
        assertTrue(McpConfig.parsePort("1023") == null)
        assertTrue(McpConfig.parsePort("65536") == null)
        assertTrue(McpConfig.parsePort("abc") == null)
        assertTrue(McpConfig.parsePort("") == null)
        assertTrue(McpConfig.parsePort("-1") == null)
    }

    private fun assertEqualsInt(expected: Int, actual: Int?) {
        org.junit.Assert.assertEquals(expected, actual)
    }

    @Test
    fun everyKnownErrorCodeHasActionableHintAndShape() {
        val codes = listOf(
            "invalid_argument", "unknown_tool", "internal_error", "project_not_found",
            "project_exists", "project_busy", "toolchain_not_installed", "analyzer_unavailable",
            "build_required", "project_not_graphics", "size_too_large", "screenshot_too_large",
            "gfx_timeout", "gfx_unavailable", "stats_unavailable", "program_panicked",
            "program_crashed", "file_not_found", "path_escape", "not_editable", "protected_file",
            "file_exists", "file_too_large", "binary_file", "invalid_utf8", "no_match",
            "ambiguous_match", "write_failed", "job_not_found", "no_active_job",
            "benchmark_not_run", "dependency_exists", "import_invalid", "analyzer_timeout",
            "some_future_code",
        )
        for (code in codes) {
            val hint = McpErrors.hintFor(code)
            assertTrue("empty hint for $code", hint.length >= 15)
            assertFalse("hint repeats code for $code", hint == code)
            val err = McpErrors.errorJson(code, "specific failure for $code", JSONObject().put("x", 1))
            assertTrue(err.getString("message").contains(code))
            assertEqualsString(hint, err.getString("hint"))
            assertNotNull(err.optJSONObject("details"))
        }
    }

    private fun assertEqualsString(expected: String, actual: String) {
        org.junit.Assert.assertEquals(expected, actual)
    }

    @Test
    fun configuredFixedPortUpdatesStatusAndReport() {
        val store = McpStatusStore()
        store.setFixedPort(18765)
        assertEqualsInt(18765, store.state.value.fixedPort)
        store.serverStarted(18765, false)
        val report = store.reportText("0.3.9-m6", "arm64-v8a")
        assertTrue(report.contains("port: 18765"))
        assertTrue(report.contains("fixed 18765"))
    }

    @Test
    fun errorResultIncludesHintInTextAndStructuredPayload() {
        val r = McpErrors.result(McpToolException("job_not_found", "Job not found: job-99"))
        assertTrue(r.isError)
        assertTrue(r.text.contains("Job not found: job-99"))
        assertTrue(r.text.contains("hint:"))
        val err = r.structured.getJSONObject("error")
        assertEqualsString("job_not_found", err.getString("code"))
        assertTrue(err.getString("hint").contains("jobId"))
    }
}
