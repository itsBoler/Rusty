package org.rusty.app.mcp

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Token generation/verification and the copy-paste setup command (pure JVM, unit-tested). */
object McpAuth {
    private const val TOKEN_BYTES = 32
    private const val SESSION_BYTES = 16

    fun newToken(): String = randomToken(TOKEN_BYTES)

    fun newSessionId(): String = randomToken(SESSION_BYTES)

    private fun randomToken(bytes: Int): String {
        val raw = ByteArray(bytes)
        SecureRandom().nextBytes(raw)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
    }

    /** Constant-time-ish comparison; lengths differ => false. */
    fun tokensEqual(expected: String, provided: String): Boolean {
        val a = expected.toByteArray(Charsets.UTF_8)
        val b = provided.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(a, b)
    }

    /** Parse `Authorization: Bearer <token>`; returns null for anything else. */
    fun bearerToken(header: String?): String? {
        val value = header?.trim() ?: return null
        val parts = value.split(Regex("\\s+"), limit = 2)
        if (parts.size != 2 || !parts[0].equals("Bearer", ignoreCase = true)) return null
        val token = parts[1].trim()
        if (token.isEmpty() || token.any { it.isWhitespace() }) return null
        return token
    }

    /**
     * Ready-to-paste command for the Acode Alpine terminal (no clipboard helpers needed).
     * Writes the exported env file and a token-only file next to it (both mode 600) so
     * OpenCode can use `{file:<path>}` without a literal token or server-env dependency.
     */
    fun setupCommand(token: String): String =
        "echo 'export RUSTY_MCP_TOKEN=$token' > ~/.rusty-mcp.env && chmod 600 ~/.rusty-mcp.env" +
            " && printf '%s' '$token' > ~/.rusty-mcp-token && chmod 600 ~/.rusty-mcp-token"
}
