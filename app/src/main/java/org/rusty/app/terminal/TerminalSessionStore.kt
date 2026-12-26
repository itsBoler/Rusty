package org.rusty.app.terminal

import android.content.Context
import java.io.File
import org.rusty.app.projects.ProjectManager
import org.rusty.app.toolchain.ToolchainManager

/** App-scoped PTY sessions keyed by project name, reused across editor visits/restarts. */
class TerminalSessionStore(private val context: Context) {
    private val sessions = LinkedHashMap<String, RustyTerminalSession>()

    @Synchronized
    fun getOrCreate(project: ProjectManager.Project): RustyTerminalSession {
        val existing = sessions[project.name]
        if (existing != null && existing.projectDir.absolutePath == project.dir.absolutePath) {
            return existing
        }
        existing?.close()
        val created = RustyTerminalSession.create(context, project, toolchain())
        sessions[project.name] = created
        return created
    }

    @Synchronized
    fun get(projectName: String): RustyTerminalSession? = sessions[projectName]

    @Synchronized
    fun restart(project: ProjectManager.Project): RustyTerminalSession {
        sessions.remove(project.name)?.close()
        val created = RustyTerminalSession.create(context, project, toolchain())
        sessions[project.name] = created
        return created
    }

    @Synchronized
    fun close(projectName: String) {
        sessions.remove(projectName)?.close()
    }

    @Synchronized
    fun closeAll() {
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
    }

    private fun toolchain(): ToolchainManager.Installed? {
        val abi = ToolchainManager.abiFor(android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "") ?: return null
        return ToolchainManager(context.filesDir, abi).installedOrNull()
            ?: ToolchainManager(File(context.filesDir, "validation"), abi).installedOrNull()
    }
}
