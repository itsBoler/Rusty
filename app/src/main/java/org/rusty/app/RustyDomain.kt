package org.rusty.app

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.rusty.app.mcp.McpJobManager
import org.rusty.app.mcp.RustAnalyzerClient
import org.rusty.app.projects.AiLogStore
import org.rusty.app.projects.ProjectBusyRegistry
import org.rusty.app.projects.ProjectManager
import org.rusty.app.projects.ProjectRunnerController
import org.rusty.app.projects.WorkspaceStore
import org.rusty.app.storage.StorageAccess
import org.rusty.app.storage.StorageMigration
import org.rusty.app.terminal.TerminalSessionStore

data class StorageState(
    val external: Boolean = false,
    val granted: Boolean = false,
    val path: String = "",
    val migrated: List<String> = emptyList(),
    val error: String? = null,
)

/** One app-scoped project domain shared by Compose UI and the MCP service. */
class RustyDomain(context: Context) {
    private val appContext = context.applicationContext
    val internalProjectsDir = File(appContext.filesDir, "projects")

    val projects: ProjectManager
    val busy = ProjectBusyRegistry()
    val aiLog = AiLogStore()
    val workspace = WorkspaceStore(appContext)
    val terminalSessions = TerminalSessionStore(appContext)

    /** Set by MainActivity so MCP jobs can take over a user-started build/run. */
    @Volatile
    var uiRunner: ProjectRunnerController? = null

    private val _storage = MutableStateFlow(StorageState())
    val storage: StateFlow<StorageState> = _storage.asStateFlow()

    private val _aiNotice = MutableStateFlow<String?>(null)
    val aiNotice: StateFlow<String?> = _aiNotice.asStateFlow()

    init {
        val granted = StorageAccess.hasPermission(appContext)
        val externalRoot = StorageAccess.externalRoot()
        val useExternal = granted && StorageAccess.canWrite(externalRoot)
        projects = ProjectManager(if (useExternal) externalRoot else internalProjectsDir, appContext.filesDir)
        if (useExternal) {
            val result = StorageMigration.migrateAll(internalProjectsDir, externalRoot)
            _storage.value = StorageState(
                external = true,
                granted = true,
                path = externalRoot.absolutePath,
                migrated = result.migrated,
                error = result.errors.firstOrNull(),
            )
        } else {
            _storage.value = StorageState(
                external = false,
                granted = granted,
                path = internalProjectsDir.absolutePath,
            )
        }
    }

    /**
     * Re-check shared-storage permission (after the user grants it), copy+verify any old
     * app-private projects, and switch the active project root. Originals are kept.
     */
    @Synchronized
    fun refreshStorage(): StorageState {
        val granted = StorageAccess.hasPermission(appContext)
        val externalRoot = StorageAccess.externalRoot()
        if (!granted) {
            val state = StorageState(
                external = false,
                granted = false,
                path = internalProjectsDir.absolutePath,
                migrated = _storage.value.migrated,
                error = _storage.value.error,
            )
            _storage.value = state
            return state
        }
        val same = runCatching {
            projects.projectsDir.canonicalFile == externalRoot.canonicalFile
        }.getOrDefault(false)
        if (!same && !StorageAccess.canWrite(externalRoot)) {
            val state = StorageState(
                external = false,
                granted = true,
                path = internalProjectsDir.absolutePath,
                migrated = _storage.value.migrated,
                error = "Shared storage is not writable",
            )
            _storage.value = state
            return state
        }
        val result = if (same) {
            StorageMigration.Result()
        } else {
            StorageMigration.migrateAll(internalProjectsDir, externalRoot)
        }
        if (!same) projects.switchBaseDir(externalRoot)
        val migrated = (_storage.value.migrated + result.migrated).distinct()
        val state = StorageState(
            external = true,
            granted = true,
            path = externalRoot.absolutePath,
            migrated = migrated,
            error = result.errors.firstOrNull(),
        )
        _storage.value = state
        return state
    }

    fun postAiNotice(text: String) {
        _aiNotice.value = text
    }

    fun clearAiNotice() {
        _aiNotice.value = null
    }

    val mcpJobs: McpJobManager by lazy { McpJobManager(appContext, this) }

    private val analyzerLazy = lazy { RustAnalyzerClient(appContext, projects) }
    val analyzer: RustAnalyzerClient get() = analyzerLazy.value

    /** Stop analyzer child processes only if the analyzer was used. */
    fun closeAnalyzer() {
        if (analyzerLazy.isInitialized()) analyzerLazy.value.closeAll()
    }
}
