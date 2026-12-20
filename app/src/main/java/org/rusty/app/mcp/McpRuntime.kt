package org.rusty.app.mcp

import android.content.Context
import android.content.Intent

/**
 * Shared MCP state/controls. The service and Settings/status screen run in the main process,
 * so this in-memory status store is shared. The token is stored separately in app-private
 * storage and is never placed in the status store.
 */
object McpRuntime {
    private const val PREFS = "rusty_mcp"
    private const val KEY_ENABLED = "enabled"

    val status = McpStatusStore(fixedPort = McpHttpServer.DEFAULT_PORT)

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
        if (enabled) {
            startService(context)
        } else {
            stopService(context)
            status.serverStopped()
        }
    }

    fun ensureStartedIfEnabled(context: Context) {
        if (isEnabled(context)) startService(context)
    }

    fun startService(context: Context) {
        runCatching {
            context.startForegroundService(Intent(context, McpService::class.java))
        }.onFailure { error ->
            status.serverError("Could not start foreground service: ${error.message}")
        }
    }

    fun stopService(context: Context) {
        runCatching { context.stopService(Intent(context, McpService::class.java)) }
    }

    fun setupCommand(context: Context): String =
        McpAuth.setupCommand(McpTokenStore.getOrCreate(context))
}
