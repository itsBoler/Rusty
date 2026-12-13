package org.rusty.app.toolchain

import android.content.Context
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.rusty.app.projects.ProjectBuilder
import org.rusty.app.projects.ProjectManager

/**
 * Background warm-up that primes the shared build cache via the normal project build
 * path (same cache key/profile). Run after toolchain install, and after the cache is
 * cleared, so the first real project does not have to compile wgpu from scratch.
 */
object WarmUp {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun run(context: Context, toolchain: ToolchainManager.Installed) {
        if (WarmUpState.running.value) return
        if (!batteryOk(context)) {
            WarmUpState.append("warm-up skipped (battery low, not charging)")
            return
        }
        scope.launch {
            WarmUpState.set(true)
            WarmUpState.setFailed(false)
            WarmUpState.setCompiled(0)
            val startedAt = System.currentTimeMillis()
            WarmUpState.append("warm-up start")
            try {
                val sdk = File(toolchain.prefix, "sdk")
                val manager = ProjectManager(File(File(context.filesDir, "rusty/warmup"), "projects"))
                val project = manager.list().firstOrNull()
                    ?: manager.create("warmup", ProjectManager.Template.GraphicsTriangle, sdk)
                val result = ProjectBuilder.build(context, toolchain, project) { n ->
                    WarmUpState.setCompiled(n)
                }
                val ms = System.currentTimeMillis() - startedAt
                val phase = result.output.lineSequence()
                    .firstOrNull { it.startsWith("phase timing") } ?: "(no phase timing)"
                WarmUpState.append("warm-up ${if (result.success) "ok" else "FAILED"} in ${ms}ms; $phase")
                WarmUpState.setFailed(!result.success)
            } catch (e: Exception) {
                WarmUpState.append("warm-up error: ${e.message}")
                WarmUpState.setFailed(true)
            } finally {
                WarmUpState.set(false)
            }
        }
    }

    private fun batteryOk(context: Context): Boolean {
        val bm = context.getSystemService(android.os.BatteryManager::class.java) ?: return true
        val capacity = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (capacity in 0..19) return bm.isCharging
        return true
    }
}