package org.rusty.app.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpAuthTest {

    @Test
    fun newTokenIsUrlSafeAndLongEnough() {
        val a = McpAuth.newToken()
        val b = McpAuth.newToken()
        assertNotEquals(a, b)
        assertTrue(a.length >= 40)
        assertTrue(Regex("[A-Za-z0-9_-]+").matches(a))
    }

    @Test
    fun tokenComparisonIsExact() {
        assertTrue(McpAuth.tokensEqual("abc123", "abc123"))
        assertFalse(McpAuth.tokensEqual("abc123", "abc124"))
        assertFalse(McpAuth.tokensEqual("abc", "abcd"))
    }

    @Test
    fun bearerHeaderParsing() {
        assertEquals("tok", McpAuth.bearerToken("Bearer tok"))
        assertEquals("tok", McpAuth.bearerToken("bearer tok"))
        assertEquals("tok", McpAuth.bearerToken("  Bearer   tok  "))
        assertNull(McpAuth.bearerToken(null))
        assertNull(McpAuth.bearerToken(""))
        assertNull(McpAuth.bearerToken("Basic abc"))
        assertNull(McpAuth.bearerToken("Bearer"))
        assertNull(McpAuth.bearerToken("Bearer a b"))
    }

    @Test
    fun setupCommandIsReadyToPaste() {
        assertEquals(
            "echo 'export RUSTY_MCP_TOKEN=tok_123' > ~/.rusty-mcp.env && chmod 600 ~/.rusty-mcp.env" +
                " && printf '%s' 'tok_123' > ~/.rusty-mcp-token && chmod 600 ~/.rusty-mcp-token",
            McpAuth.setupCommand("tok_123"),
        )
    }
}
