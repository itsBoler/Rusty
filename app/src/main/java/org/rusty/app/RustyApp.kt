package org.rusty.app

import android.app.Application
import org.rusty.app.benchmark.ColdStartRecorder
import org.rusty.app.mcp.McpRuntime
import org.rusty.app.projects.StandardCleanup
import org.rusty.app.toolchain.WarmUpState
import org.rusty.app.toolchain.WrapperBin

/**
 * Process-wide memory-pressure hook and app-scoped domain (shared ProjectManager/busy
 * registry between UI and MCP). `onTrimMemory` drops the memoized wrapper fingerprint and
 * trims the warm-up log **only** — it deliberately does not cancel a pending warm-up and
 * never touches the on-disk build cache.
 */
class RustyApp : Application() {
    lateinit var domain: RustyDomain
        private set

    override fun onCreate() {
        super.onCreate()
        ColdStartRecorder.captureProcessStart()
        McpRuntime.loadConfiguredPort(applicationContext)
        domain = RustyDomain(applicationContext)
        // Remove private standard-winit build folders left by the archived branch, once,
        // off the UI thread.
        Thread(
            { runCatching { StandardCleanup.runIfNeeded(filesDir) } },
            "rusty-standard-cleanup",
        ).start()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        WrapperBin.clearMemo()
        WarmUpState.trimLog()
    }
}
