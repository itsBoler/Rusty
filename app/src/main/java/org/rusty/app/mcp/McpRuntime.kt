package org.rusty.app.mcp

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.rusty.app.UiProbe
import org.rusty.app.benchmark.TestScreenWake

/**
 * Shared MCP state/controls. The service and Settings/status screen run in the main process,
 * so this in-memory status store is shared. The token is stored separately in app-private
 * storage and is never placed in the status store.
 */
object McpRuntime {
    private const val PREFS = "rusty_mcp"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PORT = "port"
    const val DEFAULT_PORT = McpConfig.DEFAULT_PORT
    const val MIN_PORT = McpConfig.MIN_PORT
    const val MAX_PORT = McpConfig.MAX_PORT
    const val PORT_RANGE = McpConfig.PORT_RANGE

    val status = McpStatusStore(fixedPort = McpHttpServer.DEFAULT_PORT)

    // Test-only endpoints (/test/fixture, /test/status) are OFF by default and reset on
    // every service/app restart. Never persisted.
    private val _testMode = MutableStateFlow(false)
    val testMode: StateFlow<Boolean> = _testMode.asStateFlow()

    fun setTestMode(enabled: Boolean) {
        _testMode.value = enabled
        if (!enabled) {
            UiProbe.clearBanner()
            TestScreenWake.release()
        }
    }

    fun resetTestMode() {
        _testMode.value = false
        UiProbe.clearBanner()
        TestScreenWake.release()
    }

    /** Parse a user-entered port; returns null unless it is an integer 1024..65535. */
    fun parsePort(raw: String): Int? = McpConfig.parsePort(raw)

    fun configuredPort(context: Context): Int {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_PORT, DEFAULT_PORT)
        return if (p in MIN_PORT..MAX_PORT) p else DEFAULT_PORT
    }

    fun loadConfiguredPort(context: Context) {
        status.setFixedPort(configuredPort(context))
    }

    fun setConfiguredPort(context: Context, port: Int): Boolean {
        if (port !in MIN_PORT..MAX_PORT) return false
        val app = context.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_PORT, port).apply()
        status.setFixedPort(port)
        if (isEnabled(app)) restartService(app)
        return true
    }

    /** Restart the enabled server after changing port/token; test mode resets OFF as usual. */
    fun restartService(context: Context) {
        val app = context.applicationContext
        if (!isEnabled(app)) return
        stopService(app)
        Handler(Looper.getMainLooper()).postDelayed({
            if (isEnabled(app)) startService(app)
        }, 500L)
    }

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
            resetTestMode()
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
