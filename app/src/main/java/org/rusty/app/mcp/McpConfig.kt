package org.rusty.app.mcp

/** Pure M6 MCP configuration validation (unit-testable without Android). */
object McpConfig {
    const val DEFAULT_PORT = 8765
    const val MIN_PORT = 1024
    const val MAX_PORT = 65535
    const val PORT_RANGE = "1024-65535"

    /** Null unless [raw] is an integer in 1024..65535. */
    fun parsePort(raw: String): Int? =
        raw.trim().toIntOrNull()?.takeIf { it in MIN_PORT..MAX_PORT }
}
