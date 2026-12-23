package org.rusty.app

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.rusty.app.mcp.McpJobManager
import org.rusty.app.mcp.RustAnalyzerClient
import org.rusty.app.projects.ProjectBusyRegistry
import org.rusty.app.projects.ProjectManager
import org.rusty.app.projects.ProjectRunnerController

/** One app-scoped project domain shared by Compose UI and the MCP service. */
class RustyDomain(context: Context) {
    val projects = ProjectManager(File(context.filesDir, "projects"))
    val busy = ProjectBusyRegistry()

    /** Set by MainActivity so MCP jobs can take over a user-started build/run. */
    @Volatile
    var uiRunner: ProjectRunnerController? = null

    private val _aiNotice = MutableStateFlow<String?>(null)
    val aiNotice: StateFlow<String?> = _aiNotice.asStateFlow()

    fun postAiNotice(text: String) {
        _aiNotice.value = text
    }

    fun clearAiNotice() {
        _aiNotice.value = null
    }

    val mcpJobs: McpJobManager by lazy { McpJobManager(context.applicationContext, this) }

    private val analyzerLazy = lazy { RustAnalyzerClient(context.applicationContext, projects) }
    val analyzer: RustAnalyzerClient get() = analyzerLazy.value

    /** Stop analyzer child processes only if the analyzer was used. */
    fun closeAnalyzer() {
        if (analyzerLazy.isInitialized()) analyzerLazy.value.closeAll()
    }
}
